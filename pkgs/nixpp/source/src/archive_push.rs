//! `nixpp archive push`: put an archive on a phone over adb for its first start.
//!
//! TermuxPP installs from an archive in its package folder on shared storage
//! (`/sdcard/Android/data/<package>/HOST.nixpp`) when it starts for the
//! first time. Only adb, root and the app itself can write there on Android
//! 11 and newer, and Android hands that folder to the app even when adb
//! creates it. A folder adb creates below it (`files` included) belongs to
//! the shell user and stays unreadable for the app, so the archive goes into
//! the package folder itself.
//!
//! The app writes `.bootstrapped` into that folder once its prefix is
//! installed; clearing its data deletes it. Older apps (version code below
//! [`MIN_VERSION_CODE`]) do not look for archives at all.

use std::io::{self, BufRead, IsTerminal, Write};
use std::path::{Path, PathBuf};
use std::process::{Command, Output, Stdio};

use anyhow::{Context, Result, bail};

const PACKAGE: &str = "dev.pschmitt.termux";
const ACTIVITY: &str = "dev.pschmitt.termux/com.termux.app.TermuxActivity";
/// The first app version that installs a dropped archive.
pub const MIN_VERSION_CODE: u64 = 1001;
/// Android 11: the first release that keeps other apps out of `Android/data`.
const MIN_SDK: u64 = 30;
const MARKER: &str = ".bootstrapped";
const SHELL_UID: u32 = 2000;

/// Put an archive on a phone over adb, for TermuxPP's first start.
#[derive(Debug, clap::Args)]
pub struct PushArgs {
    /// The archive (`HOST.nixpp`, from `nixpp archive export`)
    #[arg(value_name = "ARCHIVE")]
    pub archive: PathBuf,
    /// ADB serial of the phone (default: the only connected device)
    #[arg(short, long, env = "ANDROID_SERIAL", value_name = "SERIAL")]
    pub serial: Option<String>,
    /// Push this passphrase file too, so the phone does not ask for it.
    /// The app deletes it with the archive
    #[arg(long, value_name = "FILE")]
    pub passphrase_file: Option<PathBuf>,
    /// Install this TermuxPP APK first when the app is missing or too old
    #[arg(long, value_name = "APK")]
    pub apk: Option<PathBuf>,
    /// Clear TermuxPP's data without asking when it is already set up. This
    /// deletes its native prefix and the whole Nix guest
    #[arg(long)]
    pub clear: bool,
    /// Open TermuxPP afterwards, which starts the install
    #[arg(long)]
    pub start: bool,
}

struct Adb {
    program: String,
    serial: Option<String>,
}

impl Adb {
    fn command(&self) -> Command {
        let mut command = Command::new(&self.program);
        if let Some(serial) = &self.serial {
            command.arg("-s").arg(serial);
        }
        command.stdin(Stdio::null());
        command
    }

    fn output(&self, args: &[&str]) -> Result<Output> {
        self.command()
            .args(args)
            .output()
            .with_context(|| format!("cannot run {}", self.program))
    }

    /// Run a command and return its stdout; fail with its stderr.
    fn run(&self, args: &[&str]) -> Result<String> {
        let output = self.output(args)?;
        if !output.status.success() {
            bail!(
                "adb {} failed: {}",
                args.first().copied().unwrap_or_default(),
                String::from_utf8_lossy(&output.stderr).trim()
            );
        }
        Ok(String::from_utf8_lossy(&output.stdout).into_owned())
    }

    fn shell(&self, command: &str) -> Result<String> {
        self.run(&["shell", command])
    }

    /// Whether a shell command succeeds (adb passes its exit status on).
    fn test(&self, command: &str) -> Result<bool> {
        Ok(self.output(&["shell", command])?.status.success())
    }

    fn push(&self, local: &Path, remote: &str) -> Result<()> {
        let local = local.to_str().context("the local path is not UTF-8")?;
        self.run(&["push", local, remote]).map(drop)
    }
}

#[derive(Debug, PartialEq, Eq)]
struct Package {
    version_code: u64,
    version_name: String,
    uid: Option<u32>,
}

/// The installed package from `dumpsys package PACKAGE`, if any.
fn parse_package(dumpsys: &str) -> Option<Package> {
    // The first "Packages:" entry; "Hidden system packages" may follow.
    let section = dumpsys.split("Package [").nth(1)?;
    let value = |key: &str| {
        section.split_whitespace().find_map(|word| {
            word.strip_prefix(key)
                .map(|value| value.trim_end_matches(',').to_owned())
        })
    };
    Some(Package {
        version_code: value("versionCode=")?.parse().ok()?,
        version_name: value("versionName=").unwrap_or_default(),
        uid: value("userId=").and_then(|uid| uid.parse().ok()),
    })
}

/// A file name adb's shell takes without quoting.
fn plain_name(path: &Path) -> Result<String> {
    let name = path
        .file_name()
        .and_then(|name| name.to_str())
        .with_context(|| format!("{} has no file name", path.display()))?;
    if !name.ends_with(&format!(".{}", crate::archive::EXTENSION)) {
        bail!("{name}: the archive's name must end in .nixpp (like HOST.nixpp)");
    }
    if !name
        .chars()
        .all(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '-' | '_'))
    {
        bail!("{name}: use only letters, digits, '.', '-' and '_' in the archive's name");
    }
    Ok(name.to_owned())
}

fn confirm(question: &str) -> Result<bool> {
    if !io::stdin().is_terminal() {
        return Ok(false);
    }
    eprint!("{question} [y/N] ");
    io::stderr().flush()?;
    let mut answer = String::new();
    io::stdin().lock().read_line(&mut answer)?;
    Ok(matches!(answer.trim(), "y" | "Y" | "yes"))
}

pub fn push(args: &PushArgs) -> Result<()> {
    let name = plain_name(&args.archive)?;
    if !args.archive.is_file() {
        bail!("{} is not a file", args.archive.display());
    }
    if let Some(file) = &args.passphrase_file
        && !file.is_file()
    {
        bail!("{} is not a file", file.display());
    }
    let adb = Adb {
        program: std::env::var("NIXPP_ADB").unwrap_or_else(|_| "adb".to_owned()),
        serial: args.serial.clone(),
    };
    let state = adb.run(&["get-state"])?;
    if state.trim() != "device" {
        bail!("the phone is not ready for adb ({})", state.trim());
    }
    let model = adb.shell("getprop ro.product.model")?;
    let sdk: u64 = adb
        .shell("getprop ro.build.version.sdk")?
        .trim()
        .parse()
        .context("cannot read the phone's Android version")?;
    if sdk < MIN_SDK {
        bail!(
            "{} runs Android API {sdk}; first-start archives need Android 11 (API {MIN_SDK}) \
             or newer. Copy the archive to the phone and run `nixpp setup --archive FILE` instead",
            model.trim()
        );
    }
    eprintln!("Phone: {} (Android API {sdk})", model.trim());

    let (package, upgraded) = ensure_app(&adb, args.apk.as_deref())?;
    let files = format!("/sdcard/Android/data/{PACKAGE}");
    // An app from before the marker may be set up without one.
    let set_up = if upgraded {
        eprintln!(
            "The replaced TermuxPP could have been set up without telling: treating it as set up."
        );
        true
    } else {
        adb.test(&format!("test -e {files}/{MARKER}"))?
    };
    if set_up {
        eprintln!(
            "TermuxPP {} is already set up on this phone. It installs a dropped archive only on its first start.",
            package.version_name
        );
        if !(args.clear
            || confirm(
                "Clear TermuxPP's data? This deletes its native prefix and the whole Nix guest.",
            )?)
        {
            bail!(
                "nothing was pushed. Clear its data first (--clear), or copy the archive to the \
                 phone and run `nixpp setup --archive FILE` there"
            );
        }
        let cleared = adb.shell(&format!("pm clear {PACKAGE}"))?;
        if !cleared.contains("Success") {
            bail!("cannot clear TermuxPP's data: {}", cleared.trim());
        }
        adb.shell(&format!("rm -f {files}/{MARKER}"))?;
        eprintln!("Cleared TermuxPP's data.");
    }

    adb.shell(&format!("mkdir -p {files}"))?;
    // An empty `files` that adb created (an older push) would be unusable
    // for the app; it creates its own.
    if adb.test(&format!(
        "[ \"$(stat -c %u {files}/files 2>/dev/null)\" = {SHELL_UID} ]"
    ))? {
        adb.shell(&format!("rmdir {files}/files"))?;
    }
    // The app can read only a folder it owns. Android hands this one to the
    // app when adb creates it; check instead of trusting that.
    let owner: u32 = adb
        .shell(&format!("stat -c %u {files}"))?
        .trim()
        .parse()
        .context("cannot read the owner of the app's folder")?;
    if owner == SHELL_UID || package.uid.is_some_and(|uid| uid != owner) {
        bail!(
            "{files} does not belong to TermuxPP (owner {owner}), so the app cannot read an \
             archive there"
        );
    }
    // Leftovers of an earlier push: the app refuses a folder with several archives.
    adb.shell(&format!(
        "rm -f {files}/*.{ext} {files}/*.{ext}.passphrase {files}/*.{ext}.partial",
        ext = crate::archive::EXTENSION
    ))?;

    let size = std::fs::metadata(&args.archive)?.len();
    eprintln!(
        "Pushing {name} ({:.1} GiB) to {files}…",
        size as f64 / f64::from(1u32 << 30)
    );
    if let Some(file) = &args.passphrase_file {
        adb.push(file, &format!("{files}/{name}.passphrase"))?;
    }
    // Under another name until it is complete: the app must not open half an archive.
    adb.push(&args.archive, &format!("{files}/{name}.partial"))?;
    adb.shell(&format!("mv {files}/{name}.partial {files}/{name}"))?;
    let asks = if args.passphrase_file.is_some() {
        ""
    } else {
        " It asks for the archive's passphrase."
    };
    if args.start {
        adb.shell(&format!("am start -n {ACTIVITY}"))?;
        eprintln!("Started TermuxPP: it installs from {name}.{asks}");
    } else {
        eprintln!(
            "Done. Open TermuxPP on the phone: it installs from {name} on its first start.{asks}"
        );
    }
    Ok(())
}

/// The installed app, installing `apk` when it is missing or too old; and
/// whether it replaced an older app (whose state the marker does not show).
fn ensure_app(adb: &Adb, apk: Option<&Path>) -> Result<(Package, bool)> {
    let installed = parse_package(&adb.shell(&format!("dumpsys package {PACKAGE}"))?);
    let upgrading = installed.is_some();
    let problem = match installed {
        Some(package) if package.version_code >= MIN_VERSION_CODE => return Ok((package, false)),
        Some(package) => format!(
            "TermuxPP {} (version code {}) is too old: first-start archives need version code {MIN_VERSION_CODE} or newer",
            package.version_name, package.version_code
        ),
        None => "TermuxPP is not installed".to_owned(),
    };
    let Some(apk) = apk else {
        bail!("{problem}. Install a current TermuxPP without opening it, or pass --apk APK");
    };
    eprintln!("{problem}; installing {}…", apk.display());
    let remote = "/data/local/tmp/nixpp-archive-push.apk";
    adb.push(apk, remote)?;
    let result = adb.shell(&format!("pm install -r {remote}"));
    adb.shell(&format!("rm -f {remote}"))?;
    let result = result?;
    if !result.contains("Success") {
        bail!("cannot install {}: {}", apk.display(), result.trim());
    }
    match parse_package(&adb.shell(&format!("dumpsys package {PACKAGE}"))?) {
        Some(package) if package.version_code >= MIN_VERSION_CODE => Ok((package, upgrading)),
        Some(package) => bail!(
            "{} is TermuxPP {} (version code {}); it is too old as well",
            apk.display(),
            package.version_name,
            package.version_code
        ),
        None => bail!(
            "TermuxPP is still not installed after installing {}",
            apk.display()
        ),
    }
}

/// Export an archive for a host, push it to a phone over adb and start TermuxPP.
#[derive(Debug, Clone, clap::Args)]
pub struct InstallArgs {
    #[command(flatten)]
    pub export: crate::archive::ExportArgs,
    /// ADB serial of the phone (default: the only connected device)
    #[arg(short, long, env = "ANDROID_SERIAL", value_name = "SERIAL")]
    pub serial: Option<String>,
    /// Install this TermuxPP APK first when the app is missing or too old
    #[arg(long, value_name = "APK")]
    pub apk: Option<PathBuf>,
    /// Clear TermuxPP's data without asking when it is already set up. This
    /// deletes its native prefix and the whole Nix guest
    #[arg(long)]
    pub clear: bool,
    /// Leave the passphrase on this machine: the phone asks for it
    #[arg(long)]
    pub ask_passphrase: bool,
    /// Do not open TermuxPP afterwards
    #[arg(long)]
    pub no_start: bool,
    /// Keep the exported archive (and its passphrase file) after the push
    #[arg(long)]
    pub keep: bool,
}

/// `nixpp archive install`: export, push and start in one go.
pub fn install(args: &mut InstallArgs) -> Result<()> {
    if args.export.plaintext {
        bail!("install pushes encrypted archives only; use export and push for a plaintext one");
    }
    let default_output = args.export.output.is_none();
    let output = match &args.export.output {
        Some(output) => output.clone(),
        None => {
            let cache = std::env::var_os("XDG_CACHE_HOME")
                .map(PathBuf::from)
                .or_else(|| std::env::var_os("HOME").map(|home| PathBuf::from(home).join(".cache")))
                .context("neither XDG_CACHE_HOME nor HOME is set; pass --output")?
                .join("nixpp");
            std::fs::create_dir_all(&cache)
                .with_context(|| format!("cannot create {}", cache.display()))?;
            cache.join(format!(
                "{}.{}",
                args.export.host,
                crate::archive::EXTENSION
            ))
        }
    };
    plain_name(&output)?;
    args.export.output = Some(output.clone());
    crate::archive::export(&args.export)?;
    // export writes a generated passphrase next to the archive.
    let generated = PathBuf::from(format!("{}.passphrase", output.display()));
    let passphrase = match &args.export.passphrase_file {
        Some(file) => file.clone(),
        None => generated.clone(),
    };
    let result = push(&PushArgs {
        archive: output.clone(),
        serial: args.serial.clone(),
        passphrase_file: (!args.ask_passphrase).then(|| passphrase.clone()),
        apk: args.apk.clone(),
        clear: args.clear,
        start: !args.no_start,
    });
    if result.is_ok() && !args.keep {
        std::fs::remove_file(&output)?;
        if args.export.passphrase_file.is_none() {
            if args.ask_passphrase {
                eprintln!(
                    "Kept the passphrase in {} for the phone's prompt; delete it afterwards",
                    generated.display()
                );
            } else {
                std::fs::remove_file(&generated)?;
            }
        }
    } else if result.is_err() && default_output {
        eprintln!("Kept {} for another push", output.display());
    }
    result
}

const ZSH_SERIALS: &str = r#"
_nixpp_adb_serials() {
    local -a devices
    local line serial model
    for line in ${(f)"$(adb devices -l 2>/dev/null)"}; do
        [[ $line == *[[:space:]]device[[:space:]]* || $line == *[[:space:]]device ]] || continue
        serial=${line%%[[:space:]]*}
        model=${${line##*model:}%%[[:space:]]*}
        [[ $line == *model:* ]] || model=""
        devices+=("${serial//:/\:}:${model//_/ }")
    done
    _describe -t adb-devices 'adb device' devices
}
"#;

const BASH_SERIALS: &str = r#"COMPREPLY=($(compgen -W "$(adb devices 2>/dev/null | awk 'NR > 1 && $2 == "device" { print $1 }')" -- "${cur}"))"#;

const FISH_SERIALS: &str = r#"
function __nixpp_adb_serials
    adb devices -l 2>/dev/null | string match -rv '^List' | string match -r '^\S+\s+device\b.*' | while read -l serial state rest
        set -l model (string match -r 'model:(\S+)' -- $rest)[2]
        printf '%s\t%s\n' $serial (string replace -a _ ' ' -- $model)
    end
end
complete -c nixpp -n "__fish_seen_subcommand_from push install" -s s -l serial -x -a '(__nixpp_adb_serials)'
"#;

/// The generated completion script, with the connected adb devices as the
/// values of `--serial` (clap's scripts complete only fixed values).
pub fn complete_serials(shell: clap_complete::Shell, script: &str) -> String {
    use clap_complete::Shell;
    match shell {
        Shell::Zsh => {
            let script = script.replace(":SERIAL:_default'", ":SERIAL:_nixpp_adb_serials'");
            match script.split_once('\n') {
                Some((first, rest)) => format!("{first}\n{ZSH_SERIALS}{rest}"),
                None => script,
            }
        }
        Shell::Bash => {
            let mut out = String::with_capacity(script.len());
            let mut serial = false;
            for line in script.lines() {
                let trimmed = line.trim_start();
                if serial && trimmed.starts_with("COMPREPLY=(") {
                    let indent = &line[..line.len() - trimmed.len()];
                    out.push_str(indent);
                    out.push_str(BASH_SERIALS);
                } else {
                    out.push_str(line);
                }
                out.push('\n');
                if trimmed.ends_with(')') && !trimmed.starts_with("COMPREPLY") {
                    serial = matches!(trimmed, "--serial)" | "-s)");
                } else if trimmed == ";;" {
                    serial = false;
                }
            }
            out
        }
        Shell::Fish => format!("{script}{FISH_SERIALS}"),
        _ => script.to_owned(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const DUMPSYS: &str = "\
Packages:
  Package [dev.pschmitt.termux] (8a2c1f0):
    userId=10307
    pkg=Package{5e1b dev.pschmitt.termux}
    versionCode=1001 minSdk=24 targetSdk=28
    versionName=1.0.0+c934d42
    pkgFlags=[ HAS_CODE ALLOW_CLEAR_USER_DATA ]
";

    #[test]
    fn package_from_dumpsys() {
        assert_eq!(
            parse_package(DUMPSYS),
            Some(Package {
                version_code: 1001,
                version_name: "1.0.0+c934d42".to_owned(),
                uid: Some(10307),
            })
        );
        assert_eq!(
            parse_package("Unable to find package: dev.pschmitt.termux\n"),
            None
        );
        assert_eq!(parse_package(""), None);
    }

    fn script(shell: clap_complete::Shell) -> String {
        use clap::CommandFactory;
        let mut script = Vec::new();
        clap_complete::generate(shell, &mut crate::cli::Cli::command(), "nixpp", &mut script);
        complete_serials(shell, &String::from_utf8(script).unwrap())
    }

    #[test]
    fn serial_completes_adb_devices() {
        let zsh = script(clap_complete::Shell::Zsh);
        assert!(zsh.starts_with("#compdef nixpp\n\n_nixpp_adb_serials()"));
        assert!(zsh.contains(":SERIAL:_nixpp_adb_serials'"));
        assert!(!zsh.contains(":SERIAL:_default'"));
        let bash = script(clap_complete::Shell::Bash);
        assert_eq!(
            bash.matches("adb devices").count(),
            4,
            "-s and --serial of push and install"
        );
        assert!(script(clap_complete::Shell::Fish).contains("(__nixpp_adb_serials)"));
    }

    #[test]
    fn archive_names() {
        assert_eq!(plain_name(Path::new("/x/px5.nixpp")).unwrap(), "px5.nixpp");
        assert!(plain_name(Path::new("/x/px5.tar")).is_err());
        assert!(plain_name(Path::new("/x/p x.nixpp")).is_err());
        assert!(plain_name(Path::new("/x/$(id).nixpp")).is_err());
    }
}
