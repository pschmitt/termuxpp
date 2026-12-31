//! Prune system generations without racing a launch or activation.

use crate::controller::{self, CONTROL_LOCK};
use crate::error::{Error, Result};
use crate::fsutil::{FileLock, atomic_write, read_bounded};
use crate::guest::GCROOTS;
use crate::store::{is_candidate_name, is_store_root};
use serde::{Deserialize, Serialize};
use std::collections::HashSet;
use std::fs;
use std::os::unix::fs::MetadataExt;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::time::SystemTime;

const HISTORY: &str = "system-pruned";
const LEASE: &str = ".session-lock";
const BASELINE: &str = "root/nix/var/nix/gcroots/termuxpp-system-baseline";
const RETIRED: &str = ".retired-";

#[derive(Debug, Serialize)]
pub struct Report {
    pub dry_run: bool,
    pub deferred: Option<&'static str>,
    pub prune: Vec<String>,
    pub retained: Vec<String>,
    /// Generations past the retention count kept because a session uses them.
    pub in_use: Vec<String>,
}

#[derive(Deserialize, Serialize)]
struct HistoryRecord {
    prepared: SystemTime,
    home_manager: String,
}

fn candidate(runtime: &Path, name: &str) -> PathBuf {
    runtime.join("system-candidates").join(name)
}

fn check_directory(directory: &Path) -> Result<()> {
    match fs::symlink_metadata(directory) {
        Ok(metadata) if !metadata.is_dir() => Err(Error::invalid(
            "generation data directory is not a real directory",
        )),
        Ok(_) => Ok(()),
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => Ok(()),
        Err(error) => Err(error.into()),
    }
}

fn read_history(runtime: &Path, name: &str) -> Result<Option<HistoryRecord>> {
    let path = runtime.join(HISTORY).join(name);
    match fs::symlink_metadata(&path) {
        Ok(metadata) if metadata.is_file() => {
            Ok(Some(serde_json::from_slice(&read_bounded(&path, 4096)?)?))
        }
        Ok(_) => Err(Error::invalid("invalid pruned generation record")),
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => Ok(None),
        Err(error) => Err(error.into()),
    }
}

fn generation_time(runtime: &Path, name: &str) -> Result<Option<SystemTime>> {
    check_directory(&runtime.join(HISTORY))?;
    if let Some(record) = read_history(runtime, name)? {
        return Ok(Some(record.prepared));
    }
    let path = candidate(runtime, name).join("generation");
    match fs::symlink_metadata(path) {
        Ok(metadata) if metadata.is_file() => Ok(Some(metadata.modified()?)),
        Ok(_) => Err(Error::invalid("invalid generation record")),
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => Ok(None),
        Err(error) => Err(error.into()),
    }
}

/// A pruned pin is still comparable to the active generation.
pub fn pin_is_obsolete(runtime: &Path, pin: &str) -> Result<bool> {
    if !is_candidate_name(pin) {
        return Err(Error::invalid("invalid cache pin generation"));
    }
    let _lock = FileLock::acquire(&runtime.join(CONTROL_LOCK))?;
    let generations = controller::generations(runtime)?;
    let Some(active) = generations.iter().find(|item| item.current) else {
        return Ok(false);
    };
    let Some(active_time) = generation_time(runtime, &active.generation)? else {
        return Err(Error::invalid("active generation record is missing"));
    };
    Ok(generation_time(runtime, pin)?
        .is_some_and(|time| (time, pin) <= (active_time, active.generation.as_str())))
}

fn inode(metadata: &fs::Metadata) -> (u64, u64) {
    (metadata.dev(), metadata.ino())
}

/// A field of /proc/PID/stat after the process name: 0 is the state, 1 the parent.
fn process_field(proc_entry: &Path, index: usize) -> Option<String> {
    let record = fs::read_to_string(proc_entry.join("stat")).ok()?;
    let field = record.rsplit_once(") ")?.1.split_whitespace().nth(index)?;
    Some(field.to_owned())
}

fn process_parent(proc_entry: &Path) -> Option<u32> {
    process_field(proc_entry, 1)?.parse().ok()
}

/// Ended, but not yet collected by its parent: it has no executable and no
/// open files any more, and so uses no generation. The controller leaves such
/// a process behind for a moment after each check it runs.
fn has_ended(proc_entry: &Path) -> bool {
    process_field(proc_entry, 0).is_some_and(|state| matches!(state.as_str(), "Z" | "X"))
}

enum Executable {
    /// The runtime's current launcher.
    Launcher,
    /// A launcher replaced on disk since the process started. Its session
    /// still holds the lease it inherited, so it is checked like a current one.
    Replaced,
    /// A launcher process whose executable cannot be inspected.
    Unknown,
    Other,
}

fn executable(process: &Path, launcher: (u64, u64)) -> Executable {
    match fs::metadata(process.join("exe")) {
        Ok(executable) if inode(&executable) == launcher => Executable::Launcher,
        Ok(_) => {
            if fs::read_link(process.join("exe"))
                .is_ok_and(|exe| exe.ends_with("launcher (deleted)"))
            {
                Executable::Replaced
            } else {
                Executable::Other
            }
        }
        Err(_) => {
            if fs::read_to_string(process.join("comm")).is_ok_and(|name| name.trim() == "launcher")
                && !has_ended(process)
            {
                Executable::Unknown
            } else {
                Executable::Other
            }
        }
    }
}

/// Sessions started by an earlier launcher script do not have leases. Defer
/// cleanup if a top-level launcher for this runtime cannot prove its lease.
/// A launcher replaced after a switch keeps its session's lease on fd 8, so
/// it protects only its own generation instead of deferring all cleanup.
fn has_unleased_sessions(runtime: &Path, generations: &[controller::Generation]) -> Result<bool> {
    let script = read_bounded(&runtime.join("session.sh"), 64 * 1024)?;
    if script != include_bytes!("assets/session.sh") {
        return Ok(true);
    }
    let launcher = inode(&fs::metadata(runtime.join("launcher"))?);
    let proc = Path::new("/android/proc");
    let leases: HashSet<_> = generations
        .iter()
        .filter_map(|generation| {
            fs::symlink_metadata(candidate(runtime, &generation.generation).join(LEASE))
                .ok()
                .filter(fs::Metadata::is_file)
                .map(|metadata| inode(&metadata))
        })
        .collect();
    // SAFETY: geteuid has no preconditions and cannot fail.
    let uid = unsafe { libc::geteuid() };
    for entry in fs::read_dir(proc)? {
        let path = entry?.path();
        if path
            .file_name()
            .and_then(|name| name.to_str())
            .and_then(|name| name.parse::<u32>().ok())
            .is_none()
        {
            continue;
        }
        let Ok(owner) = fs::metadata(&path) else {
            continue;
        };
        if owner.uid() != uid {
            continue;
        }
        match executable(&path, launcher) {
            Executable::Launcher | Executable::Replaced => {}
            Executable::Unknown => return Ok(true),
            Executable::Other => continue,
        }
        if fs::metadata(path.join("fd/8")).is_ok_and(|fd| leases.contains(&inode(&fd))) {
            continue;
        }
        if let Some(parent) = process_parent(&path)
            && matches!(
                executable(&proc.join(parent.to_string()), launcher),
                Executable::Launcher | Executable::Replaced
            )
        {
            // An inner launcher is protected by its top-level launcher.
            continue;
        }
        if path.exists() {
            return Ok(true);
        }
    }
    Ok(false)
}

fn retired_path(runtime: &Path, name: &str) -> PathBuf {
    candidate(runtime, &format!("{RETIRED}{name}"))
}

fn finish_retired(runtime: &Path, name: &str) -> Result<()> {
    let path = retired_path(runtime, name);
    if !fs::symlink_metadata(&path)?.is_dir() || read_history(runtime, name)?.is_none() {
        return Err(Error::invalid("invalid interrupted generation prune"));
    }
    let root = runtime.join(GCROOTS).join(name);
    match fs::read_link(&root) {
        Ok(target) if target == Path::new("/nix/store").join(name) => fs::remove_file(root)?,
        Ok(_) => {
            return Err(Error::invalid(
                "generation GC root points outside its store path",
            ));
        }
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => {}
        Err(error) => return Err(error.into()),
    }
    fs::remove_dir_all(path)?;
    Ok(())
}

fn remember(runtime: &Path, name: &str) -> Result<()> {
    let directory = runtime.join(HISTORY);
    fs::create_dir_all(&directory)?;
    let path = directory.join(name);
    if read_history(runtime, name)?.is_none() {
        let time = fs::metadata(candidate(runtime, name).join("generation"))?.modified()?;
        let candidate = controller::candidate_manifest(runtime, name)?;
        let record = HistoryRecord {
            prepared: time,
            home_manager: candidate.home_manager,
        };
        atomic_write(&path, &serde_json::to_string(&record)?)?;
    }
    Ok(())
}

fn retain(generations: &[controller::Generation], keep: usize) -> HashSet<&str> {
    let mut protected: HashSet<_> = generations
        .iter()
        .filter(|entry| entry.current || entry.previous)
        .map(|entry| entry.generation.as_str())
        .collect();
    for entry in generations.iter().rev() {
        if protected.len() >= keep {
            break;
        }
        protected.insert(&entry.generation);
    }
    protected
}

pub fn run(runtime: &Path, keep: usize, dry_run: bool) -> Result<Report> {
    if !dry_run && inode(&fs::metadata(runtime.join("root/nix"))?) != inode(&fs::metadata("/nix")?)
    {
        return Err(Error::invalid(
            "gc must run inside the guest that owns the selected runtime",
        ));
    }
    if !dry_run {
        let paths = crate::bootstrap::root_bootstrap_tools(runtime).map_err(|error| {
            Error::invalid(format!("cannot protect bootstrap tools: {error:#}"))
        })?;
        for path in paths {
            if !Path::new(&path).try_exists()? {
                let status = Command::new("nix")
                    .args([
                        "--refresh",
                        "copy",
                        "--from",
                        "https://cache.nixos.org",
                        &path,
                    ])
                    .stdin(Stdio::null())
                    .status()?;
                if !status.success() {
                    return Err(Error::invalid(format!(
                        "cannot restore bootstrap store path {path}: {status}"
                    )));
                }
            }
        }
        for path in ["/bin/sh", "/usr/bin/env"] {
            if !fs::metadata(path).is_ok_and(|metadata| {
                use std::os::unix::fs::PermissionsExt;
                metadata.is_file() && metadata.permissions().mode() & 0o111 != 0
            }) {
                return Err(Error::invalid(format!(
                    "bootstrap executable is missing or unusable: {path}"
                )));
            }
        }
    }
    run_with(runtime, keep, dry_run, has_unleased_sessions, || {
        prune_home_profiles(runtime)?;
        prune_user_profile()?;
        release_baseline(runtime)?;
        let status = Command::new("nix")
            .args(["store", "gc"])
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .status()?;
        if !status.success() {
            return Err(Error::invalid(format!(
                "Nix store garbage collection failed: {status}"
            )));
        }
        Ok(())
    })
}

/// Select only standard Nix profile links to a retired HM closure. The active
/// profile may have been activated independently of nixpp, so protect it too.
fn obsolete_home_links(profile: &Path, retired: &HashSet<PathBuf>) -> Result<Vec<String>> {
    let Some(directory) = profile.parent() else {
        return Ok(Vec::new());
    };
    if !directory.exists() {
        return Ok(Vec::new());
    }
    let selected = match fs::read_link(profile) {
        Ok(path) => Some(path),
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => None,
        Err(error) => return Err(error.into()),
    };
    let mut result = Vec::new();
    for entry in fs::read_dir(directory)? {
        let entry = entry?;
        let filename = entry.file_name();
        let Some(number) = filename
            .to_str()
            .and_then(|name| name.strip_prefix("home-manager-"))
            .and_then(|name| name.strip_suffix("-link"))
            .filter(|number| {
                !number.is_empty() && number.bytes().all(|byte| byte.is_ascii_digit())
            })
        else {
            continue;
        };
        if selected.as_deref().and_then(Path::file_name) == Some(filename.as_os_str()) {
            continue;
        }
        if entry.file_type()?.is_symlink() && retired.contains(&fs::read_link(entry.path())?) {
            result.push(number.to_owned());
        }
    }
    result.sort_unstable();
    Ok(result)
}

fn profiles_directory() -> Result<PathBuf> {
    std::env::var_os("XDG_STATE_HOME")
        .filter(|value| !value.is_empty())
        .map(PathBuf::from)
        .or_else(|| std::env::var_os("HOME").map(|home| PathBuf::from(home).join(".local/state")))
        .map(|state| state.join("nix/profiles"))
        .ok_or_else(|| Error::invalid("home profile GC requires HOME or XDG_STATE_HOME"))
}

/// Home Manager removes and adds its packages in the user's profile at each
/// activation, which leaves two versions of it behind that keep the packages
/// of every former system. No rollback uses them: it activates the system's own
/// Home Manager generation, which installs its packages again.
fn prune_user_profile() -> Result<()> {
    let profile = profiles_directory()?.join("profile");
    if !has_old_versions(&profile)? {
        return Ok(());
    }
    let status = Command::new("nix")
        .args(["profile", "wipe-history", "--profile"])
        .arg(profile)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .status()?;
    if !status.success() {
        return Err(Error::invalid(format!(
            "user profile pruning failed: {status}"
        )));
    }
    Ok(())
}

/// Whether PROFILE is a standard Nix profile with versions besides the one in use.
fn has_old_versions(profile: &Path) -> Result<bool> {
    let selected = match fs::read_link(profile) {
        Ok(path) => path,
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => return Ok(false),
        Err(error) => return Err(error.into()),
    };
    let (Some(directory), Some(name)) = (
        profile.parent(),
        profile.file_name().and_then(|name| name.to_str()),
    ) else {
        return Ok(false);
    };
    let version = |filename: &str| {
        filename
            .strip_prefix(name)
            .and_then(|rest| rest.strip_prefix('-'))
            .and_then(|rest| rest.strip_suffix("-link"))
            .is_some_and(|number| {
                !number.is_empty() && number.bytes().all(|byte| byte.is_ascii_digit())
            })
    };
    let Some(selected) = selected.file_name().and_then(|name| name.to_str()) else {
        return Ok(false);
    };
    if !version(selected) {
        return Ok(false);
    }
    for entry in fs::read_dir(directory)? {
        let filename = entry?.file_name();
        if filename
            .to_str()
            .is_some_and(|filename| filename != selected && version(filename))
        {
            return Ok(true);
        }
    }
    Ok(false)
}

/// The Home Manager generation from before the first switch is only needed as
/// long as a rollback can lead to it.
fn release_baseline(runtime: &Path) -> Result<()> {
    let root = runtime.join(BASELINE);
    let target = match fs::read_link(&root) {
        Ok(target) => target,
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => return Ok(()),
        Err(error) => return Err(error.into()),
    };
    let Some(state) = controller::read_state(runtime)? else {
        return Ok(());
    };
    let needed = state.current.is_none()
        || state.previous.is_none()
        || [&state.home_manager, &state.previous_home_manager]
            .into_iter()
            .flatten()
            .any(|home| Path::new(home) == target);
    if !needed {
        fs::remove_file(root)?;
    }
    Ok(())
}

fn prune_home_profiles(runtime: &Path) -> Result<()> {
    let history = runtime.join(HISTORY);
    if !history.exists() {
        return Ok(());
    }
    let mut protected: HashSet<_> = controller::generations(runtime)?
        .into_iter()
        .map(|generation| generation.home_manager)
        .collect();
    if let Some(state) = controller::read_state(runtime)? {
        protected.extend(state.home_manager);
        protected.extend(state.previous_home_manager);
    }
    let mut retired = HashSet::new();
    for entry in fs::read_dir(history)? {
        let name = entry?.file_name();
        let Some(name) = name.to_str().filter(|name| is_candidate_name(name)) else {
            continue;
        };
        if let Some(record) = read_history(runtime, name)?
            && is_store_root(&record.home_manager)
            && !protected.contains(&record.home_manager)
        {
            retired.insert(PathBuf::from(record.home_manager));
        }
    }
    if retired.is_empty() {
        return Ok(());
    }
    let profile = profiles_directory()?.join("home-manager");
    let obsolete = obsolete_home_links(&profile, &retired)?;
    if !obsolete.is_empty() {
        let status = Command::new("nix-env")
            .arg("--profile")
            .arg(profile)
            .arg("--delete-generations")
            .args(obsolete)
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .status()?;
        if !status.success() {
            return Err(Error::invalid(format!(
                "Home Manager profile pruning failed: {status}"
            )));
        }
    }
    Ok(())
}

fn run_with(
    runtime: &Path,
    keep: usize,
    dry_run: bool,
    unleased_sessions: impl FnOnce(&Path, &[controller::Generation]) -> Result<bool>,
    collect: impl FnOnce() -> Result<()>,
) -> Result<Report> {
    let runtime = fs::canonicalize(runtime)?;
    let _lock = FileLock::acquire(&runtime.join(CONTROL_LOCK))?;
    check_directory(&runtime.join(HISTORY))?;
    check_directory(&runtime.join(GCROOTS))?;
    let generations = controller::generations(&runtime)?;
    let protected = retain(&generations, keep);
    let mut report = Report {
        dry_run,
        deferred: None,
        prune: Vec::new(),
        retained: Vec::new(),
        in_use: Vec::new(),
    };
    if controller::pending_exists(&runtime)? {
        report.deferred = Some("an activation is unfinished; recover it first");
    } else if let Some(current) = generations.iter().find(|item| item.current) {
        if read_bounded(&runtime.join("current-system"), 4096)?
            != format!("{}\n", current.generation).as_bytes()
        {
            return Err(Error::invalid("system state and active selector disagree"));
        }
        if unleased_sessions(&runtime, &generations)? {
            report.deferred = Some(
                "a session is using the old launcher, or a job started over SSH still runs in the background; reopen the app and SSH sessions",
            );
        }
    } else {
        report.deferred = Some("there is no active managed generation");
    }
    if report.deferred.is_none() && !dry_run {
        for entry in fs::read_dir(runtime.join("system-candidates"))? {
            let entry = entry?;
            let filename = entry.file_name();
            if let Some(name) = filename
                .to_str()
                .and_then(|value| value.strip_prefix(RETIRED))
            {
                if !is_candidate_name(name) || candidate(&runtime, name).exists() {
                    return Err(Error::invalid("invalid retired generation directory"));
                }
                finish_retired(&runtime, name)?;
            }
        }
    }
    for generation in &generations {
        let name = &generation.generation;
        if protected.contains(name.as_str()) || report.deferred.is_some() {
            report.retained.push(name.clone());
            continue;
        }
        let lease = candidate(&runtime, name).join(LEASE);
        if dry_run && !lease.try_exists()? {
            report.prune.push(name.clone());
            continue;
        }
        let Some(_lease) = FileLock::try_acquire(&lease)? else {
            report.retained.push(name.clone());
            report.in_use.push(name.clone());
            continue;
        };
        report.prune.push(name.clone());
        if !dry_run {
            remember(&runtime, name)?;
            fs::rename(candidate(&runtime, name), retired_path(&runtime, name))?;
            finish_retired(&runtime, name)?;
        }
    }
    if !dry_run && report.deferred.is_none() {
        collect()?;
    }
    Ok(report)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testutil::Fixture;
    use serde_json::json;
    use std::os::unix::fs::symlink;
    use std::time::{Duration, UNIX_EPOCH};

    fn add_candidate(fixture: &Fixture, letter: char, seconds: u64) -> String {
        let name = format!("{}-termuxpp-system-test", letter.to_string().repeat(32));
        let directory = candidate(&fixture.runtime, &name);
        fs::create_dir_all(&directory).unwrap();
        let record = directory.join("generation");
        fs::write(&record, format!("/nix/store/{name}\n")).unwrap();
        fs::File::open(&record)
            .unwrap()
            .set_modified(UNIX_EPOCH + Duration::from_secs(seconds))
            .unwrap();
        fs::write(
            directory.join("manifest.json"),
            fixture.manifest.to_string(),
        )
        .unwrap();
        let roots = fixture.runtime.join(GCROOTS);
        fs::create_dir_all(&roots).unwrap();
        symlink(Path::new("/nix/store").join(&name), roots.join(&name)).unwrap();
        name
    }

    fn select(fixture: &Fixture, active: &str, previous: &str) {
        fs::write(
            fixture.runtime.join("system-state.json"),
            json!({
                "current": active, "previous": previous,
                "homeManager": fixture.home, "previousHomeManager": fixture.baseline,
            })
            .to_string(),
        )
        .unwrap();
        fs::write(
            fixture.runtime.join("current-system"),
            format!("{active}\n"),
        )
        .unwrap();
    }

    #[test]
    fn retention_counts_the_active_and_rollback_generations() {
        let fixture = Fixture::new();
        let active = add_candidate(&fixture, 'b', 10);
        let previous = add_candidate(&fixture, 'c', 20);
        let old = add_candidate(&fixture, 'd', 30);
        select(&fixture, &active, &previous);
        let generations = controller::generations(&fixture.runtime).unwrap();
        assert_eq!(
            retain(&generations, 1),
            HashSet::from([active.as_str(), previous.as_str()])
        );
        assert_eq!(
            retain(&generations, 3),
            HashSet::from([active.as_str(), previous.as_str(), fixture.name.as_str()])
        );
        assert!(!retain(&generations, 3).contains(old.as_str()));
    }

    #[test]
    fn retired_cleanup_removes_the_root_and_preserves_pin_age() {
        let fixture = Fixture::new();
        let old = add_candidate(&fixture, 'b', 10);
        let active = add_candidate(&fixture, 'c', 20);
        select(&fixture, &active, &fixture.name);
        remember(&fixture.runtime, &old).unwrap();
        fs::rename(
            candidate(&fixture.runtime, &old),
            retired_path(&fixture.runtime, &old),
        )
        .unwrap();
        assert!(pin_is_obsolete(&fixture.runtime, &old).unwrap());
        finish_retired(&fixture.runtime, &old).unwrap();
        assert!(pin_is_obsolete(&fixture.runtime, &old).unwrap());
        assert!(fs::symlink_metadata(fixture.runtime.join(GCROOTS).join(&old)).is_err());
        assert!(!retired_path(&fixture.runtime, &old).exists());
        assert!(!pin_is_obsolete(&fixture.runtime, &fixture.name).unwrap());
        assert!(pin_is_obsolete(&fixture.runtime, "../invalid").is_err());
    }

    #[test]
    fn dry_run_and_prune_keep_leased_generations() {
        let fixture = Fixture::new();
        let old = add_candidate(&fixture, 'b', 10);
        let leased = add_candidate(&fixture, 'c', 15);
        let active = add_candidate(&fixture, 'd', 25);
        select(&fixture, &active, &fixture.name);
        let guard = FileLock::acquire(&candidate(&fixture.runtime, &leased).join(LEASE)).unwrap();
        let summary = run_with(
            &fixture.runtime,
            2,
            true,
            |_, _| Ok(false),
            || panic!("dry-run started Nix store GC"),
        )
        .unwrap();
        assert_eq!(summary.prune, vec![old.clone()]);
        assert!(!candidate(&fixture.runtime, &old).join(LEASE).exists());
        assert!(!fixture.runtime.join(HISTORY).exists());
        assert_eq!(summary.in_use, vec![leased.clone()]);
        let summary = run_with(&fixture.runtime, 2, false, |_, _| Ok(false), || Ok(())).unwrap();
        assert_eq!(summary.prune, vec![old.clone()]);
        assert_eq!(summary.in_use, vec![leased.clone()]);
        assert!(!candidate(&fixture.runtime, &old).exists());
        assert!(candidate(&fixture.runtime, &leased).exists());
        assert!(pin_is_obsolete(&fixture.runtime, &old).unwrap());
        drop(guard);
    }

    #[test]
    fn gc_defers_without_mutating_an_interrupted_activation() {
        let fixture = Fixture::new();
        let active = add_candidate(&fixture, 'b', 30);
        let previous = add_candidate(&fixture, 'c', 25);
        select(&fixture, &active, &previous);
        fs::write(fixture.runtime.join("system-pending.json"), "{}").unwrap();
        let summary = run_with(
            &fixture.runtime,
            1,
            false,
            |_, _| panic!("GC inspected sessions during an unfinished activation"),
            || panic!("GC collected during an unfinished activation"),
        )
        .unwrap();
        assert!(summary.deferred.is_some());
        assert!(summary.prune.is_empty());
        assert!(fixture.candidate.exists());
        assert!(!fixture.runtime.join(HISTORY).exists());
    }

    #[test]
    fn home_profile_pruning_keeps_the_active_link_and_unrelated_history() {
        let directory = tempfile::tempdir().unwrap();
        let profile = directory.path().join("home-manager");
        let retired = "/nix/store/retired-home-manager-generation";
        symlink(retired, directory.path().join("home-manager-1-link")).unwrap();
        symlink(retired, directory.path().join("home-manager-2-link")).unwrap();
        symlink(
            "/nix/store/independent-home-manager-generation",
            directory.path().join("home-manager-3-link"),
        )
        .unwrap();
        symlink("home-manager-2-link", &profile).unwrap();
        assert_eq!(
            obsolete_home_links(&profile, &HashSet::from([PathBuf::from(retired)])).unwrap(),
            ["1"]
        );
    }

    #[test]
    fn a_user_profile_has_old_versions_only_besides_the_one_in_use() {
        let directory = tempfile::tempdir().unwrap();
        let profile = directory.path().join("profile");
        assert!(!has_old_versions(&profile).unwrap());
        symlink(
            "/nix/store/b-profile",
            directory.path().join("profile-7-link"),
        )
        .unwrap();
        symlink("profile-7-link", &profile).unwrap();
        symlink("/nix/store/c", directory.path().join("home-manager-3-link")).unwrap();
        symlink("/nix/store/c", directory.path().join("profile-x-link")).unwrap();
        assert!(!has_old_versions(&profile).unwrap());
        symlink(
            "/nix/store/a-profile",
            directory.path().join("profile-6-link"),
        )
        .unwrap();
        assert!(has_old_versions(&profile).unwrap());
    }

    #[test]
    fn the_baseline_is_released_once_no_rollback_leads_to_it() {
        let fixture = Fixture::new();
        let active = add_candidate(&fixture, 'b', 30);
        let previous = add_candidate(&fixture, 'c', 20);
        let root = fixture.runtime.join(BASELINE);
        fs::create_dir_all(root.parent().unwrap()).unwrap();
        release_baseline(&fixture.runtime).unwrap();
        symlink(&fixture.baseline, &root).unwrap();
        // The previous Home Manager generation still is the baseline.
        select(&fixture, &active, &previous);
        release_baseline(&fixture.runtime).unwrap();
        assert!(fs::symlink_metadata(&root).is_ok());
        let other = format!("/nix/store/{}-home-manager-generation", "d".repeat(32));
        fs::write(
            fixture.runtime.join("system-state.json"),
            json!({
                "current": active, "previous": previous,
                "homeManager": fixture.home, "previousHomeManager": other,
            })
            .to_string(),
        )
        .unwrap();
        release_baseline(&fixture.runtime).unwrap();
        assert!(fs::symlink_metadata(&root).is_err());
    }

    #[test]
    fn only_a_live_launcher_without_a_readable_executable_is_unknown() {
        let process = tempfile::tempdir().unwrap();
        fs::write(process.path().join("comm"), "launcher\n").unwrap();
        let state = |state: &str| {
            fs::write(
                process.path().join("stat"),
                format!("7 (a) b) {state} 1 7 7"),
            )
            .unwrap();
            executable(process.path(), (0, 0))
        };
        assert!(matches!(state("S"), Executable::Unknown));
        assert!(matches!(state("Z"), Executable::Other));
        assert_eq!(process_parent(process.path()), Some(1));
        fs::remove_file(process.path().join("stat")).unwrap();
        assert!(matches!(
            executable(process.path(), (0, 0)),
            Executable::Unknown
        ));
    }
}
