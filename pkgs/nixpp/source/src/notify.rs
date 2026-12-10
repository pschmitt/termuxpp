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
use std::fs::{self, File, OpenOptions};
use std::io::{Read, Write};
use std::os::fd::{AsRawFd, FromRawFd, OwnedFd};
use std::os::unix::fs::OpenOptionsExt;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::thread::JoinHandle;
use std::time::{Duration, Instant};

/// Notification id and channel (the app creates the channel on first use).
const ID: &str = "nixpp-upgrade";
/// How long one `tpp notification send` may take.
const SEND_TIMEOUT: Duration = Duration::from_secs(5);
/// How long the log copy may take to drain after the upgrade.
const DRAIN_TIMEOUT: Duration = Duration::from_secs(2);
/// Progress bar steps: check or build, prepare, switch, done.
const STEPS: u32 = 4;

/// Posts one `tpp` command line; the error says why it failed.
type Sender = Box<dyn FnMut(&[String]) -> Result<(), String>>;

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
    host: String,
    log: Option<PathBuf>,
    tee: Option<Tee>,
    /// Cleared after the first failed notification.
    notify: bool,
    sender: Sender,
}

impl Upgrade {
    /// Start logging to [`log_path`] and show the notification.
    pub fn start(host: &str) -> Self {
        let log = log_path();
        let tee = log.as_deref().and_then(|path| match Tee::start(path) {
            Ok(tee) => Some(tee),
            Err(error) => {
                eprintln!("nixpp: not logging to {}: {error}", path.display());
                None
            }
        });
        let log = tee.as_ref().and(log);
        Self::with_sender(host, log, tee, Box::new(send))
    }

    fn with_sender(host: &str, log: Option<PathBuf>, tee: Option<Tee>, sender: Sender) -> Self {
        Self {
            host: host.to_owned(),
            log,
            tee,
            notify: true,
            sender,
        }
    }

    /// The cache pin is being checked (published systems).
    pub fn verifying(&mut self) {
        self.running("checking the cache pin", Some(1));
    }

    /// A phase of the upgrade began.
    pub fn stage(&mut self, stage: Stage) {
        match stage {
            Stage::Build => self.running("building the system", None),
            Stage::Prepare => self.running("preparing the candidate", Some(2)),
            Stage::Switch => self.running("switching to the candidate", Some(3)),
            Stage::ThoroughCheck => {
                self.running("running the thorough runtime checks (slow)", Some(3))
            }
        }
    }

    /// Replace the ongoing notification with the outcome and stop logging.
    pub fn finish(mut self, outcome: Result<&Path, &str>) {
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
        if let Some(tee) = self.tee.take() {
            tee.stop();
        }
    }

    fn running(&mut self, subtitle: &str, step: Option<u32>) {
        let title = format!("Upgrading {}", self.host);
        let mut args = self.common(&title, subtitle, subtitle, "system_update_alt");
        args.extend(["--ongoing".to_owned(), "--alert-once".to_owned()]);
        match step {
            Some(step) => args.extend(["--progress".to_owned(), format!("{step}/{STEPS}")]),
            None => args.push("--progress-indeterminate".to_owned()),
        }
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
        if !self.notify {
            return;
        }
        if let Err(error) = (self.sender)(&args) {
            self.notify = false;
            eprintln!("nixpp: no upgrade notification ({error}); the upgrade continues");
        }
    }
}

/// The action that follows the log in a new terminal session.
fn show_log_action(log: &Path) -> String {
    format!(
        "tpp session new --name 'nixpp log' -- tail -n +1 -F {}",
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
    fn start(path: &Path) -> std::io::Result<Self> {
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
                match reader.read(&mut buffer) {
                    Ok(0) => break,
                    Ok(n) => {
                        let _ = terminal.write_all(&buffer[..n]);
                        let _ = log.write_all(&buffer[..n]);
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
    use std::cell::RefCell;
    use std::rc::Rc;

    fn recording(fail: bool) -> (Upgrade, Rc<RefCell<Vec<Vec<String>>>>) {
        let calls = Rc::new(RefCell::new(Vec::new()));
        let seen = Rc::clone(&calls);
        let upgrade = Upgrade::with_sender(
            "mp4",
            Some(PathBuf::from("/home/u/.local/state/nixpp/upgrade.log")),
            None,
            Box::new(move |args| {
                seen.borrow_mut().push(args.to_vec());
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
        let calls = calls.borrow();
        assert_eq!(calls.len(), 4);
        for call in calls.iter() {
            assert_eq!(value(call, "--id").as_deref(), Some(ID));
            assert_eq!(value(call, "--channel").as_deref(), Some(ID));
            assert_eq!(value(call, "--button1").as_deref(), Some("Show log"));
            assert_eq!(
                value(call, "--button1-action").as_deref(),
                Some(
                    "tpp session new --name 'nixpp log' -- tail -n +1 -F \
                     '/home/u/.local/state/nixpp/upgrade.log'"
                )
            );
        }
        assert!(calls[0].iter().any(|arg| arg == "--progress-indeterminate"));
        assert_eq!(
            value(&calls[0], "--subtitle").as_deref(),
            Some("building the system")
        );
        assert_eq!(value(&calls[1], "--progress").as_deref(), Some("2/4"));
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
        assert_eq!(calls.borrow().len(), 1);
    }

    #[test]
    fn failures_show_the_first_line_of_the_error() {
        let (upgrade, calls) = recording(false);
        upgrade.finish(Err("the build worker command failed\ndetails"));
        let calls = calls.borrow();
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
        let mut upgrade = Upgrade::with_sender("p11", None, None, Box::new(|_| Ok(())));
        let args = upgrade.common("t", "s", "c", "done");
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
    fn long_errors_are_shortened() {
        let long = "x".repeat(300);
        assert_eq!(first_line(&long).chars().count(), 201);
        assert_eq!(shell_quote("it's"), r"'it'\''s'");
    }
}
