//! Offline system archives: everything `nixpp setup` and `nixpp upgrade`
//! would otherwise download, in one file.
//!
//! ```text
//! nixpp-archive.json   the manifest (format, host, user, system, signed)
//! cache/               a file:// Nix binary cache: the system's closure and
//!                      the bootstrap packages, with their signatures
//! secrets/             id_ed25519, id_ed25519.pub, age_key, deploy_key
//! dotfiles.bundle      a git bundle of the dotfiles repository
//! setup.conf           the phone's setup config (cache, keys, user, ...)
//! ```
//!
//! The file is a tar stream, encrypted with an age passphrase (scrypt) unless
//! it was exported with `--plaintext`. Encryption authenticates the contents
//! as well:
//!
//! * a system taken from the signed binary cache is verified against the
//!   cache's keys, as `nixpp upgrade` does, in any archive;
//! * a system built from a flake carries no cache signature, so it is only
//!   accepted from an encrypted archive, whose passphrase vouches for it;
//! * secrets and dotfiles only travel in plaintext with `--insecure-plaintext`,
//!   and only such an archive's secrets are used from a plaintext file.
//!
//! The trusted cache keys are the phone's own (`/etc/nixpp/upgrade.json`, the
//! setup config). Only a phone without a setup config (a stock APK) takes the
//! archive's `setup.conf`, and only from an encrypted archive.
//!
//! An archive dropped into the app's folder on shared storage is installed on
//! the first start ([`take_dropped`]): `nixpp init` unpacks it next to the
//! runtime and imports the bootstrap packages from it, and the first session
//! runs `nixpp setup` with the unpacked directory.

use crate::guest::{self, Builder};
use crate::lease::Scratch;
use crate::setup::{self, Vault};
use crate::{fsutil, store};
use age::secrecy::SecretString;
use anyhow::{Context, Result, anyhow, bail, ensure};
use serde::{Deserialize, Serialize};
use std::fs::{self, DirBuilder, File, OpenOptions};
use std::io::{self, BufRead, BufReader, BufWriter, Read, Write};
use std::os::unix::fs::{DirBuilderExt, OpenOptionsExt};
use std::path::{Component, Path, PathBuf};
use std::process::{Command, Stdio};

/// The manifest's name in the archive.
pub const MANIFEST: &str = "nixpp-archive.json";
const CACHE: &str = "cache";
const SECRETS: &str = "secrets";
const DOTFILES: &str = "dotfiles.bundle";
const SETUP_CONFIG: &str = "setup.conf";
/// Written into an unpacked directory (never an archive entry): the archive
/// it came from was encrypted.
const ENCRYPTED_MARKER: &str = ".encrypted";
/// File name extension of archives in the drop folder.
pub const EXTENSION: &str = "nixpp";
/// The files `secrets/` may hold.
const SECRET_FILES: [&str; 4] = ["id_ed25519", "id_ed25519.pub", "age_key", "deploy_key"];
const FORMAT: u32 = 1;
/// The start of every binary age file.
const AGE_MAGIC: &[u8] = b"age-encryption.org/v1\n";
/// scrypt work factor of exported archives: 2^18 (256 MiB, about a second on
/// a workstation, a few on a phone).
const WORK_FACTOR: u8 = 18;
/// The largest work factor a phone accepts, so a hostile file cannot make it
/// compute for hours.
const MAX_WORK_FACTOR: u8 = 20;
/// Pseudo pin reader: [`PinnedBuilder`] answers it with the archive's system.
const PIN_READER: &str = "/nixpp-archive-pin";

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(deny_unknown_fields)]
pub struct Manifest {
    pub format: u32,
    pub host: String,
    pub user: String,
    /// The system's store path, `…-termuxpp-system-<host>`.
    pub system: String,
    /// Taken from the signed binary cache; false for a flake build.
    pub signed: bool,
    /// Where the dotfiles bundle was cloned from (its `origin`).
    #[serde(default)]
    pub dotfiles_repo: Option<String>,
}

impl Manifest {
    fn check(&self) -> Result<()> {
        ensure!(
            self.format == FORMAT,
            "unsupported archive format {} (this nixpp reads {FORMAT})",
            self.format
        );
        ensure!(
            store::is_host_name(&self.host),
            "invalid host in the archive"
        );
        ensure!(
            store::is_user_name(&self.user),
            "invalid user in the archive"
        );
        ensure!(
            is_system_of(&self.system, &self.host),
            "the archive's system is not a system of {}",
            self.host
        );
        ensure!(
            self.dotfiles_repo
                .as_deref()
                .is_none_or(setup::valid_dotfiles_repo),
            "invalid dotfiles repository in the archive"
        );
        Ok(())
    }
}

fn is_system_of(path: &str, host: &str) -> bool {
    store::is_store_root(path) && path.ends_with(&format!("-termuxpp-system-{host}"))
}

/// An unpacked archive. A scratch directory is removed when this is dropped;
/// a kept one ([`unpack_to`]) stays.
pub struct Unpacked {
    directory: PathBuf,
    _scratch: Option<Scratch>,
    pub manifest: Manifest,
    pub encrypted: bool,
}

impl Unpacked {
    pub fn directory(&self) -> &Path {
        &self.directory
    }

    /// An archive unpacked earlier by [`unpack_to`].
    pub fn open(directory: &Path) -> Result<Self> {
        let directory = directory.to_path_buf();
        let (manifest, encrypted) = check_unpacked(&directory, None)?;
        Ok(Self {
            directory,
            _scratch: None,
            manifest,
            encrypted,
        })
    }

    /// The archive's setup config, when it has one.
    pub fn setup_config(&self) -> Result<Option<std::collections::HashMap<String, String>>> {
        let path = self.directory().join(SETUP_CONFIG);
        if !path.is_file() {
            return Ok(None);
        }
        let data = fsutil::read_bounded(&path, 64 * 1024)?;
        let text = std::str::from_utf8(&data).context("the archive's setup.conf must be UTF-8")?;
        Ok(Some(setup::parse_config(text)))
    }

    /// The raw setup config file, when the archive has one.
    pub fn setup_config_file(&self) -> Option<PathBuf> {
        let path = self.directory().join(SETUP_CONFIG);
        path.is_file().then_some(path)
    }

    /// The `file://` binary cache directory.
    pub fn cache(&self) -> PathBuf {
        self.directory().join(CACHE)
    }

    /// A file of `secrets/`, when the archive has it.
    pub fn secret(&self, name: &str) -> Option<PathBuf> {
        let path = self.directory().join(SECRETS).join(name);
        path.is_file().then_some(path)
    }

    pub fn has_secrets(&self) -> bool {
        self.secret("id_ed25519").is_some()
    }

    pub fn dotfiles(&self) -> Option<PathBuf> {
        let path = self.directory().join(DOTFILES);
        path.is_file().then_some(path)
    }

    /// Refuse to use what a plaintext archive should not carry.
    pub fn check_private(&self, insecure_plaintext: bool) -> Result<()> {
        ensure!(
            self.encrypted
                || insecure_plaintext
                || (!self.directory().join(SECRETS).exists()
                    && self.dotfiles().is_none()
                    && self.setup_config_file().is_none()),
            "this archive is not encrypted but holds secrets or dotfiles; \
             pass --insecure-plaintext to use them anyway"
        );
        Ok(())
    }

    /// What [`install_system`] needs, with the cache at `store_directory`
    /// (the path the installing Nix sees).
    pub fn install<'a>(&'a self, store_directory: &Path, public_keys: &'a [String]) -> Install<'a> {
        Install {
            host: &self.manifest.host,
            system: &self.manifest.system,
            store: format!("file://{}", store_directory.display()),
            signed: self.manifest.signed,
            encrypted: self.encrypted,
            public_keys,
        }
    }
}

/// The passphrase did not open the archive.
#[derive(Debug)]
pub struct WrongPassphrase;

impl std::fmt::Display for WrongPassphrase {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        formatter.write_str("the passphrase does not open the archive")
    }
}

impl std::error::Error for WrongPassphrase {}

/// Unpack `archive` into a new private scratch directory (below `TMPDIR`).
/// `passphrase` is asked only for an encrypted archive.
pub fn unpack(
    archive: &Path,
    passphrase: &mut dyn FnMut() -> Result<SecretString>,
) -> Result<Unpacked> {
    let scratch = Scratch::new("nixpp-archive")?;
    let directory = scratch.path().join("archive");
    let (manifest, encrypted) = unpack_into(archive, passphrase, &directory)?;
    Ok(Unpacked {
        directory,
        _scratch: Some(scratch),
        manifest,
        encrypted,
    })
}

/// Unpack `archive` into `target`, which is kept (see [`Unpacked::open`]).
/// It appears complete or not at all.
pub fn unpack_to(
    archive: &Path,
    passphrase: &mut dyn FnMut() -> Result<SecretString>,
    target: &Path,
) -> Result<Unpacked> {
    ensure!(!target.try_exists()?, "{} exists already", target.display());
    let partial = target.with_extension("partial");
    if partial.try_exists()? {
        fs::remove_dir_all(&partial)
            .with_context(|| format!("cannot remove {}", partial.display()))?;
    }
    let result = unpack_into(archive, passphrase, &partial);
    let (manifest, encrypted) = match result {
        Ok(value) => value,
        Err(error) => {
            let _ = fs::remove_dir_all(&partial);
            return Err(error);
        }
    };
    fs::rename(&partial, target)
        .with_context(|| format!("cannot move the archive to {}", target.display()))?;
    Ok(Unpacked {
        directory: target.to_path_buf(),
        _scratch: None,
        manifest,
        encrypted,
    })
}

/// Unpack into the new directory `into` (its parent must exist).
fn unpack_into(
    archive: &Path,
    passphrase: &mut dyn FnMut() -> Result<SecretString>,
    into: &Path,
) -> Result<(Manifest, bool)> {
    let file = File::open(archive)
        .with_context(|| format!("cannot open the archive {}", archive.display()))?;
    let mut reader = BufReader::with_capacity(1 << 16, file);
    let encrypted = reader.fill_buf()?.starts_with(AGE_MAGIC);
    DirBuilder::new().mode(0o700).create(into)?;
    if encrypted {
        let decryptor = age::Decryptor::new_buffered(reader)
            .map_err(|error| anyhow!("the archive is not a valid age file: {error}"))?;
        ensure!(
            decryptor.is_scrypt(),
            "the archive is encrypted to a key, not to a passphrase"
        );
        let mut identity = age::scrypt::Identity::new(passphrase()?);
        identity.set_max_work_factor(MAX_WORK_FACTOR);
        eprintln!("Decrypting the archive…");
        crate::progress::archive();
        let stream = decryptor
            .decrypt(std::iter::once(&identity as &dyn age::Identity))
            .map_err(|error| match error {
                age::DecryptError::NoMatchingKeys | age::DecryptError::DecryptionFailed => {
                    anyhow::Error::new(WrongPassphrase)
                }
                other => anyhow!("cannot decrypt the archive: {other}"),
            })?;
        extract(stream, into)?;
        File::create(into.join(ENCRYPTED_MARKER))?;
    } else {
        extract(reader, into)?;
    }
    check_unpacked(into, Some(encrypted))
}

/// Read and check the manifest of an unpacked archive. `encrypted` is known
/// while unpacking; afterwards the marker file says it.
fn check_unpacked(directory: &Path, encrypted: Option<bool>) -> Result<(Manifest, bool)> {
    let encrypted = match encrypted {
        Some(value) => value,
        None => directory.join(ENCRYPTED_MARKER).is_file(),
    };
    let data = fsutil::read_bounded(&directory.join(MANIFEST), 64 * 1024)
        .context("the archive has no manifest")?;
    let manifest: Manifest =
        serde_json::from_slice(&data).context("the archive's manifest is invalid")?;
    manifest.check()?;
    ensure!(
        directory.join(CACHE).is_dir(),
        "the archive has no binary cache"
    );
    ensure!(
        manifest.signed || encrypted,
        "the archive's system is not signed by the binary cache, and only an \
         encrypted archive may carry an unsigned system"
    );
    Ok((manifest, encrypted))
}

/// The `*.nixpp` file in the drop folder `directory`, when there is exactly
/// one (several: an error, none or no folder: `None`).
pub fn dropped(directory: &Path) -> Result<Option<PathBuf>> {
    let entries = match fs::read_dir(directory) {
        Ok(entries) => entries,
        Err(error) if error.kind() == io::ErrorKind::NotFound => return Ok(None),
        Err(error) => {
            return Err(error).with_context(|| format!("cannot list {}", directory.display()));
        }
    };
    let mut found = Vec::new();
    for entry in entries {
        let path = entry?.path();
        if path
            .extension()
            .is_some_and(|extension| extension == EXTENSION)
            && fs::symlink_metadata(&path)?.file_type().is_file()
        {
            found.push(path);
        }
    }
    match found.len() {
        0 => Ok(None),
        1 => Ok(found.pop()),
        _ => bail!(
            "{} holds several archives; leave only one",
            directory.display()
        ),
    }
}

/// How many passphrases [`take_dropped`] asks for before it gives up.
const PASSPHRASE_ATTEMPTS: u32 = 3;

/// Unpack the archive dropped into `directory` to `target` (kept for the
/// first session's `nixpp setup`) and delete it. An archive unpacked by an
/// earlier, interrupted start is reused. The passphrase comes from
/// `ARCHIVE.passphrase` next to it (deleted after reading), else from `ask`
/// (`None`: no passphrase given), which is told whether a previous one was
/// wrong. `Ok(None)` when nothing was dropped.
pub fn take_dropped(
    directory: &Path,
    target: &Path,
    ask: &mut dyn FnMut(bool) -> Option<String>,
) -> Result<Option<Unpacked>> {
    if target.is_dir() {
        return Unpacked::open(target).map(Some);
    }
    let Some(archive) = dropped(directory)? else {
        return Ok(None);
    };
    eprintln!("Installing from the offline archive {}", archive.display());
    crate::progress::archive_found(&archive);
    let file = with_suffix(&archive, ".passphrase")?;
    let mut stored = if file.is_file() {
        // Shared storage has no owner-only modes: only the app and adb can
        // write the app's folder there (Android 11 and later).
        let data = fsutil::read_bounded(&file, 64 * 1024);
        let _ = fs::remove_file(&file);
        Some(String::from_utf8(data?).context("the passphrase file must be UTF-8")?)
    } else {
        None
    };
    let mut retry = false;
    for _ in 0..PASSPHRASE_ATTEMPTS {
        let mut passphrase = || {
            let text = match stored.take() {
                Some(text) => text,
                None => ask(retry).context("no passphrase was given for the archive")?,
            };
            let line = text
                .lines()
                .next()
                .unwrap_or_default()
                .trim_end_matches('\r');
            ensure!(!line.is_empty(), "the passphrase is empty");
            Ok(SecretString::from(line.to_owned()))
        };
        match unpack_to(&archive, &mut passphrase, target) {
            Ok(unpacked) => {
                crate::progress::archive_ready(
                    &archive,
                    &unpacked.manifest.host,
                    &unpacked.manifest.user,
                );
                fs::remove_file(&archive)
                    .with_context(|| format!("cannot delete {}", archive.display()))?;
                return Ok(Some(unpacked));
            }
            Err(error) if error.downcast_ref::<WrongPassphrase>().is_some() => retry = true,
            Err(error) => return Err(error),
        }
    }
    Err(anyhow::Error::new(WrongPassphrase))
}

/// The archive path of an entry, relative and limited to the layout.
fn entry_path(path: &Path) -> Result<PathBuf> {
    let mut parts = Vec::new();
    for component in path.components() {
        match component {
            Component::Normal(part) => parts.push(part),
            Component::CurDir => {}
            _ => bail!("unsafe path {} in the archive", path.display()),
        }
    }
    let allowed = match parts.as_slice() {
        [name] => [MANIFEST, CACHE, SECRETS, DOTFILES, SETUP_CONFIG]
            .iter()
            .any(|n| name == n),
        [top, name] if *top == SECRETS => SECRET_FILES.iter().any(|n| name == n),
        [top, ..] => *top == CACHE,
        [] => false,
    };
    ensure!(
        allowed,
        "unexpected entry {} in the archive",
        path.display()
    );
    Ok(parts.iter().collect())
}

/// Unpack the tar stream: directories and regular files only, all private,
/// nothing written twice. Reads `reader` to its end, so an encrypted stream
/// verifies its last chunk too.
fn extract(reader: impl Read, into: &Path) -> Result<()> {
    let mut archive = tar::Archive::new(reader);
    for entry in archive.entries()? {
        let mut entry = entry.context("the archive is damaged (or the passphrase is wrong)")?;
        let path = entry.path()?.into_owned();
        let relative = entry_path(&path)?;
        let target = into.join(&relative);
        match entry.header().entry_type() {
            tar::EntryType::Directory => {
                DirBuilder::new()
                    .recursive(true)
                    .mode(0o700)
                    .create(&target)?;
            }
            tar::EntryType::Regular => {
                if let Some(parent) = target.parent() {
                    DirBuilder::new()
                        .recursive(true)
                        .mode(0o700)
                        .create(parent)?;
                }
                let mut output = OpenOptions::new()
                    .write(true)
                    .create_new(true)
                    .mode(0o600)
                    .custom_flags(libc::O_NOFOLLOW)
                    .open(&target)
                    .with_context(|| format!("cannot unpack {}", path.display()))?;
                io::copy(&mut entry, &mut output)
                    .context("the archive is damaged (or the passphrase is wrong)")?;
            }
            other => bail!(
                "unexpected entry type {other:?} for {} in the archive",
                path.display()
            ),
        }
    }
    io::copy(&mut archive.into_inner(), &mut io::sink())
        .context("the archive is damaged or truncated")?;
    Ok(())
}

/// A passphrase from `file` (owner-only, deleted after reading), else asked
/// on the terminal.
pub fn passphrase(file: Option<&Path>) -> Result<SecretString> {
    let text = match file {
        Some(path) => setup::read_private_file(path, "passphrase file")?,
        None => setup::prompt_secret("Archive passphrase")?,
    };
    let line = text
        .lines()
        .next()
        .unwrap_or_default()
        .trim_end_matches('\r');
    ensure!(!line.is_empty(), "the passphrase is empty");
    Ok(SecretString::from(line.to_owned()))
}

/// What installing an archive's system needs.
pub struct Install<'a> {
    pub host: &'a str,
    pub system: &'a str,
    /// `file://` URL of the cache, as the installing Nix sees it.
    pub store: String,
    pub signed: bool,
    pub encrypted: bool,
    /// The phone's trusted cache keys (never the archive's).
    pub public_keys: &'a [String],
}

/// Copy the archive's system into the store, verified like `nixpp upgrade`
/// verifies the cache pin when it is signed; an unsigned one is accepted
/// only from an encrypted archive. Returns the system's store path.
pub fn install_system(
    install: &Install<'_>,
    dry_run: bool,
    builder: &mut dyn Builder,
    report_target: impl FnOnce(&Path),
) -> Result<PathBuf> {
    ensure!(
        is_system_of(install.system, install.host),
        "the archive holds a system of another host"
    );
    if install.signed {
        let target = guest::UpgradeTarget {
            flake: String::new(),
            host: install.host.to_owned(),
            cache: Some(guest::UpgradeCache {
                store: install.store.clone(),
                pin_reader: PathBuf::from(PIN_READER),
                public_keys: install.public_keys.to_vec(),
                credentials_file: None,
            }),
            lease: None,
        };
        let mut pinned = PinnedBuilder {
            inner: builder,
            pin: install.system,
        };
        return guest::cached_upgrade(&target, dry_run, &mut pinned, report_target)
            .map_err(|error| anyhow!("{error}"));
    }
    ensure!(
        install.encrypted,
        "an unsigned system is only accepted from an encrypted archive"
    );
    report_target(Path::new(install.system));
    if !dry_run {
        // The passphrase authenticated the archive: its unsigned paths are
        // as trustworthy as the person who exported it.
        builder
            .output(
                &[
                    "nix",
                    "copy",
                    "--no-check-sigs",
                    "--from",
                    &install.store,
                    install.system,
                ]
                .map(str::to_owned),
            )
            .map_err(|error| anyhow!("{error}"))?;
    }
    Ok(PathBuf::from(install.system))
}

/// Answers the pin read of [`guest::cached_upgrade`] with the archive's
/// system; runs everything else through `inner`.
struct PinnedBuilder<'a> {
    inner: &'a mut dyn Builder,
    pin: &'a str,
}

impl Builder for PinnedBuilder<'_> {
    fn output(&mut self, command: &[String]) -> crate::error::Result<String> {
        if command == [PIN_READER] {
            return Ok(format!("{}\n", self.pin));
        }
        self.inner.output(command)
    }

    fn nix_output(&mut self, command: &[String]) -> crate::error::Result<String> {
        if command == [PIN_READER] {
            return Ok(format!("{}\n", self.pin));
        }
        self.inner.nix_output(command)
    }
}

// ---------------------------------------------------------------------------
// Export

const DEFAULT_TERMUXPP_FLAKE: &str = "github:pschmitt/termuxpp";

/// Write an offline archive for a host (run on a workstation with Nix, git
/// and rbw).
#[derive(Debug, Clone, clap::Args)]
pub struct ExportArgs {
    /// Host name of the system configuration (and of the Bitwarden items)
    #[arg(long)]
    pub host: String,
    /// Guest account of the configuration (default: `user` of the setup config)
    #[arg(long, env = "NIXPP_SETUP_USER")]
    pub user: Option<String>,
    /// The archive to write (required by `export`; `install` defaults to
    /// `$XDG_CACHE_HOME/nixpp/HOST.nixpp` and deletes it once pushed)
    #[arg(short, long, value_name = "FILE")]
    pub output: Option<PathBuf>,
    /// Build the system from this flake (no output fragment) on the
    /// configured Nix builders instead of taking the published system.
    /// It is not signed by the cache, so the archive must be encrypted
    #[arg(long, value_name = "URI", conflicts_with = "system")]
    pub flake: Option<String>,
    /// Archive this system store path from the signed cache instead of the published pin
    #[arg(long, value_name = "PATH")]
    pub system: Option<String>,
    /// Setup defaults (`KEY=VALUE`, the phone's etc/nixpp/setup.conf); travels
    /// in the archive with the secrets, for phones without one
    #[arg(long, env = "NIXPP_SETUP_CONFIG", value_name = "FILE")]
    pub config: Option<PathBuf>,
    /// Binary cache of the published systems (default: `cache_store`)
    #[arg(long, value_name = "URI")]
    pub cache_store: Option<String>,
    /// Trusted signing key of that cache; repeatable (default: `cache_public_keys`)
    #[arg(long, value_name = "KEY")]
    pub cache_public_key: Vec<String>,
    /// URL of the published system's pin, with {host} (default: `cache_pin_url`)
    #[arg(long, value_name = "URL")]
    pub cache_pin_url: Option<String>,
    /// Bitwarden item with the cache's access key (`username`) and secret (`password`)
    #[arg(long, default_value = "nixpp Niks3 cache", value_name = "ITEM")]
    pub cache_item: String,
    /// Bitwarden item with the phone's SSH key (default: `{user}@{host}`)
    #[arg(long, value_name = "ITEM")]
    pub key_item: Option<String>,
    /// Bitwarden item with the optional `age_key` field (default: `nixpp-enrollment-{host}`)
    #[arg(long, value_name = "ITEM")]
    pub enrollment_item: Option<String>,
    /// Bitwarden item with the dotfiles deploy key (`private_key`)
    #[arg(long, default_value = "dotfiles-deploy-key", value_name = "ITEM")]
    pub deploy_key_item: String,
    /// Dotfiles repository, an ssh:// URL (default: `dotfiles_repo` of the setup config)
    #[arg(long, value_name = "URL")]
    pub dotfiles_repo: Option<String>,
    /// Leave the secrets (SSH key, age key, deploy key) and the setup config out
    #[arg(long)]
    pub no_secrets: bool,
    /// Leave the dotfiles out
    #[arg(long)]
    pub no_dotfiles: bool,
    /// Leave the bootstrap packages out (the phone then downloads them)
    #[arg(long)]
    pub no_bootstrap: bool,
    /// Flake whose `lib.nixppSessionPackages` names the bootstrap packages
    #[arg(long, default_value = DEFAULT_TERMUXPP_FLAKE, value_name = "URI")]
    pub termuxpp_flake: String,
    /// Bitwarden account email, set when rbw has none (default: `email` of the setup config)
    #[arg(long, env = "RBW_EMAIL")]
    pub email: Option<String>,
    /// Encrypt with the passphrase in FILE (first line) instead of a
    /// generated one, which is written to OUTPUT.passphrase
    #[arg(long, value_name = "FILE", conflicts_with = "plaintext")]
    pub passphrase_file: Option<PathBuf>,
    /// Do not encrypt (only for an archive without secrets and dotfiles)
    #[arg(long)]
    pub plaintext: bool,
    /// Allow --plaintext with secrets and dotfiles
    #[arg(long, requires = "plaintext")]
    pub insecure_plaintext: bool,
}

/// The parts of the setup config the export uses.
struct ExportSettings {
    user: String,
    store: Option<String>,
    public_keys: Vec<String>,
    pin_url: Option<String>,
    region: String,
    dotfiles_repo: Option<String>,
    key_item: String,
    enrollment_item: String,
    email: Option<String>,
}

fn export_settings(
    args: &ExportArgs,
    config: &std::collections::HashMap<String, String>,
) -> Result<ExportSettings> {
    ensure!(store::is_host_name(&args.host), "invalid host name");
    let pick = |value: &Option<String>, key: &str| {
        value
            .clone()
            .or_else(|| config.get(key).cloned())
            .filter(|value| !value.is_empty())
    };
    let user = pick(&args.user, "user")
        .context("the guest user is unknown: pass --user (or set `user` in --config)")?;
    ensure!(store::is_user_name(&user), "invalid guest user");
    let mut public_keys = args.cache_public_key.clone();
    if public_keys.is_empty() {
        public_keys = config
            .get("cache_public_keys")
            .map(|keys| {
                keys.split([' ', ',', '\n'])
                    .filter(|key| !key.is_empty())
                    .map(str::to_owned)
                    .collect()
            })
            .unwrap_or_default();
    }
    let dotfiles_repo = pick(&args.dotfiles_repo, "dotfiles_repo").filter(|_| !args.no_dotfiles);
    ensure!(
        dotfiles_repo
            .as_deref()
            .is_none_or(setup::valid_dotfiles_repo),
        "the dotfiles repository must be an ssh:// URL"
    );
    let template = |value: &Option<String>, default: String| {
        value.as_ref().map_or(default, |item| {
            item.replace("{user}", &user).replace("{host}", &args.host)
        })
    };
    Ok(ExportSettings {
        key_item: template(&args.key_item, format!("{user}@{}", args.host)),
        enrollment_item: template(
            &args.enrollment_item,
            format!("nixpp-enrollment-{}", args.host),
        ),
        store: pick(&args.cache_store, "cache_store"),
        pin_url: pick(&args.cache_pin_url, "cache_pin_url")
            .map(|url| url.replace("{host}", &args.host)),
        region: config
            .get("cache_region")
            .cloned()
            .unwrap_or_else(|| "default".to_owned()),
        email: pick(&args.email, "email"),
        public_keys,
        dotfiles_repo,
        user,
    })
}

/// Removes a directory (the export's staging area) when dropped.
struct Staging(PathBuf);

impl Drop for Staging {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.0);
    }
}

/// `path` with `suffix` appended to its file name.
fn with_suffix(path: &Path, suffix: &str) -> Result<PathBuf> {
    let mut name = path
        .file_name()
        .context("the output needs a file name")?
        .to_os_string();
    name.push(suffix);
    Ok(path.with_file_name(name))
}

fn run(command: &mut Command, what: &str) -> Result<String> {
    let output = command
        .stdin(Stdio::null())
        .stderr(Stdio::inherit())
        .output()
        .with_context(|| format!("cannot run {what}"))?;
    ensure!(output.status.success(), "{what} failed ({})", output.status);
    String::from_utf8(output.stdout).with_context(|| format!("{what} printed no UTF-8"))
}

fn write_private(path: &Path, text: &str) -> Result<()> {
    let mut file = OpenOptions::new()
        .write(true)
        .create_new(true)
        .mode(0o600)
        .open(path)
        .with_context(|| format!("cannot create {}", path.display()))?;
    file.write_all(text.as_bytes())?;
    Ok(())
}

/// A random passphrase: 24 characters of a 32-letter alphabet (120 bits),
/// in groups of six.
fn generate_passphrase() -> Result<String> {
    const ALPHABET: &[u8; 32] = b"abcdefghijkmnpqrstuvwxyz23456789";
    let mut bytes = [0_u8; 24];
    File::open("/dev/urandom")?.read_exact(&mut bytes)?;
    let letters: Vec<char> = bytes
        .iter()
        .map(|byte| ALPHABET[usize::from(byte & 31)] as char)
        .collect();
    Ok(letters
        .chunks(6)
        .map(|chunk| chunk.iter().collect::<String>())
        .collect::<Vec<_>>()
        .join("-"))
}

/// The AWS credentials and curl SigV4 settings of the signed cache.
struct CacheLogin {
    credentials: PathBuf,
    curl: PathBuf,
}

impl CacheLogin {
    fn write(vault: &dyn setup::Vault, item: &str, region: &str, into: &Path) -> Result<Self> {
        let access = vault
            .field(item, "username")?
            .with_context(|| format!("Bitwarden item '{item}' has no username"))?;
        let secret = vault
            .field(item, "password")?
            .with_context(|| format!("Bitwarden item '{item}' has no password"))?;
        let credentials = into.join("cache_credentials");
        write_private(
            &credentials,
            &format!("[niks3]\naws_access_key_id = {access}\naws_secret_access_key = {secret}\n"),
        )?;
        let curl = into.join("pin.curl");
        write_private(
            &curl,
            &format!("aws-sigv4 = \"aws:amz:{region}:s3\"\nuser = \"{access}:{secret}\"\n"),
        )?;
        Ok(Self { credentials, curl })
    }
}

pub fn export(args: &ExportArgs) -> Result<()> {
    let config = setup::load_config(args.config.as_deref())?;
    let settings = export_settings(args, &config)?;
    let secrets = !args.no_secrets;
    let dotfiles = settings.dotfiles_repo.clone();
    ensure!(
        !args.plaintext || args.insecure_plaintext || (!secrets && dotfiles.is_none()),
        "an archive with secrets or dotfiles must be encrypted: drop --plaintext, \
         or pass --no-secrets --no-dotfiles (or --insecure-plaintext)"
    );
    ensure!(
        !args.plaintext || args.flake.is_none(),
        "a system built from a flake is not signed by the cache: only an encrypted \
         archive may carry it"
    );
    if args.flake.is_none() {
        ensure!(
            !settings.public_keys.is_empty(),
            "the signed cache's keys are unknown: pass --cache-public-key or --config"
        );
    }
    if let Some(system) = &args.system {
        ensure!(
            is_system_of(system, &args.host),
            "--system must be a store path …-termuxpp-system-{}",
            args.host
        );
    }
    let output = std::path::absolute(
        args.output
            .as_deref()
            .context("--output is required: the archive to write")?,
    )?;
    ensure!(
        !output.try_exists()?,
        "{} exists already; remove it first",
        output.display()
    );
    let passphrase_out = with_suffix(&output, ".passphrase")?;
    let passphrase = if args.plaintext {
        None
    } else if let Some(file) = &args.passphrase_file {
        let text =
            fs::read_to_string(file).with_context(|| format!("cannot read {}", file.display()))?;
        let line = text
            .lines()
            .next()
            .unwrap_or_default()
            .trim_end_matches('\r');
        ensure!(
            line.len() >= 12,
            "the passphrase must have at least 12 characters"
        );
        Some(line.to_owned())
    } else {
        ensure!(
            !passphrase_out.try_exists()?,
            "{} exists already; remove it first",
            passphrase_out.display()
        );
        Some(generate_passphrase()?)
    };

    // Large: next to the output, not in a RAM-backed TMPDIR.
    let staging = Staging(with_suffix(&output, ".staging")?);
    DirBuilder::new()
        .mode(0o700)
        .create(&staging.0)
        .with_context(|| {
            format!(
                "cannot create {} (left over from an earlier export?)",
                staging.0.display()
            )
        })?;
    let private = staging.0.join("private");
    let content = staging.0.join("content");
    DirBuilder::new().mode(0o700).create(&private)?;
    DirBuilder::new().mode(0o700).create(&content)?;
    let cache = content.join(CACHE);
    let cache_url = format!("file://{}?compression=zstd", cache.display());

    // The bootstrap package list first: it is quick, the copies are not.
    // `--refresh`: a branch URI must not resolve to an hour-old revision.
    let bootstrap: Vec<String> = if args.no_bootstrap {
        Vec::new()
    } else {
        let listed = run(
            Command::new("nix").args([
                "eval",
                "--refresh",
                "--json",
                &format!("{}#lib.nixppSessionPackages", args.termuxpp_flake),
            ]),
            "nix eval (bootstrap packages)",
        )?;
        let packages: Vec<String> =
            serde_json::from_str(&listed).context("invalid bootstrap package list")?;
        ensure!(
            packages.iter().all(|path| store::is_store_root(path)),
            "invalid bootstrap package path"
        );
        packages
    };

    let needs_cache = args.flake.is_none();
    let vault = setup::Rbw::locate();
    let login = if secrets || dotfiles.is_some() || (needs_cache && settings.store.is_some()) {
        setup::login(&vault, None, settings.email.as_deref(), &mut |prompt| {
            setup::prompt_secret(prompt)
        })?;
        true
    } else {
        false
    };

    // The system.
    let (system, signed) = match &args.flake {
        Some(flake) => {
            eprintln!("Building the system of {} from {flake}…", args.host);
            let command = guest::build_command(flake, &args.host, guest::Worker::Builders)
                .map_err(|error| anyhow!("{error}"))?;
            let (program, arguments) = command.split_first().context("empty build command")?;
            let built = run(Command::new(program).args(arguments), "nix build")?;
            let system = built.lines().last().unwrap_or_default().trim().to_owned();
            ensure!(
                is_system_of(&system, &args.host),
                "the build returned {system:?}, not a system of {}",
                args.host
            );
            eprintln!("Copying {system} into the archive…");
            run(
                Command::new("nix").args(["copy", "--to", &cache_url, &system]),
                "nix copy",
            )?;
            (system, false)
        }
        None => {
            let store = settings
                .store
                .clone()
                .context("the signed cache is unknown: pass --cache-store or --config")?;
            ensure!(login, "the signed cache needs Bitwarden");
            let cache_login =
                CacheLogin::write(&vault, &args.cache_item, &settings.region, &private)?;
            let system = match &args.system {
                Some(system) => system.clone(),
                None => {
                    let url = settings
                        .pin_url
                        .clone()
                        .context("the pin URL is unknown: pass --cache-pin-url or --config")?;
                    ensure!(
                        url.starts_with("https://"),
                        "the pin URL must be an https:// URL"
                    );
                    let pin = run(
                        Command::new("curl")
                            .arg("--disable")
                            .arg("--config")
                            .arg(&cache_login.curl)
                            .args([
                                "--fail",
                                "--silent",
                                "--show-error",
                                "--compressed",
                                "--proto",
                                "=https",
                                "--max-time",
                                "30",
                                "--max-filesize",
                                "4096",
                                &url,
                            ]),
                        "curl (cache pin)",
                    )?;
                    pin.trim().to_owned()
                }
            };
            ensure!(
                is_system_of(&system, &args.host),
                "the cache pin does not select a system of {}",
                args.host
            );
            let keys = settings.public_keys.join(" ");
            let nix = |arguments: &[&str]| {
                let mut command = Command::new("nix");
                command
                    .env("AWS_SHARED_CREDENTIALS_FILE", &cache_login.credentials)
                    .args(["--option", "trusted-public-keys", &keys])
                    .args(arguments);
                command
            };
            eprintln!("Verifying {system} in the signed cache…");
            run(
                &mut nix(&[
                    "store",
                    "verify",
                    "--store",
                    &store,
                    "--no-contents",
                    "--sigs-needed",
                    "1",
                    &system,
                ]),
                "nix store verify",
            )?;
            eprintln!("Copying {system} into the archive…");
            run(
                &mut nix(&[
                    "--option",
                    "require-sigs",
                    "true",
                    "copy",
                    "--from",
                    &store,
                    "--to",
                    &cache_url,
                    &system,
                ]),
                "nix copy",
            )?;
            (system, true)
        }
    };

    // The bootstrap packages: from cache.nixos.org, with its signatures.
    if !bootstrap.is_empty() {
        eprintln!(
            "Copying {} bootstrap packages into the archive…",
            bootstrap.len()
        );
        for package in &bootstrap {
            let copied = Command::new("nix")
                .args([
                    "copy",
                    "--from",
                    "https://cache.nixos.org",
                    "--to",
                    &cache_url,
                    package,
                ])
                .stdin(Stdio::null())
                .status()
                .context("cannot run nix copy")?;
            if !copied.success() {
                eprintln!("{package} is not on cache.nixos.org: the phone downloads it");
            }
        }
    }

    // Secrets.
    if secrets {
        let directory = content.join(SECRETS);
        DirBuilder::new().mode(0o700).create(&directory)?;
        let field = |item: &str, field: &str| {
            vault
                .field(item, field)?
                .with_context(|| format!("Bitwarden item '{item}' has no {field}"))
        };
        write_private(
            &directory.join("id_ed25519"),
            &format!("{}\n", field(&settings.key_item, "private_key")?.trim_end()),
        )?;
        write_private(
            &directory.join("id_ed25519.pub"),
            &format!("{}\n", field(&settings.key_item, "public_key")?.trim()),
        )?;
        if let Some(age) = vault.field(&settings.enrollment_item, "age_key")? {
            write_private(&directory.join("age_key"), &format!("{}\n", age.trim_end()))?;
        }
        if dotfiles.is_some()
            && let Some(key) = vault.field(&args.deploy_key_item, "private_key")?
        {
            write_private(
                &directory.join("deploy_key"),
                &format!("{}\n", key.trim_end()),
            )?;
        }
    }

    // Dotfiles: a bundle of every branch, cloned with the deploy key.
    if let Some(repo) = &dotfiles {
        let key = vault
            .field(&args.deploy_key_item, "private_key")?
            .with_context(|| {
                format!(
                    "Bitwarden item '{}' has no private_key (or pass --no-dotfiles)",
                    args.deploy_key_item
                )
            })?;
        let key_file = private.join("deploy_key");
        write_private(&key_file, &format!("{}\n", key.trim_end()))?;
        let known_hosts = private.join("known_hosts");
        write_private(&known_hosts, setup::GITHUB_KNOWN_HOSTS)?;
        let mirror = private.join("dotfiles.git");
        eprintln!("Cloning the dotfiles…");
        run(
            Command::new("git")
                .env(
                    "GIT_SSH_COMMAND",
                    format!(
                        "ssh -F /dev/null -oBatchMode=yes -oIdentitiesOnly=yes \
                         -oStrictHostKeyChecking=yes -oHostKeyAlias=ssh.github.com \
                         -oUserKnownHostsFile={} -i {}",
                        shell_quote(&known_hosts)?,
                        shell_quote(&key_file)?
                    ),
                )
                .args(["clone", "--quiet", "--mirror", "--", repo])
                .arg(&mirror),
            "git clone (dotfiles)",
        )?;
        run(
            Command::new("git")
                .arg("--git-dir")
                .arg(&mirror)
                .args(["bundle", "create", "--quiet"])
                .arg(content.join(DOTFILES))
                .arg("--all"),
            "git bundle",
        )?;
    }

    // The setup config, private like the secrets: a phone without its own
    // (a stock APK) takes it from the archive.
    if let (true, Some(path)) = (secrets, &args.config) {
        let data = fsutil::read_bounded(path, 64 * 1024)
            .with_context(|| format!("cannot read {}", path.display()))?;
        write_private(
            &content.join(SETUP_CONFIG),
            std::str::from_utf8(&data).context("the setup config must be UTF-8")?,
        )?;
    }

    let manifest = Manifest {
        format: FORMAT,
        host: args.host.clone(),
        user: settings.user.clone(),
        system,
        signed,
        dotfiles_repo: dotfiles,
    };
    write_private(
        &content.join(MANIFEST),
        &format!("{}\n", serde_json::to_string_pretty(&manifest)?),
    )?;

    eprintln!("Writing {}…", output.display());
    let partial = with_suffix(&output, ".partial")?;
    let file = OpenOptions::new()
        .write(true)
        .create_new(true)
        .mode(0o600)
        .open(&partial)
        .with_context(|| format!("cannot create {}", partial.display()))?;
    let written = write_archive(
        &content,
        BufWriter::with_capacity(1 << 20, file),
        passphrase.as_deref(),
    )
    .and_then(|file| file.sync_all().map_err(Into::into))
    .and_then(|()| fs::rename(&partial, &output).map_err(Into::into));
    if let Err(error) = written {
        let _ = fs::remove_file(&partial);
        return Err(error);
    }
    if let (Some(passphrase), None) = (&passphrase, &args.passphrase_file) {
        write_private(&passphrase_out, &format!("{passphrase}\n"))?;
        println!(
            "Wrote {} (encrypted); the passphrase is in {}. Keep it apart from the archive.",
            output.display(),
            passphrase_out.display()
        );
    } else {
        println!(
            "Wrote {}{}.",
            output.display(),
            if passphrase.is_some() {
                " (encrypted)"
            } else {
                ""
            }
        );
    }
    Ok(())
}

fn shell_quote(path: &Path) -> Result<String> {
    let text = path.to_str().context("paths must be UTF-8")?;
    Ok(format!("'{}'", text.replace('\'', "'\"'\"'")))
}

/// Write `content` as a tar stream, the manifest first, through age when a
/// passphrase is given. Returns the underlying file.
fn write_archive(
    content: &Path,
    writer: BufWriter<File>,
    passphrase: Option<&str>,
) -> Result<File> {
    fn tar<W: Write>(content: &Path, writer: W) -> Result<W> {
        let mut builder = tar::Builder::new(writer);
        builder.mode(tar::HeaderMode::Deterministic);
        builder.follow_symlinks(false);
        builder.append_path_with_name(content.join(MANIFEST), MANIFEST)?;
        for name in [CACHE, SECRETS] {
            if content.join(name).is_dir() {
                builder.append_dir_all(name, content.join(name))?;
            }
        }
        for name in [DOTFILES, SETUP_CONFIG] {
            if content.join(name).is_file() {
                builder.append_path_with_name(content.join(name), name)?;
            }
        }
        Ok(builder.into_inner()?)
    }
    let writer = match passphrase {
        Some(passphrase) => {
            let mut recipient = age::scrypt::Recipient::new(SecretString::from(passphrase));
            recipient.set_work_factor(WORK_FACTOR);
            let encryptor =
                age::Encryptor::with_recipients(std::iter::once(&recipient as &dyn age::Recipient))
                    .map_err(|error| anyhow!("cannot encrypt: {error}"))?;
            let stream = encryptor.wrap_output(writer)?;
            tar(content, stream)?.finish()?
        }
        None => tar(content, writer)?,
    };
    writer
        .into_inner()
        .map_err(|error| anyhow!("cannot write the archive: {}", error.error()))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn manifest(signed: bool) -> Manifest {
        Manifest {
            format: FORMAT,
            host: "p11".to_owned(),
            user: "nix".to_owned(),
            system: format!("/nix/store/{}-termuxpp-system-p11", "a".repeat(32)),
            signed,
            dotfiles_repo: Some("ssh://git@ssh.github.com:443/o/dotfiles.git".to_owned()),
        }
    }

    /// An exported archive's content directory.
    fn content(signed: bool, secrets: bool) -> tempfile::TempDir {
        let directory = tempfile::tempdir().unwrap();
        let root = directory.path();
        fs::create_dir_all(root.join("cache/nar")).unwrap();
        fs::write(root.join("cache/nix-cache-info"), "StoreDir: /nix/store\n").unwrap();
        fs::write(root.join("cache/nar/x.nar.zst"), vec![7_u8; 200_000]).unwrap();
        if secrets {
            fs::create_dir(root.join(SECRETS)).unwrap();
            fs::write(root.join("secrets/id_ed25519"), "private\n").unwrap();
            fs::write(root.join("secrets/id_ed25519.pub"), "public\n").unwrap();
        }
        fs::write(
            root.join(MANIFEST),
            serde_json::to_string(&manifest(signed)).unwrap(),
        )
        .unwrap();
        directory
    }

    fn archive(content: &Path, passphrase: Option<&str>) -> (tempfile::TempDir, PathBuf) {
        let directory = tempfile::tempdir().unwrap();
        let path = directory.path().join("a.tar");
        let file = File::create(&path).unwrap();
        write_archive(content, BufWriter::new(file), passphrase).unwrap();
        (directory, path)
    }

    fn no_passphrase() -> Result<SecretString> {
        panic!("a plaintext archive needs no passphrase")
    }

    #[test]
    fn encrypted_round_trip() {
        let content = content(false, true);
        let (_keep, path) = archive(content.path(), Some("correct horse battery"));
        let unpacked = unpack(&path, &mut || {
            Ok(SecretString::from("correct horse battery"))
        })
        .unwrap();
        assert!(unpacked.encrypted);
        assert_eq!(unpacked.manifest, manifest(false));
        assert!(unpacked.has_secrets());
        assert_eq!(
            fs::read(unpacked.cache().join("nar/x.nar.zst")).unwrap(),
            vec![7_u8; 200_000]
        );
        unpacked.check_private(false).unwrap();
    }

    #[test]
    fn wrong_passphrase_is_refused() {
        let content = content(true, false);
        let (_keep, path) = archive(content.path(), Some("correct horse battery"));
        assert!(unpack(&path, &mut || Ok(SecretString::from("wrong"))).is_err());
    }

    #[test]
    fn truncated_encrypted_archive_is_refused() {
        let content = content(true, false);
        let (_keep, path) = archive(content.path(), Some("correct horse battery"));
        let data = fs::read(&path).unwrap();
        fs::write(&path, &data[..data.len() - 100]).unwrap();
        assert!(
            unpack(&path, &mut || Ok(SecretString::from(
                "correct horse battery"
            )))
            .is_err()
        );
    }

    #[test]
    fn plaintext_archive_needs_a_signed_system_and_no_secrets() {
        let signed = content(true, false);
        let (_keep, path) = archive(signed.path(), None);
        let unpacked = unpack(&path, &mut no_passphrase).unwrap();
        assert!(!unpacked.encrypted);
        unpacked.check_private(false).unwrap();

        let unsigned = content(false, false);
        let (_keep, path) = archive(unsigned.path(), None);
        assert!(unpack(&path, &mut no_passphrase).is_err());

        let secret = content(true, true);
        let (_keep, path) = archive(secret.path(), None);
        let unpacked = unpack(&path, &mut no_passphrase).unwrap();
        assert!(unpacked.check_private(false).is_err());
        unpacked.check_private(true).unwrap();
    }

    const PASSPHRASE: &str = "correct horse battery";

    /// A drop folder with an encrypted archive (with a setup config) in it.
    fn dropped_archive() -> (tempfile::TempDir, PathBuf) {
        let content = content(false, true);
        fs::write(
            content.path().join(SETUP_CONFIG),
            "user=nix\ncache_store=s3://c\n",
        )
        .unwrap();
        let (_keep, path) = archive(content.path(), Some(PASSPHRASE));
        let folder = tempfile::tempdir().unwrap();
        let archive = folder.path().join("p11.nixpp");
        fs::copy(&path, &archive).unwrap();
        (folder, archive)
    }

    #[test]
    fn a_dropped_archive_is_unpacked_kept_and_consumed() {
        let (folder, archive) = dropped_archive();
        fs::write(
            with_suffix(&archive, ".passphrase").unwrap(),
            format!("{PASSPHRASE}\n"),
        )
        .unwrap();
        let state = tempfile::tempdir().unwrap();
        let target = state.path().join("runtime.archive");
        let mut ask = |_| -> Option<String> { panic!("the passphrase file answers") };
        let unpacked = take_dropped(folder.path(), &target, &mut ask)
            .unwrap()
            .unwrap();
        assert_eq!(unpacked.directory(), target);
        assert!(unpacked.encrypted);
        drop(unpacked);
        // Archive and passphrase are consumed; the unpacked copy stays.
        assert_eq!(fs::read_dir(folder.path()).unwrap().count(), 0);
        let reopened = Unpacked::open(&target).unwrap();
        assert!(reopened.encrypted);
        assert_eq!(reopened.manifest, manifest(false));
        let config = reopened.setup_config().unwrap().unwrap();
        assert_eq!(
            config.get("cache_store").map(String::as_str),
            Some("s3://c")
        );
        assert!(reopened.check_private(false).is_ok());
        // A later start reuses it without asking.
        assert!(
            take_dropped(folder.path(), &target, &mut ask)
                .unwrap()
                .is_some()
        );
    }

    #[test]
    fn a_wrong_passphrase_is_asked_again() {
        let (folder, archive) = dropped_archive();
        let state = tempfile::tempdir().unwrap();
        let target = state.path().join("runtime.archive");
        let mut asked = Vec::new();
        let mut ask = |retry| {
            asked.push(retry);
            Some(if retry { PASSPHRASE } else { "wrong" }.to_owned())
        };
        assert!(
            take_dropped(folder.path(), &target, &mut ask)
                .unwrap()
                .is_some()
        );
        assert_eq!(asked, [false, true]);
        assert!(!archive.exists());
    }

    #[test]
    fn a_dropped_archive_without_passphrase_stays() {
        let (folder, archive) = dropped_archive();
        let state = tempfile::tempdir().unwrap();
        let target = state.path().join("runtime.archive");
        assert!(take_dropped(folder.path(), &target, &mut |_| None).is_err());
        assert!(archive.is_file());
        let mut wrong = |_| Some("wrong".to_owned());
        let Err(error) = take_dropped(folder.path(), &target, &mut wrong) else {
            panic!("a wrong passphrase must fail");
        };
        assert!(error.downcast_ref::<WrongPassphrase>().is_some());
        assert!(archive.is_file());
        assert!(!target.exists());
        assert!(!target.with_extension("partial").exists());
    }

    #[test]
    fn drop_folder_rules() {
        let empty = tempfile::tempdir().unwrap();
        assert!(dropped(empty.path()).unwrap().is_none());
        assert!(dropped(&empty.path().join("missing")).unwrap().is_none());
        fs::write(empty.path().join("notes.txt"), "").unwrap();
        assert!(dropped(empty.path()).unwrap().is_none());
        fs::write(empty.path().join("a.nixpp"), "").unwrap();
        assert_eq!(
            dropped(empty.path()).unwrap(),
            Some(empty.path().join("a.nixpp"))
        );
        fs::write(empty.path().join("b.nixpp"), "").unwrap();
        assert!(dropped(empty.path()).is_err());
    }

    #[test]
    fn a_plaintext_setup_config_needs_insecure_plaintext() {
        let content = content(true, false);
        fs::write(content.path().join(SETUP_CONFIG), "user=nix\n").unwrap();
        let (_keep, path) = archive(content.path(), None);
        let unpacked = unpack(&path, &mut no_passphrase).unwrap();
        assert!(unpacked.check_private(false).is_err());
        assert!(unpacked.check_private(true).is_ok());
    }

    #[test]
    fn entries_outside_the_layout_are_refused() {
        for bad in [
            "../x",
            "/etc/passwd",
            "secrets/other",
            "secrets/id_ed25519/x",
            "elsewhere",
            "cache/../../x",
        ] {
            assert!(entry_path(Path::new(bad)).is_err(), "{bad}");
        }
        for good in [
            MANIFEST,
            "cache/nar/x.nar.zst",
            "./cache",
            "secrets/age_key",
            DOTFILES,
        ] {
            assert!(entry_path(Path::new(good)).is_ok(), "{good}");
        }
    }

    #[test]
    fn links_in_the_archive_are_refused() {
        let directory = tempfile::tempdir().unwrap();
        let path = directory.path().join("a.tar");
        let mut builder = tar::Builder::new(File::create(&path).unwrap());
        let mut header = tar::Header::new_gnu();
        header.set_entry_type(tar::EntryType::Symlink);
        header.set_size(0);
        builder
            .append_link(&mut header, "cache/link", "/etc/passwd")
            .unwrap();
        builder.finish().unwrap();
        drop(builder);
        assert!(unpack(&path, &mut no_passphrase).is_err());
    }

    #[test]
    fn manifest_checks_host_and_system() {
        manifest(true).check().unwrap();
        let mut other = manifest(true);
        other.host = "p12".to_owned();
        assert!(other.check().is_err());
        let mut format = manifest(true);
        format.format = 2;
        assert!(format.check().is_err());
    }

    /// Records commands and answers the cache's path-info like a signed release.
    struct Recorder(Vec<Vec<String>>);

    impl Builder for Recorder {
        fn output(&mut self, command: &[String]) -> crate::error::Result<String> {
            self.0.push(command.to_vec());
            if command.iter().any(|arg| arg == "path-info") {
                let path = command.last().unwrap();
                return Ok(format!(r#"{{"{path}":{{"ca":null,"ultimate":false}}}}"#));
            }
            Ok(String::new())
        }
    }

    #[test]
    fn signed_system_is_verified_with_the_phone_keys() {
        let manifest = manifest(true);
        let keys = vec!["cache:key".to_owned()];
        let install = Install {
            host: "p11",
            system: &manifest.system,
            store: "file:///x/cache".to_owned(),
            signed: true,
            encrypted: false,
            public_keys: &keys,
        };
        let mut recorder = Recorder(Vec::new());
        let path = install_system(&install, false, &mut recorder, |_| {}).unwrap();
        assert_eq!(path, Path::new(&manifest.system));
        let joined: Vec<String> = recorder.0.iter().map(|c| c.join(" ")).collect();
        assert!(
            joined
                .iter()
                .any(|c| c.contains("store verify") && c.contains("cache:key"))
        );
        assert!(
            joined
                .iter()
                .any(|c| c.contains("copy --from file:///x/cache")
                    && c.contains("require-sigs true"))
        );
        assert!(joined.iter().all(|c| !c.contains("--no-check-sigs")));
    }

    #[test]
    fn unsigned_system_needs_encryption() {
        let manifest = manifest(false);
        let mut install = Install {
            host: "p11",
            system: &manifest.system,
            store: "file:///x/cache".to_owned(),
            signed: false,
            encrypted: false,
            public_keys: &[],
        };
        assert!(install_system(&install, false, &mut Recorder(Vec::new()), |_| {}).is_err());
        install.encrypted = true;
        let mut recorder = Recorder(Vec::new());
        install_system(&install, false, &mut recorder, |_| {}).unwrap();
        assert_eq!(recorder.0.len(), 1);
        assert!(recorder.0[0].contains(&"--no-check-sigs".to_owned()));
        // Another host's system is refused either way.
        install.host = "p12";
        assert!(install_system(&install, false, &mut Recorder(Vec::new()), |_| {}).is_err());
    }

    #[test]
    fn generated_passphrases_are_grouped() {
        let passphrase = generate_passphrase().unwrap();
        assert_eq!(passphrase.len(), 24 + 3);
        assert_eq!(passphrase.matches('-').count(), 3);
        assert_ne!(passphrase, generate_passphrase().unwrap());
    }
}
