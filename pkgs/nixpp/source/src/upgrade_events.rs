//! Structured progress of an upgrade, for its notification.
//!
//! The steps nixpp takes on its own (leasing a worker, resolving the lock,
//! copying the system back, ...) are reported as [`Step`]s where they happen.
//! A Nix build on a worker runs with `--log-format internal-json`: [`NixLog`]
//! turns that event stream back into the usual human output and reports the
//! counters Nix keeps for its own progress bar (builds and copied paths, done
//! and expected), never matching the text of a message.
//!
//! Without a listener (anything but `upgrade` and `rebuild`) the events only
//! print their message.

use serde_json::Value;
use std::collections::HashMap;
use std::sync::Mutex;

/// One step of an upgrade outside Nix's own progress.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Step {
    /// Leasing a build worker of this profile.
    Lease(String),
    /// Resolving the flake lock on the worker.
    Lock,
    /// Evaluating and building on this worker.
    Evaluate(String),
    /// Uploading the system to the signed cache.
    Upload,
    /// Releasing this worker.
    Release(String),
    /// Checking the signed cache for the system.
    CheckCache,
    /// Copying the system to the phone from this source ("the worker").
    Copy(String),
}

impl Step {
    /// The line printed for the step.
    pub fn message(&self) -> String {
        match self {
            Self::Lease(profile) => format!("Leasing a build worker ({profile})…"),
            Self::Lock => "Resolving the flake lock on the worker…".to_owned(),
            Self::Evaluate(worker) => format!("Building the guest configuration on {worker}…"),
            Self::Upload => "Uploading the system to the signed cache…".to_owned(),
            Self::Release(worker) => format!("Releasing worker {worker}…"),
            Self::CheckCache => "Checking the signed cache…".to_owned(),
            Self::Copy(from) => format!("Copying the system from {from}…"),
        }
    }
}

/// Nix's counters: derivations built and store paths copied (fetched from
/// caches), done and expected, and the derivation it started building last.
///
/// Every batch of work Nix does (each input fetched during evaluation, then
/// the build itself) has its own Builds and CopyPaths activities, all at the
/// top level. Only those still running count, so a finished batch does not
/// add to the next one's totals.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct NixProgress {
    pub built: u64,
    pub to_build: u64,
    pub copied: u64,
    pub to_copy: u64,
    pub building: Option<String>,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Event {
    Step(Step),
    Nix(NixProgress),
}

type Listener = Box<dyn FnMut(&Event) + Send>;

static LISTENER: Mutex<Option<Listener>> = Mutex::new(None);

/// Send the events of this process to `listener` until [`stop_listening`].
pub fn listen(listener: Listener) {
    *LISTENER
        .lock()
        .unwrap_or_else(std::sync::PoisonError::into_inner) = Some(listener);
}

pub fn stop_listening() {
    *LISTENER
        .lock()
        .unwrap_or_else(std::sync::PoisonError::into_inner) = None;
}

fn emit(event: &Event) {
    let mut listener = LISTENER
        .lock()
        .unwrap_or_else(std::sync::PoisonError::into_inner);
    if let Some(listener) = listener.as_mut() {
        listener(event);
    }
}

/// Print the step's message and report the step.
pub fn step(step: Step) {
    eprintln!("{}", step.message());
    emit(&Event::Step(step));
}

/// The Nix options that make it report through its event stream.
pub const NIX_JSON: [&str; 2] = ["--log-format", "internal-json"];

/// Print Nix's event stream from `stderr` as its usual output, on a thread.
pub fn print_nix_stream(
    stderr: impl std::io::Read + Send + 'static,
) -> std::thread::JoinHandle<()> {
    std::thread::spawn(move || {
        let mut log = NixLog::default();
        let mut reader = std::io::BufReader::new(stderr);
        let mut line = Vec::new();
        loop {
            line.clear();
            match std::io::BufRead::read_until(&mut reader, b'\n', &mut line) {
                Ok(0) | Err(_) => break,
                Ok(_) => {
                    let text = String::from_utf8_lossy(&line);
                    if let Some(text) = log.line(text.trim_end_matches(['\n', '\r'])) {
                        eprintln!("{text}");
                    }
                }
            }
        }
    })
}

/// Nix activity types (`ActivityType` in Nix's logging.hh).
const ACT_COPY_PATHS: u64 = 103;
const ACT_BUILDS: u64 = 104;
const ACT_BUILD: u64 = 105;
/// Nix result types (`ResultType`).
const RES_BUILD_LOG_LINE: u64 = 101;
const RES_PROGRESS: u64 = 105;
const RES_POST_BUILD_LOG_LINE: u64 = 107;
/// Activities at Nix's default verbosity (`lvlInfo`) print their text.
const LEVEL_INFO: u64 = 3;

/// Decoder of `nix --log-format internal-json` output.
#[derive(Default)]
pub struct NixLog {
    /// Activity id → its type, and for builds the derivation's name.
    activities: HashMap<u64, (u64, Option<String>)>,
    /// Progress of each running Builds and CopyPaths activity:
    /// (type, done, expected).
    counters: HashMap<u64, (u64, u64, u64)>,
    progress: NixProgress,
}

impl NixLog {
    /// Take one line of Nix's standard error: the text to print, if any.
    /// Lines that are not Nix events (ssh's, a shell's) come back unchanged.
    pub fn line(&mut self, line: &str) -> Option<String> {
        let Some(json) = line.strip_prefix("@nix ") else {
            return Some(line.to_owned());
        };
        let Ok(event) = serde_json::from_str::<Value>(json) else {
            return Some(line.to_owned());
        };
        let number = |key: &str| event[key].as_u64().unwrap_or_default();
        let id = number("id");
        match event["action"].as_str().unwrap_or_default() {
            "msg" => event["msg"].as_str().map(str::to_owned),
            "start" => {
                let kind = number("type");
                let name = (kind == ACT_BUILD)
                    .then(|| event["fields"][0].as_str().map(derivation_name))
                    .flatten();
                if let Some(name) = &name {
                    self.progress.building = Some(name.clone());
                    self.report();
                }
                self.activities.insert(id, (kind, name));
                let text = event["text"].as_str().unwrap_or_default();
                (number("level") <= LEVEL_INFO && !text.is_empty()).then(|| text.to_owned())
            }
            "stop" => {
                self.activities.remove(&id);
                if self.counters.remove(&id).is_some() {
                    self.sum();
                    self.report();
                }
                None
            }
            "result" => match number("type") {
                RES_BUILD_LOG_LINE | RES_POST_BUILD_LOG_LINE => {
                    let text = event["fields"][0].as_str().unwrap_or_default();
                    let name = self
                        .activities
                        .get(&id)
                        .and_then(|(_, name)| name.as_deref())
                        .unwrap_or("build");
                    Some(format!("{name}> {text}"))
                }
                RES_PROGRESS => {
                    if let Some(&(kind, _)) = self.activities.get(&id)
                        && matches!(kind, ACT_BUILDS | ACT_COPY_PATHS)
                    {
                        let field = |index: usize| event["fields"][index].as_u64().unwrap_or(0);
                        self.counters.insert(id, (kind, field(0), field(1)));
                        self.sum();
                        self.report();
                    }
                    None
                }
                _ => None,
            },
            _ => None,
        }
    }

    fn sum(&mut self) {
        let total = |wanted: u64| {
            self.counters
                .values()
                .filter(|(kind, _, _)| *kind == wanted)
                .fold((0, 0), |(done, expected), (_, d, e)| {
                    (done + d, expected + e)
                })
        };
        (self.progress.built, self.progress.to_build) = total(ACT_BUILDS);
        (self.progress.copied, self.progress.to_copy) = total(ACT_COPY_PATHS);
    }

    fn report(&self) {
        emit(&Event::Nix(self.progress.clone()));
    }

    #[cfg(test)]
    fn progress(&self) -> &NixProgress {
        &self.progress
    }
}

/// "/nix/store/HASH-rworker-0.1.0.drv" → "rworker-0.1.0".
fn derivation_name(path: &str) -> String {
    crate::progress::store_name(path)
        .trim_end_matches(".drv")
        .to_owned()
}

#[cfg(test)]
mod tests {
    use super::*;

    const DRV: &str = "/nix/store/air59vmr8k9imqk8sm6jh2cb0fba81i9-rworker-0.1.0.drv";

    #[test]
    fn nix_events_print_like_nix_and_count_like_its_progress_bar() {
        let mut log = NixLog::default();
        let mut line = |text: String| log.line(&text);
        assert_eq!(
            line("Identity added: x".to_owned()).as_deref(),
            Some("Identity added: x")
        );
        assert_eq!(
            line(r#"@nix {"action":"msg","level":1,"msg":"warning: dirty"}"#.to_owned()).as_deref(),
            Some("warning: dirty")
        );
        line(r#"@nix {"action":"start","id":1,"level":0,"type":104,"text":"","fields":[]}"#.into());
        line(r#"@nix {"action":"start","id":2,"level":0,"type":103,"text":"","fields":[]}"#.into());
        line(r#"@nix {"action":"result","id":1,"type":105,"fields":[0,115,0,0]}"#.into());
        line(r#"@nix {"action":"result","id":2,"type":105,"fields":[300,1320,4,0]}"#.into());
        let start = format!(
            r#"@nix {{"action":"start","id":7,"level":3,"type":105,"text":"building '{DRV}'","fields":["{DRV}","",1,1]}}"#
        );
        assert_eq!(
            line(start).as_deref(),
            Some(format!("building '{DRV}'").as_str())
        );
        assert_eq!(
            line(
                r#"@nix {"action":"result","id":7,"type":101,"fields":["Compiling serde"]}"#.into()
            )
            .as_deref(),
            Some("rworker-0.1.0> Compiling serde")
        );
        line(r#"@nix {"action":"result","id":1,"type":105,"fields":[12,115,1,0]}"#.into());
        // A quiet activity (a substitution's sub-steps) prints nothing.
        assert_eq!(
            line(
                r#"@nix {"action":"start","id":9,"level":5,"type":101,"text":"query","fields":[]}"#
                    .into()
            ),
            None
        );
        assert_eq!(line(r#"@nix {"action":"stop","id":7}"#.into()), None);
        // An earlier batch that finished does not count.
        line(r#"@nix {"action":"start","id":3,"level":0,"type":103,"text":"","fields":[]}"#.into());
        line(r#"@nix {"action":"result","id":3,"type":105,"fields":[7,7,0,0]}"#.into());
        line(r#"@nix {"action":"stop","id":3}"#.into());
        assert_eq!(
            log.progress(),
            &NixProgress {
                built: 12,
                to_build: 115,
                copied: 300,
                to_copy: 1320,
                building: Some("rworker-0.1.0".to_owned()),
            }
        );
    }

    #[test]
    fn steps_keep_their_messages() {
        assert_eq!(
            Step::Lease("Hosted(\"linux-arm64\")".to_owned()).message(),
            "Leasing a build worker (Hosted(\"linux-arm64\"))…"
        );
        assert_eq!(
            Step::Evaluate("gha-1".to_owned()).message(),
            "Building the guest configuration on gha-1…"
        );
    }
}
