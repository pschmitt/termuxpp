//! The Android notification and the log of a system upgrade.
//!
//! `nixpp upgrade` and `nixpp rebuild` copy their standard error, and that of
//! the programs they run, to `$XDG_STATE_HOME/nixpp/upgrade.log`, and keep an
//! ongoing notification on the `nixpp-upgrade` channel up to date: a
//! progress bar, the current step as subtitle and a button that follows the
//! log in a new terminal session. Both are best effort. Without `tpp`, the
//! notification permission or a writable state directory the upgrade runs as
//! before; a failed notification is reported once and not tried again.

use crate::guest::Stage;
use crate::upgrade_events::{Event, NixProgress, Step};
use std::fs::{self, File, OpenOptions};
use std::io::{Read, Write};
use std::os::fd::{AsRawFd, FromRawFd, OwnedFd};
use std::os::unix::fs::OpenOptionsExt;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::sync::{Arc, Mutex, MutexGuard};
use std::thread::JoinHandle;
use std::time::{Duration, Instant};

/// Notification id and channel (the app creates the channel on first use).
const ID: &str = "nixpp-upgrade";
/// How long one `tpp notification send` may take.
const SEND_TIMEOUT: Duration = Duration::from_secs(5);
/// How long the log copy may take to drain after the upgrade.
const DRAIN_TIMEOUT: Duration = Duration::from_secs(2);
/// The least time between two notifications about Nix's progress.
const DETAIL_INTERVAL: Duration = Duration::from_secs(3);
/// How often the log copy looks whether there is progress to show.
const TICK: Duration = Duration::from_secs(1);
/// The share of the progress bar a Nix build on a worker moves through.
const WORKER_BUILD: (u32, u32) = (20, 75);
/// The share of copying the system to the phone.
const COPY: (u32, u32) = (82, 88);
/// The share of a build with the configured builders (`--build`), which has
/// no steps of its own.
const BUILD: (u32, u32) = (5, 88);

/// Posts one `tpp` command line; the error says why it failed.
type Sender = Box<dyn FnMut(&[String]) -> Result<(), String> + Send>;

/// Where the upgrade log goes: `$XDG_STATE_HOME/nixpp/upgrade.log`.
pub fn log_path() -> Option<PathBuf> {
    let state = match std::env::var_os("XDG_STATE_HOME") {
        Some(dir) if Path::new(&dir).is_absolute() => PathBuf::from(dir),
        _ => PathBuf::from(std::env::var_os("HOME")?).join(".local/state"),
    };
    Some(state.join("nixpp/upgrade.log"))
}

/// Copy the upgrade log at `path` to `out`. With `follow`, keep copying new
/// output while `running` says the upgrade runs, starting over when a new
/// upgrade truncates the log, and wait for a log that does not exist yet.
pub fn print_log(
    path: &Path,
    out: &mut dyn Write,
    follow: bool,
    running: &mut dyn FnMut() -> bool,
    poll: Duration,
) -> std::io::Result<()> {
    let mut position = 0u64;
    let mut buffer = [0u8; 8192];
    loop {
        // Ask before reading, so the output written before the end is copied.
        let still_running = follow && running();
        match File::open(path) {
            Ok(mut file) => {
                if file.metadata()?.len() < position {
                    position = 0;
                }
                std::io::Seek::seek(&mut file, std::io::SeekFrom::Start(position))?;
                loop {
                    let n = file.read(&mut buffer)?;
                    if n == 0 {
                        break;
                    }
                    out.write_all(&buffer[..n])?;
                    position += n as u64;
                }
                out.flush()?;
            }
            Err(error) if error.kind() == std::io::ErrorKind::NotFound && still_running => {}
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
                return Err(std::io::Error::new(
                    error.kind(),
                    format!("no upgrade log at {}", path.display()),
                ));
            }
            Err(error) => return Err(error),
        }
        if !still_running {
            return Ok(());
        }
        std::thread::sleep(poll);
    }
}

/// The notification of one upgrade, and the copy of standard error to its log.
pub struct Upgrade {
    notifier: Arc<Mutex<Notifier>>,
    tee: Option<Tee>,
}

impl Upgrade {
    /// Start logging to [`log_path`], show the notification and follow the
    /// upgrade's [`Event`]s.
    pub fn start(host: &str) -> Self {
        let log = log_path();
        let notifier = Arc::new(Mutex::new(Notifier::new(host, None, Box::new(send))));
        let tee = log
            .as_deref()
            .and_then(|path| match Tee::start(path, Arc::clone(&notifier)) {
                Ok(tee) => Some(tee),
                Err(error) => {
                    eprintln!("nixpp: not logging to {}: {error}", path.display());
                    None
                }
            });
        lock(&notifier).log = tee.as_ref().and(log);
        let listener = Arc::clone(&notifier);
        crate::upgrade_events::listen(Box::new(move |event| lock(&listener).event(event)));
        Self { notifier, tee }
    }

    #[cfg(test)]
    fn with_sender(host: &str, log: Option<PathBuf>, sender: Sender) -> Self {
        Self {
            notifier: Arc::new(Mutex::new(Notifier::new(host, log, sender))),
            tee: None,
        }
    }

    /// The cache pin is being checked (published systems).
    pub fn verifying(&mut self) {
        lock(&self.notifier).running("checking the cache pin", 5, None);
    }

    /// A phase of the upgrade began.
    pub fn stage(&mut self, stage: Stage) {
        let mut notifier = lock(&self.notifier);
        match stage {
            Stage::Build => notifier.running("building the system", 0, Some(BUILD)),
            Stage::Prepare => notifier.running("preparing the new generation", 90, None),
            Stage::Switch => notifier.running("switching to the new generation", 95, None),
            Stage::ThoroughCheck => {
                notifier.running("running the thorough runtime checks (slow)", 97, None)
            }
        }
    }

    /// Replace the ongoing notification with the outcome, end the log with
    /// it (the CLI reports it on standard output or after logging stopped,
    /// so a log follower would never see the end) and stop logging.
    pub fn finish(mut self, outcome: Result<&Path, &str>) {
        crate::upgrade_events::stop_listening();
        if self.tee.is_some() {
            eprintln!("{}", outcome_line(outcome));
        }
        lock(&self.notifier).finish(outcome);
        if let Some(tee) = self.tee.take() {
            tee.stop();
        }
    }
}

/// A poisoned lock only means a panicking thread; the state is still usable.
fn lock(notifier: &Mutex<Notifier>) -> MutexGuard<'_, Notifier> {
    notifier
        .lock()
        .unwrap_or_else(std::sync::PoisonError::into_inner)
}

/// The notification state, shared by the upgrade, the event listener and the
/// log copy, whose clock shows Nix's progress at most every
/// [`DETAIL_INTERVAL`].
struct Notifier {
    host: String,
    log: Option<PathBuf>,
    /// Cleared after the first failed notification.
    notify: bool,
    sender: Sender,
    /// The current step; `None` once finished.
    step: Option<String>,
    /// The progress bar, in percent, of the steps; it never moves back.
    percent: u32,
    /// Within the build's share, Nix's running work, which may move back when
    /// a bigger batch starts (evaluation fetches inputs in small ones).
    nix_percent: Option<u32>,
    /// The share of the bar Nix's counters move through in this step.
    nix_range: Option<(u32, u32)>,
    nix: Option<NixProgress>,
    /// Nix's progress changed since the last notification.
    changed: bool,
    posted: Instant,
}

impl Notifier {
    fn new(host: &str, log: Option<PathBuf>, sender: Sender) -> Self {
        Self {
            host: host.to_owned(),
            log,
            notify: true,
            sender,
            step: None,
            percent: 0,
            nix_percent: None,
            nix_range: None,
            nix: None,
            changed: false,
            posted: Instant::now(),
        }
    }

    fn running(&mut self, step: &str, percent: u32, nix_range: Option<(u32, u32)>) {
        self.step = Some(step.to_owned());
        self.nix_range = nix_range;
        self.percent = self.percent.max(percent);
        self.nix = None;
        self.nix_percent = None;
        self.post_running();
    }

    fn event(&mut self, event: &Event) {
        if self.step.is_none() {
            return;
        }
        match event {
            Event::Step(step) => {
                let (text, percent, range) = match step {
                    Step::Lease(_) => ("leasing a build worker".to_owned(), 2, None),
                    Step::Lock => ("resolving the flake lock".to_owned(), 6, None),
                    Step::Evaluate(worker) => {
                        (format!("evaluating on {worker}"), 10, Some(WORKER_BUILD))
                    }
                    Step::Upload => (
                        "uploading to the signed cache".to_owned(),
                        WORKER_BUILD.1 + 1,
                        None,
                    ),
                    Step::CheckCache => ("checking the signed cache".to_owned(), 80, Some(COPY)),
                    Step::Copy(_) => ("copying the system to the phone".to_owned(), 82, Some(COPY)),
                    Step::Release(_) => ("releasing the worker".to_owned(), 88, None),
                };
                self.running(&text, percent, range);
            }
            Event::Nix(progress) => {
                let total = progress.to_build + progress.to_copy;
                self.nix_percent = self.nix_range.filter(|_| total > 0).map(|(from, to)| {
                    let done = (progress.built + progress.copied).min(total);
                    let share = u64::from(to - from) * done / total;
                    from + u32::try_from(share).unwrap_or(0)
                });
                self.nix = Some(progress.clone());
                self.changed = true;
            }
        }
    }

    /// Show Nix's latest progress, at most every [`DETAIL_INTERVAL`].
    fn tick(&mut self) {
        if self.changed && self.step.is_some() && self.posted.elapsed() >= DETAIL_INTERVAL {
            self.post_running();
        }
    }

    fn post_running(&mut self) {
        let Some(step) = self.step.clone() else {
            return;
        };
        let (subtitle, content) = match &self.nix {
            Some(nix) => nix_texts(nix).unwrap_or_else(|| (step.clone(), step.clone())),
            None => (step.clone(), step.clone()),
        };
        let title = format!("Upgrading {}", self.host);
        let mut args = self.common(&title, &subtitle, &content, "system_update_alt");
        args.extend([
            "--ongoing".to_owned(),
            "--alert-once".to_owned(),
            "--progress".to_owned(),
            format!(
                "{}/100",
                self.percent.max(self.nix_percent.unwrap_or_default())
            ),
        ]);
        self.post(args);
    }

    fn finish(&mut self, outcome: Result<&Path, &str>) {
        self.step = None;
        let (title, subtitle, content, icon) = match outcome {
            Ok(generation) => (
                format!("Upgraded {}", self.host),
                "done".to_owned(),
                format!(
                    "switched to {}",
                    generation.file_name().map_or_else(
                        || generation.display().to_string(),
                        |name| { name.to_string_lossy().into_owned() }
                    )
                ),
                "done",
            ),
            Err(error) => (
                format!("Upgrade of {} failed", self.host),
                "failed".to_owned(),
                first_line(error),
                "sync_problem",
            ),
        };
        let args = self.common(&title, &subtitle, &content, icon);
        self.post(args);
    }

    fn common(&self, title: &str, subtitle: &str, content: &str, icon: &str) -> Vec<String> {
        let mut args: Vec<String> = [
            "notification",
            "send",
            "--id",
            ID,
            "--channel",
            ID,
            "--priority",
            "low",
            "--icon",
            icon,
            "--title",
            title,
            "--subtitle",
            subtitle,
            "--content",
            content,
        ]
        .map(str::to_owned)
        .to_vec();
        if let Some(log) = &self.log {
            let action = show_log_action(log);
            args.extend([
                "--action".to_owned(),
                action.clone(),
                "--button1".to_owned(),
                "Show log".to_owned(),
                "--button1-action".to_owned(),
                action,
            ]);
        }
        args
    }

    fn post(&mut self, args: Vec<String>) {
        self.changed = false;
        self.posted = Instant::now();
        if !self.notify {
            return;
        }
        if let Err(error) = (self.sender)(&args) {
            self.notify = false;
            eprintln!("nixpp: no upgrade notification ({error}); the upgrade continues");
        }
    }
}

/// Subtitle and content for Nix's progress: "building rworker-0.1.0
/// (12/115)" and "12/115 built, 300/1320 fetched".
fn nix_texts(nix: &NixProgress) -> Option<(String, String)> {
    let mut counts = Vec::new();
    if nix.to_build > 0 {
        counts.push(format!(
            "{}/{} built",
            nix.built.min(nix.to_build),
            nix.to_build
        ));
    }
    if nix.to_copy > 0 {
        counts.push(format!(
            "{}/{} fetched",
            nix.copied.min(nix.to_copy),
            nix.to_copy
        ));
    }
    let subtitle = match (&nix.building, nix.to_build > 0, nix.to_copy > 0) {
        (Some(name), true, _) => format!(
            "building {name} ({}/{})",
            nix.built.min(nix.to_build),
            nix.to_build
        ),
        (_, _, true) => format!("fetching ({}/{})", nix.copied.min(nix.to_copy), nix.to_copy),
        (_, true, false) => format!(
            "building ({}/{})",
            nix.built.min(nix.to_build),
            nix.to_build
        ),
        _ => return None,
    };
    Some((subtitle, counts.join(", ")))
}

/// The last line of the log.
fn outcome_line(outcome: Result<&Path, &str>) -> String {
    match outcome {
        Ok(generation) => format!(
            ":: done, switched to {}",
            generation.file_name().map_or_else(
                || generation.display().to_string(),
                |name| { name.to_string_lossy().into_owned() }
            )
        ),
        Err(error) => format!(":: failed: {error}"),
    }
}

/// The action that follows the log in a new terminal session.
fn show_log_action(log: &Path) -> String {
    format!(
        "tpp session new --name 'nixpp logs' -- tail -n +1 -F {}",
        shell_quote(&log.to_string_lossy())
    )
}

fn shell_quote(text: &str) -> String {
    format!("'{}'", text.replace('\'', r"'\''"))
}

/// The first line of an error, short enough for a notification.
fn first_line(text: &str) -> String {
    let line = text.lines().next().unwrap_or_default().trim();
    match line.char_indices().nth(200) {
        Some((end, _)) => format!("{}…", &line[..end]),
        None => line.to_owned(),
    }
}

/// Run `tpp ARGS` with [`SEND_TIMEOUT`].
fn send(args: &[String]) -> Result<(), String> {
    let mut child = Command::new("tpp")
        .args(args)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .map_err(|error| format!("tpp: {error}"))?;
    let deadline = Instant::now() + SEND_TIMEOUT;
    loop {
        match child.try_wait() {
            Ok(Some(status)) if status.success() => return Ok(()),
            Ok(Some(status)) => return Err(format!("tpp notification send: {status}")),
            Ok(None) if Instant::now() < deadline => std::thread::sleep(Duration::from_millis(50)),
            Ok(None) => {
                let _ = child.kill();
                let _ = child.wait();
                return Err("tpp notification send timed out".to_owned());
            }
            Err(error) => return Err(format!("tpp: {error}")),
        }
    }
}

/// Standard error copied to a file: fd 2 becomes a pipe whose reader writes
/// to the original standard error and to the log.
struct Tee {
    /// The original standard error, put back by [`Tee::stop`].
    original: OwnedFd,
    copier: JoinHandle<()>,
}

impl Tee {
    fn start(path: &Path, notifier: Arc<Mutex<Notifier>>) -> std::io::Result<Self> {
        if let Some(parent) = path.parent() {
            fs::create_dir_all(parent)?;
        }
        let mut log = OpenOptions::new()
            .write(true)
            .create(true)
            .truncate(true)
            .mode(0o600)
            .open(path)?;
        let original = dup(2)?;
        let mut terminal = File::from(dup(original.as_raw_fd())?);
        let (reader, writer) = pipe()?;
        // SAFETY: dup2 only replaces fd 2 with the pipe's write end.
        if unsafe { libc::dup2(writer.as_raw_fd(), 2) } < 0 {
            return Err(std::io::Error::last_os_error());
        }
        drop(writer);
        let mut reader = File::from(reader);
        let copier = std::thread::spawn(move || {
            let mut buffer = [0u8; 8192];
            loop {
                // Wake up now and then to show the latest activity even when
                // the output pauses (a long build step).
                if !readable(&reader, TICK) {
                    lock(&notifier).tick();
                    continue;
                }
                match reader.read(&mut buffer) {
                    Ok(0) => break,
                    Ok(n) => {
                        let _ = terminal.write_all(&buffer[..n]);
                        let _ = log.write_all(&buffer[..n]);
                        lock(&notifier).tick();
                    }
                    Err(error) if error.kind() == std::io::ErrorKind::Interrupted => {}
                    Err(_) => break,
                }
            }
        });
        Ok(Self { original, copier })
    }

    /// Put the original standard error back and let the copy drain. A
    /// program that still holds the pipe keeps it open; then stop waiting.
    fn stop(self) {
        let _ = std::io::stderr().flush();
        // SAFETY: dup2 puts the saved descriptor back on fd 2, which closes
        // this process's last write end of the pipe.
        unsafe { libc::dup2(self.original.as_raw_fd(), 2) };
        let deadline = Instant::now() + DRAIN_TIMEOUT;
        while !self.copier.is_finished() && Instant::now() < deadline {
            std::thread::sleep(Duration::from_millis(10));
        }
        if self.copier.is_finished() {
            let _ = self.copier.join();
        }
    }
}

/// Whether `file` has input (or is closed) within `timeout`. An error counts
/// as readable, so the following read reports it.
fn readable(file: &File, timeout: Duration) -> bool {
    let mut poll = libc::pollfd {
        fd: file.as_raw_fd(),
        events: libc::POLLIN,
        revents: 0,
    };
    let millis = libc::c_int::try_from(timeout.as_millis()).unwrap_or(libc::c_int::MAX);
    // SAFETY: one valid pollfd for the duration of the call.
    unsafe { libc::poll(&mut poll, 1, millis) != 0 }
}

fn dup(fd: i32) -> std::io::Result<OwnedFd> {
    // SAFETY: F_DUPFD_CLOEXEC returns a new descriptor this function owns.
    let new = unsafe { libc::fcntl(fd, libc::F_DUPFD_CLOEXEC, 3) };
    if new < 0 {
        return Err(std::io::Error::last_os_error());
    }
    // SAFETY: `new` is a fresh descriptor owned by nobody else.
    Ok(unsafe { OwnedFd::from_raw_fd(new) })
}

fn pipe() -> std::io::Result<(OwnedFd, OwnedFd)> {
    let mut fds = [0; 2];
    // SAFETY: pipe2 fills `fds` with two new descriptors on success.
    if unsafe { libc::pipe2(fds.as_mut_ptr(), libc::O_CLOEXEC) } < 0 {
        return Err(std::io::Error::last_os_error());
    }
    // SAFETY: both descriptors are fresh and owned by nobody else.
    Ok(unsafe { (OwnedFd::from_raw_fd(fds[0]), OwnedFd::from_raw_fd(fds[1])) })
}

#[cfg(test)]
mod tests {
    use super::*;

    type Calls = Arc<Mutex<Vec<Vec<String>>>>;

    fn recording(fail: bool) -> (Upgrade, Calls) {
        let calls = Calls::default();
        let seen = Arc::clone(&calls);
        let upgrade = Upgrade::with_sender(
            "mp4",
            Some(PathBuf::from("/home/u/.local/state/nixpp/upgrade.log")),
            Box::new(move |args| {
                seen.lock().unwrap().push(args.to_vec());
                if fail {
                    Err("no permission".to_owned())
                } else {
                    Ok(())
                }
            }),
        );
        (upgrade, calls)
    }

    fn value(args: &[String], option: &str) -> Option<String> {
        let at = args.iter().position(|arg| arg == option)?;
        args.get(at + 1).cloned()
    }

    #[test]
    fn stages_update_one_ongoing_notification_with_progress() {
        let (mut upgrade, calls) = recording(false);
        upgrade.stage(Stage::Build);
        upgrade.stage(Stage::Prepare);
        upgrade.stage(Stage::ThoroughCheck);
        upgrade.finish(Ok(Path::new("/nix/store/abc-termuxpp-system-mp4")));
        let calls = calls.lock().unwrap();
        assert_eq!(calls.len(), 4);
        for call in calls.iter() {
            assert_eq!(value(call, "--id").as_deref(), Some(ID));
            assert_eq!(value(call, "--channel").as_deref(), Some(ID));
            assert_eq!(value(call, "--button1").as_deref(), Some("Show log"));
            assert_eq!(
                value(call, "--button1-action").as_deref(),
                Some(
                    "tpp session new --name 'nixpp logs' -- tail -n +1 -F \
                     '/home/u/.local/state/nixpp/upgrade.log'"
                )
            );
        }
        assert_eq!(value(&calls[0], "--progress").as_deref(), Some("0/100"));
        assert_eq!(
            value(&calls[0], "--subtitle").as_deref(),
            Some("building the system")
        );
        assert_eq!(value(&calls[1], "--progress").as_deref(), Some("90/100"));
        assert!(calls[2].iter().any(|arg| arg == "--ongoing"));
        let last = &calls[3];
        assert!(!last.iter().any(|arg| arg == "--ongoing"));
        assert!(!last.iter().any(|arg| arg.starts_with("--progress")));
        assert_eq!(value(last, "--title").as_deref(), Some("Upgraded mp4"));
        assert_eq!(
            value(last, "--content").as_deref(),
            Some("switched to abc-termuxpp-system-mp4")
        );
    }

    #[test]
    fn a_failed_notification_is_not_tried_again() {
        let (mut upgrade, calls) = recording(true);
        upgrade.verifying();
        upgrade.stage(Stage::Switch);
        upgrade.finish(Err("build failed\nmore"));
        assert_eq!(calls.lock().unwrap().len(), 1);
    }

    #[test]
    fn failures_show_the_first_line_of_the_error() {
        let (upgrade, calls) = recording(false);
        upgrade.finish(Err("the build worker command failed\ndetails"));
        let calls = calls.lock().unwrap();
        assert_eq!(
            value(&calls[0], "--content").as_deref(),
            Some("the build worker command failed")
        );
        assert_eq!(
            value(&calls[0], "--title").as_deref(),
            Some("Upgrade of mp4 failed")
        );
    }

    #[test]
    fn without_a_log_there_is_no_log_button() {
        let mut upgrade = Upgrade::with_sender("p11", None, Box::new(|_| Ok(())));
        let args = lock(&upgrade.notifier).common("t", "s", "c", "done");
        assert!(!args.iter().any(|arg| arg == "--button1"));
        upgrade.verifying();
    }

    #[test]
    fn print_log_follows_until_the_upgrade_ends() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("upgrade.log");
        fs::write(&path, "one\n").unwrap();
        let mut out = Vec::new();
        let mut polls = 0;
        let log = path.clone();
        print_log(
            &path,
            &mut out,
            true,
            &mut || {
                polls += 1;
                match polls {
                    2 => fs::write(&log, "one\ntwo\n").unwrap(),
                    // a new upgrade starts over
                    3 => fs::write(&log, "new\n").unwrap(),
                    _ => {}
                }
                polls < 4
            },
            Duration::ZERO,
        )
        .unwrap();
        assert_eq!(String::from_utf8(out).unwrap(), "one\ntwo\nnew\n");
    }

    #[test]
    fn print_log_without_follow_prints_once_and_needs_a_log() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("upgrade.log");
        let error =
            print_log(&path, &mut Vec::new(), false, &mut || true, Duration::ZERO).unwrap_err();
        assert_eq!(error.kind(), std::io::ErrorKind::NotFound);
        fs::write(&path, "done\n").unwrap();
        let mut out = Vec::new();
        print_log(
            &path,
            &mut out,
            false,
            &mut || panic!("not asked"),
            Duration::ZERO,
        )
        .unwrap();
        assert_eq!(out, b"done\n");
    }

    #[test]
    fn steps_and_nix_progress_move_one_bar_forward() {
        let (mut upgrade, calls) = recording(false);
        upgrade.stage(Stage::Build);
        {
            let mut notifier = lock(&upgrade.notifier);
            notifier.event(&Event::Step(Step::Evaluate("gha-1".to_owned())));
            let mut nix = NixProgress {
                built: 0,
                to_build: 2,
                copied: 0,
                to_copy: 2,
                building: Some("a".to_owned()),
            };
            notifier.event(&Event::Nix(nix.clone()));
            notifier.tick();
            assert_eq!(calls.lock().unwrap().len(), 2, "too soon");
            nix.built = 1;
            nix.copied = 1;
            notifier.event(&Event::Nix(nix.clone()));
            notifier.posted -= DETAIL_INTERVAL;
            notifier.tick();
            // A bigger batch after a small one moves the build's share back.
            nix.to_copy = 10;
            notifier.event(&Event::Nix(nix));
            notifier.posted -= DETAIL_INTERVAL;
            notifier.tick();
            // A step back (releasing after copying) keeps the bar.
            notifier.event(&Event::Step(Step::Copy("the worker".to_owned())));
            notifier.event(&Event::Step(Step::Release("gha-1".to_owned())));
            notifier.event(&Event::Step(Step::Upload));
        }
        let calls = calls.lock().unwrap();
        let progress: Vec<_> = calls
            .iter()
            .map(|call| value(call, "--progress").unwrap())
            .collect();
        assert_eq!(
            progress,
            [
                "0/100", "10/100", "47/100", "29/100", "82/100", "88/100", "88/100"
            ]
        );
        assert_eq!(
            value(&calls[1], "--subtitle").as_deref(),
            Some("evaluating on gha-1")
        );
        assert_eq!(
            value(&calls[2], "--subtitle").as_deref(),
            Some("building a (1/2)")
        );
        assert_eq!(
            value(&calls[2], "--content").as_deref(),
            Some("1/2 built, 1/2 fetched")
        );
        assert_eq!(
            value(&calls[6], "--subtitle").as_deref(),
            Some("uploading to the signed cache")
        );
    }

    #[test]
    fn nothing_is_shown_after_the_outcome() {
        let (upgrade, calls) = recording(false);
        let notifier = Arc::clone(&upgrade.notifier);
        upgrade.finish(Ok(Path::new("/nix/store/abc-system")));
        let mut notifier = lock(&notifier);
        notifier.event(&Event::Step(Step::Copy("the worker".to_owned())));
        notifier.changed = true;
        notifier.posted -= DETAIL_INTERVAL;
        notifier.tick();
        assert_eq!(calls.lock().unwrap().len(), 1);
    }

    #[test]
    fn the_log_ends_with_the_outcome() {
        assert_eq!(
            outcome_line(Ok(Path::new("/nix/store/abc-termuxpp-system-mp4"))),
            ":: done, switched to abc-termuxpp-system-mp4"
        );
        assert_eq!(
            outcome_line(Err("the build worker command failed\ndetails")),
            ":: failed: the build worker command failed\ndetails"
        );
    }

    #[test]
    fn long_errors_are_shortened() {
        let long = "x".repeat(300);
        assert_eq!(first_line(&long).chars().count(), 201);
        assert_eq!(shell_quote("it's"), r"'it'\''s'");
    }
}
