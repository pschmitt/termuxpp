//! First-run handoff from a signed TermuxPP bootstrap to the isolated runtime.
//!
//! Every input (nixpp, the launcher, the seed and the manifest) comes from the
//! signed TermuxPP bundle; nothing is fetched from third parties.

use anyhow::{Context, Result, anyhow, ensure};
use sha2::{Digest, Sha256};
use std::ffi::OsString;
use std::fs::{self, DirBuilder, File, OpenOptions};
use std::io::{IsTerminal, Read};
use std::os::unix::fs::{DirBuilderExt, OpenOptionsExt};
use std::os::unix::process::CommandExt;
use std::path::{Path, PathBuf};
use std::process::Command;

use crate::bootstrap;

pub struct Inputs<'a> {
    pub seed: Option<&'a Path>,
    pub manifest: Option<&'a Path>,
    pub certificate: Option<&'a Path>,
    pub bootstrap_dir: Option<&'a Path>,
    pub user: &'a str,
}

pub fn default_runtime(home: &Path) -> Result<PathBuf> {
    ensure!(home.is_absolute(), "HOME must be an absolute path");
    Ok(home.join(".local/share/termuxpp-nix"))
}

/// What `nixpp login` has to do before it can enter the guest.
#[derive(Debug, PartialEq, Eq)]
pub enum Setup {
    /// The runtime is ready.
    Ready,
    /// A prepared runtime still needs its package import.
    Resume,
    /// There is no runtime yet.
    Init,
}

pub fn setup_state(runtime: &Path) -> Setup {
    if runtime.join("ready").is_file() {
        Setup::Ready
    } else if runtime.join("session.env").is_file() && runtime.join("packages.txt").is_file() {
        Setup::Resume
    } else {
        Setup::Init
    }
}

/// Where `nixpp init --archive-dir` keeps a dropped archive, unpacked, for
/// the first session's setup.
pub fn archive_directory(runtime: &Path) -> Result<PathBuf> {
    let mut name = runtime
        .file_name()
        .context("invalid runtime directory")?
        .to_os_string();
    name.push(".archive");
    Ok(runtime.with_file_name(name))
}

/// Unpack an archive dropped into `directory` and import the bootstrap
/// packages from it. Never fails: without a usable archive the first start
/// goes on as usual, from the network.
pub fn pick_up_archive(runtime: &Path, directory: &Path) {
    let picked = archive_directory(runtime).and_then(|target| {
        if let Some(parent) = target.parent() {
            DirBuilder::new()
                .recursive(true)
                .mode(0o700)
                .create(parent)?;
        }
        crate::archive::take_dropped(directory, &target, &mut ask_passphrase)
    });
    match picked {
        Ok(Some(unpacked)) => {
            eprintln!(
                "Using the archive for {}@{}",
                unpacked.manifest.user, unpacked.manifest.host
            );
            // Nix runs in the guest, which sees the native file system below /android.
            let cache = crate::lease::guest_path(&unpacked.cache());
            bootstrap::use_local_cache(format!("file://{}", cache.display()));
        }
        Ok(None) => {}
        Err(error) => eprintln!("nixpp: ignoring the dropped archive: {error:#}"),
    }
}

/// The dropped archive's passphrase: from the first-start dialog (one line
/// on stdin, after a `passphrase` event), else from the terminal.
fn ask_passphrase(retry: bool) -> Option<String> {
    if crate::progress::json() {
        crate::progress::passphrase(retry);
        let mut line = String::new();
        return match std::io::stdin().read_line(&mut line) {
            Ok(0) | Err(_) => None,
            Ok(_) => Some(line),
        };
    }
    if retry {
        eprintln!("That passphrase does not open the archive.");
    }
    crate::setup::prompt_secret("Archive passphrase").ok()
}

/// Finish setting up `runtime` when needed, then replace this process with
/// the guest login shell (`login.sh`), passing `args` to it. Returns only on
/// failure.
pub fn login(runtime: &Path, user: &str, args: &[OsString]) -> Result<u8> {
    let interactive = args.is_empty() && std::io::stdin().is_terminal();
    let kept = archive_directory(runtime)?;
    if kept.is_dir()
        && let Ok(unpacked) = crate::archive::Unpacked::open(&kept)
    {
        // A first start that did not finish still imports from the archive.
        let cache = crate::lease::guest_path(&unpacked.cache());
        bootstrap::use_local_cache(format!("file://{}", cache.display()));
    }
    match setup_state(runtime) {
        Setup::Ready => {}
        Setup::Resume => {
            eprintln!("Finishing the Nix setup…");
            bootstrap::resume(runtime)?;
        }
        Setup::Init => {
            eprintln!("Setting up Nix (first start)…");
            init(
                runtime,
                Inputs {
                    seed: None,
                    manifest: None,
                    certificate: None,
                    bootstrap_dir: None,
                    user,
                },
            )?;
        }
    }
    if interactive {
        crate::setup::finish_dropped_archive(runtime);
    }
    // Keep the launch scripts in step with this nixpp. login.sh starts the
    // native daemon, which supervises the guest services and the bridge.
    bootstrap::install_scripts(runtime)?;
    let mut command = if exact_command(args) {
        let mut session = Command::new(runtime.join("session.sh"));
        session.arg("--");
        session
    } else {
        Command::new(runtime.join("login.sh"))
    };
    command.args(args);
    if interactive {
        return crate::outer::supervise(&mut command);
    }
    let error = command.exec();
    Err(anyhow!(error).context("failed to start the guest login shell"))
}

/// Replace this process with the native TermuxPP shell, the fallback when
/// the guest cannot start. Returns only on failure.
pub fn native_shell() -> Result<()> {
    let executable = running_executable()?;
    let login = prefix(&executable)?.join("bin/login");
    let shell = if login.is_file() {
        login
    } else {
        PathBuf::from("/system/bin/sh")
    };
    let error = Command::new(&shell).exec();
    Err(anyhow!(error).context(format!("failed to start {}", shell.display())))
}

/// Start a native shell from the Android failsafe environment.
pub fn enter_native_shell(args: &[OsString]) -> Result<()> {
    let error = native_command(args)?.exec();
    Err(anyhow!(error).context("failed to start the native TermuxPP shell"))
}

pub(crate) fn native_command(args: &[OsString]) -> Result<Command> {
    ensure!(
        cfg!(target_os = "android"),
        "open a native TermuxPP failsafe session to run outer commands"
    );
    let data_dir = std::env::var_os("TERMUX_APP__DATA_DIR")
        .map(PathBuf::from)
        .context("native-shell requires the TermuxPP app environment")?;
    let package = data_dir
        .file_name()
        .context("invalid TermuxPP app data directory")?;
    let prefix = data_dir.join("files/usr");
    // The app's stable copy survives APK updates; see TermuxNix.REDIRECT_LIB_PATH.
    let stable = data_dir.join("files/lib/libtermux-pkg-redirect.so");
    let redirect = if stable.is_file() {
        stable
    } else {
        apk_redirect(package)?
    };
    ensure!(
        redirect.is_file(),
        "unable to locate the TermuxPP prefix redirect library"
    );

    let path = std::env::join_paths([prefix.join("bin"), PathBuf::from("/system/bin")])?;
    // Android's own shell: the native prefix carries no shell of its own.
    let mut command = Command::new("/system/bin/sh");
    command.env_remove("ENV");
    if !args.is_empty() {
        command.args(["-c", "exec \"$@\"", "nixpp"]).args(args);
    }
    command
        .env("PATH", path)
        .env("PREFIX", &prefix)
        .env("TMPDIR", prefix.join("tmp"))
        .env("LD_LIBRARY_PATH", prefix.join("lib"))
        .env("LD_PRELOAD", &redirect)
        .env("TERMUX_PKG_REDIRECT_SO", &redirect);
    Ok(command)
}

/// `nixpp __session-lease LEASE -- COMMAND...` (session.sh): open LEASE as
/// fd 8, take a shared lock on it, check that the generation it belongs to is
/// still there, and exec COMMAND with fd 8 open. gc keeps a generation while a
/// session holds its lease (gc.rs looks at fd 8). Android's shell closes such
/// descriptors on exec, so this cannot be done in session.sh itself. Returns
/// only on failure.
pub fn session_lease(lease: &Path, command: &[std::ffi::OsString]) -> anyhow::Error {
    use std::os::fd::AsRawFd;
    use std::os::unix::process::CommandExt;
    let held = (|| -> Result<()> {
        let file = std::fs::OpenOptions::new()
            .append(true)
            .create(true)
            .open(lease)
            .with_context(|| format!("cannot open {}", lease.display()))?;
        // SAFETY: plain descriptor calls on a descriptor we own; fd 8 is
        // replaced on purpose, and dup2 leaves the copy without FD_CLOEXEC.
        unsafe {
            if file.as_raw_fd() != 8 {
                ensure!(
                    libc::dup2(file.as_raw_fd(), 8) == 8,
                    "cannot dup the lease to fd 8"
                );
            }
            ensure!(
                libc::fcntl(8, libc::F_SETFD, 0) == 0,
                "cannot keep fd 8 open"
            );
            ensure!(
                libc::flock(8, libc::LOCK_SH | libc::LOCK_NB) == 0,
                "the generation is being removed"
            );
        }
        let generation = lease
            .parent()
            .context("invalid lease path")?
            .join("generation");
        ensure!(
            std::fs::File::open(&generation).is_ok(),
            "{} is missing",
            generation.display()
        );
        Ok(())
    })();
    if let Err(error) = held {
        return error;
    }
    let Some((program, arguments)) = command.split_first() else {
        return anyhow::anyhow!("no command");
    };
    Command::new(program).args(arguments).exec().into()
}

/// The APK's own redirect library, for an app that predates the stable copy.
fn apk_redirect(package: &std::ffi::OsStr) -> Result<PathBuf> {
    let apk = Command::new("/system/bin/pm")
        .args(["path"])
        .arg(package)
        .env("PATH", "/system/bin")
        .env_remove("LD_PRELOAD")
        .env_remove("LD_LIBRARY_PATH")
        .output()?;
    ensure!(apk.status.success(), "unable to locate the TermuxPP APK");
    let apk = std::str::from_utf8(&apk.stdout)?
        .lines()
        .find_map(|line| {
            line.strip_prefix("package:")
                .filter(|path| path.ends_with("/base.apk"))
        })
        .context("unable to locate the base TermuxPP APK")?;
    let redirect = Path::new(apk)
        .parent()
        .context("invalid TermuxPP APK path")?
        .join("lib/arm64/libtermux-pkg-redirect.so");
    Ok(redirect)
}

/// Execute a command or start a login shell in an already-running guest.
pub fn enter_current_guest(args: &[OsString]) -> Result<()> {
    ensure!(
        std::env::var_os("NIXPP_RUNTIME").is_some(),
        "enter requires the TermuxPP runtime"
    );
    let error = if exact_command(args) {
        Command::new(&args[0]).args(&args[1..]).exec()
    } else {
        let shell = std::env::var_os("SHELL").context("guest SHELL is not configured")?;
        let mut command = Command::new(shell);
        if args.is_empty() {
            command.arg("-l");
        }
        command.args(args).exec()
    };
    Err(anyhow!(error).context("failed to start the guest command"))
}

// Preserve the login interface's shell options, particularly `enter -c`.
fn exact_command(args: &[OsString]) -> bool {
    args.first()
        .is_some_and(|arg| !arg.as_encoded_bytes().starts_with(b"-"))
}

/// Termux's exec interception can start the program through Android's
/// linker, in which case /proc/self/exe describes the linker.
pub(crate) fn running_executable() -> Result<PathBuf> {
    let current = std::env::current_exe()?.canonicalize()?;
    if cfg!(target_os = "android")
        && matches!(
            current.file_name().and_then(|name| name.to_str()),
            Some("linker" | "linker64")
        )
    {
        return redirected_executable(std::env::args_os().next(), std::env::var_os("PREFIX"))
            .context("could not locate nixpp behind the Android linker");
    }
    Ok(current)
}

fn redirected_executable(arg0: Option<OsString>, prefix: Option<OsString>) -> Option<PathBuf> {
    [
        arg0.map(PathBuf::from),
        prefix.map(|prefix| PathBuf::from(prefix).join("bin/nixpp")),
    ]
    .into_iter()
    .flatten()
    .filter(|path| path.is_absolute() && path.file_name().is_some_and(|name| name == "nixpp"))
    .filter_map(|path| path.canonicalize().ok())
    .find(|path| path.is_file() && path.file_name().is_some_and(|name| name == "nixpp"))
}

fn prefix(executable: &Path) -> Result<&Path> {
    executable
        .parent()
        .and_then(Path::parent)
        .context("cannot determine the native prefix")
}

pub fn init(runtime: &Path, inputs: Inputs<'_>) -> Result<()> {
    bootstrap::check_platform()?;
    ensure!(
        !runtime.join("root").exists(),
        "runtime already exists; use nixpp init --resume for an interrupted package import"
    );
    let executable = running_executable()?;
    let prefix = prefix(&executable)?;
    let seed = inputs
        .bootstrap_dir
        .map(Path::to_path_buf)
        .unwrap_or_else(|| prefix.join("share/nixpp"));
    let manifest = inputs
        .manifest
        .map(Path::to_path_buf)
        .unwrap_or_else(|| seed.join("manifest.json"));
    let certificate = inputs
        .certificate
        .map(Path::to_path_buf)
        .unwrap_or_else(|| prefix.join("etc/tls/cert.pem"));
    ensure!(
        manifest.is_file(),
        "pinned manifest is missing: {}; supply --manifest or install a provisioned bootstrap",
        manifest.display()
    );
    ensure!(
        certificate.is_file(),
        "native CA bundle is missing: {}",
        certificate.display()
    );
    DirBuilder::new()
        .recursive(true)
        .mode(0o700)
        .create(runtime)?;
    stage_launcher(runtime, &seed.join("launcher"))?;
    // The seed ships in the same signed bundle as this executable, and its
    // hash is compiled in; nothing is downloaded.
    let seed_zip = inputs
        .seed
        .map(Path::to_path_buf)
        .unwrap_or_else(|| seed.join(bootstrap::BOOTSTRAP_NAME));
    ensure!(
        seed_zip.is_file(),
        "bootstrap seed is missing: {}; supply --bootstrap or install a provisioned bootstrap",
        seed_zip.display()
    );
    bootstrap::init(runtime, &seed_zip, &manifest, &certificate, inputs.user)
}

fn stage_launcher(runtime: &Path, source: &Path) -> Result<()> {
    let target = runtime.join("launcher");
    if fs::symlink_metadata(&target).is_ok() {
        ensure!(
            fs::symlink_metadata(&target)?.file_type().is_file(),
            "runtime launcher must be a regular file"
        );
        if source.is_file() {
            ensure!(
                digest(&target)? == digest(source)?,
                "runtime launcher differs from the bundled launcher; refusing to replace it"
            );
        }
        return Ok(());
    }
    ensure!(
        source.is_file(),
        "bundled launcher is missing: {}; stage a trusted launcher or supply --bootstrap-dir",
        source.display()
    );
    let mut input = File::open(source)?;
    let mut output = OpenOptions::new()
        .write(true)
        .create_new(true)
        .mode(0o700)
        .open(&target)?;
    let copied = std::io::copy(&mut input, &mut output);
    if let Err(error) = copied.and_then(|_| output.sync_all()) {
        drop(output);
        let _ = fs::remove_file(&target);
        return Err(error.into());
    }
    Ok(())
}

fn digest(path: &Path) -> Result<String> {
    let mut file = File::open(path)?;
    let mut hash = Sha256::new();
    let mut buffer = [0; 65536];
    loop {
        let count = file.read(&mut buffer)?;
        if count == 0 {
            break;
        }
        hash.update(&buffer[..count]);
    }
    Ok(format!("{:x}", hash.finalize()))
}

#[cfg(test)]
mod tests {
    use super::*;
    use tempfile::tempdir;

    #[test]
    fn finds_executable_when_android_directly_runs_the_linker() {
        let fixture = tempdir().unwrap();
        let bin = fixture.path().join("bin");
        fs::create_dir(&bin).unwrap();
        let executable = bin.join("nixpp");
        fs::write(&executable, "").unwrap();
        let expected = Some(executable.canonicalize().unwrap());
        assert_eq!(
            redirected_executable(Some(executable.into_os_string()), None),
            expected
        );
        assert_eq!(
            redirected_executable(Some("linker64".into()), Some(fixture.path().into())),
            expected
        );
        assert!(redirected_executable(Some("nixpp".into()), None).is_none());
    }

    #[test]
    fn runtime_is_separate_from_native_prefix() {
        assert_eq!(
            default_runtime(Path::new("/native/home")).unwrap(),
            Path::new("/native/home/.local/share/termuxpp-nix")
        );
        assert!(default_runtime(Path::new("relative")).is_err());
    }

    #[test]
    fn login_setup_state_follows_the_runtime_files() {
        let dir = tempdir().unwrap();
        assert_eq!(setup_state(dir.path()), Setup::Init);
        fs::write(dir.path().join("session.env"), b"").unwrap();
        assert_eq!(setup_state(dir.path()), Setup::Init);
        fs::write(dir.path().join("packages.txt"), b"").unwrap();
        assert_eq!(setup_state(dir.path()), Setup::Resume);
        fs::write(dir.path().join("ready"), b"ready\n").unwrap();
        assert_eq!(setup_state(dir.path()), Setup::Ready);
    }

    #[test]
    fn launcher_is_staged_without_overwriting_existing_files() {
        let dir = tempdir().unwrap();
        let runtime = dir.path().join("runtime");
        fs::create_dir(&runtime).unwrap();
        let source = dir.path().join("launcher");
        fs::write(&source, b"trusted launcher").unwrap();
        stage_launcher(&runtime, &source).unwrap();
        stage_launcher(&runtime, &source).unwrap();
        fs::write(&source, b"different launcher").unwrap();
        assert!(stage_launcher(&runtime, &source).is_err());
        assert_eq!(
            fs::read(runtime.join("launcher")).unwrap(),
            b"trusted launcher"
        );
    }

    #[test]
    fn existing_legacy_launcher_does_not_require_bundled_assets() {
        let dir = tempdir().unwrap();
        fs::write(dir.path().join("launcher"), b"legacy").unwrap();
        stage_launcher(dir.path(), &dir.path().join("missing")).unwrap();
    }

    #[test]
    fn symlink_launcher_is_rejected() {
        let dir = tempdir().unwrap();
        let source = dir.path().join("source");
        fs::write(&source, b"launcher").unwrap();
        std::os::unix::fs::symlink(&source, dir.path().join("launcher")).unwrap();
        assert!(stage_launcher(dir.path(), &source).is_err());
    }
}
