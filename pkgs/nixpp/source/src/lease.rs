//! Lease a disposable rworker for `nixpp setup` and build the guest system on it.
//!
//! The phone talks to the rworker controller over plain SSH with the key it
//! just fetched from Bitwarden (the same `up` / `down` requests the rworker
//! client sends), pins the host key the controller returns, forwards its
//! ssh-agent to the worker and lets Nix fetch private GitHub flake inputs over
//! `git+ssh` at the revision the target flake's lock file names. No access token
//! and no private key ever leaves the phone: OpenStack workers and GitHub
//! runners alike only see the forwarded agent.

use crate::bootstrap::shell_quote;
use crate::upgrade_events::{self, Step};
use crate::{fsutil, store};
use anyhow::{Context, Result, bail, ensure};
use serde_json::Value;
use std::fs::{self, DirBuilder};
use std::io::Write;
use std::os::unix::fs::DirBuilderExt;
use std::path::{Path, PathBuf};
use std::process::{Child, Command, Stdio};
use std::time::{Duration, Instant};

/// The login account every rworker worker reports (`user` of `up`, a lease's
/// `endpoint.user`); workers that report none have the account of their kind.
const LEGACY_ADHOC_USER: &str = "agent";
const LEGACY_HOSTED_USER: &str = "rworker-build";

fn login_user(reported: Option<&str>, hosted: bool) -> Result<String> {
    let user = match reported.filter(|user| !user.is_empty()) {
        Some(user) => user,
        None if hosted => LEGACY_HOSTED_USER,
        None => LEGACY_ADHOC_USER,
    };
    ensure!(
        user.len() <= 32
            && user.starts_with(|c: char| c.is_ascii_lowercase() || c == '_')
            && user
                .chars()
                .all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || matches!(c, '_' | '-')),
        "the controller returned an invalid login account"
    );
    Ok(user.to_owned())
}
/// Where the worker keeps the pinned GitHub host keys and cache credentials.
const WORKER_DIR: &str = ".cache/nixpp-setup";
/// The daemon a GitHub runner lease serves its own store with (installed
/// by the rworker job agent), in the login account's home.
const HOSTED_DAEMON: &str = ".local/bin/rworker-nix-daemon";
/// Selects that store for Nix commands run in a session on the lease. The
/// build user owns it, so it is trusted and the cache options apply; the
/// runner's system Nix would ignore them.
const HOSTED_NIX_CONFIG: &str = "export NIX_CONFIG=\"build-users-group =\nsandbox = true\nstore = $HOME/.local/share/nix/rworker\"\n";

/// The rworker controller: where leases are requested.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Controller {
    user: Option<String>,
    host: String,
    port: Option<u16>,
    /// `<type> <base64>`; the connection fails for any other host key.
    host_key: String,
}

impl Controller {
    /// `[USER@]HOST[:PORT]` and the host's public key (`ssh-ed25519 AAAA...`).
    pub fn new(spec: &str, host_key: &str) -> Result<Self> {
        let valid = |value: &str| {
            !value.is_empty()
                && !value.starts_with('-')
                && value
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'_' | b'-'))
        };
        let (user, rest) = match spec.split_once('@') {
            Some((user, rest)) => (Some(user), rest),
            None => (None, spec),
        };
        let (host, port) = match rest.rsplit_once(':') {
            Some((host, port)) => (
                host,
                Some(port.parse::<u16>().context("invalid controller port")?),
            ),
            None => (rest, None),
        };
        ensure!(
            valid(host) && user.is_none_or(valid),
            "invalid rworker controller; expected [USER@]HOST[:PORT]"
        );
        let mut words = host_key.split_whitespace();
        let (kind, key) = (words.next(), words.next());
        // A trailing comment is allowed, anything else is not a key.
        ensure!(
            kind.is_some_and(|kind| kind.starts_with("ssh-") || kind.starts_with("ecdsa-"))
                && key.is_some_and(|key| {
                    key.bytes()
                        .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'+' | b'/' | b'='))
                }),
            "the rworker controller host key must be '<type> <base64>'"
        );
        Ok(Self {
            user: user.map(str::to_owned),
            host: host.to_owned(),
            port,
            host_key: format!("{} {}", kind.unwrap_or_default(), key.unwrap_or_default()),
        })
    }

    fn destination(&self) -> String {
        match &self.user {
            Some(user) => format!("{user}@{}", self.host),
            None => self.host.clone(),
        }
    }

    /// The `known_hosts` entry that pins the controller.
    pub fn known_hosts_line(&self) -> String {
        match self.port {
            Some(port) if port != 22 => format!("[{}]:{port} {}", self.host, self.host_key),
            _ => format!("{} {}", self.host, self.host_key),
        }
    }
}

/// Key and `known_hosts` file as one side (the native prefix or the guest)
/// sees them.
#[derive(Debug, Clone)]
pub struct Side {
    pub key: PathBuf,
    pub known_hosts: PathBuf,
    /// Set for a native nixpp (`nixpp setup`): the slim native prefix has no
    /// OpenSSH, so ssh, ssh-agent and ssh-add run in the guest through this
    /// runtime's session.sh, and every path handed to them is the guest's
    /// view of it (/android/...).
    pub native_runtime: Option<PathBuf>,
}

/// Where the native `path` appears in the guest: Android's root is /android.
pub fn guest_path(path: &Path) -> PathBuf {
    Path::new("/android").join(path.strip_prefix("/").unwrap_or(path))
}

impl Side {
    /// `path` as the OpenSSH tools see it.
    fn path(&self, path: &Path) -> String {
        match self.native_runtime {
            Some(_) => guest_path(path).display().to_string(),
            None => path.display().to_string(),
        }
    }

    /// `program` with `env`, here or (native) in the guest.
    pub(crate) fn command(&self, program: &str, env: &[(&str, &Path)]) -> Command {
        match &self.native_runtime {
            None => {
                let mut command = Command::new(program);
                for (key, value) in env {
                    command.env(key, value);
                }
                command
            }
            Some(runtime) => {
                let mut command = Command::new(runtime.join("session.sh"));
                command.args(["--legacy", "--", "env"]);
                for (key, value) in env {
                    command.arg(format!("{key}={}", self.path(value)));
                }
                command.arg(program);
                command
            }
        }
    }

    /// Options of every connection: only our key, only pinned host keys.
    fn pairs(&self) -> Vec<(String, String)> {
        [
            ("BatchMode", "yes".to_owned()),
            ("StrictHostKeyChecking", "yes".to_owned()),
            ("IdentitiesOnly", "yes".to_owned()),
            ("ConnectTimeout", "30".to_owned()),
            ("IdentityFile", self.path(&self.key)),
            ("UserKnownHostsFile", self.path(&self.known_hosts)),
        ]
        .map(|(key, value)| (key.to_owned(), value))
        .to_vec()
    }

    fn options(&self) -> Vec<String> {
        let mut options = vec!["-F".to_owned(), "/dev/null".to_owned()];
        for (key, value) in self.pairs() {
            options.extend(["-o".to_owned(), format!("{key}={value}")]);
        }
        options
    }

    fn proxy(&self, controller: &Controller, target: &str) -> String {
        let mut words = vec!["ssh".to_owned(), "-q".to_owned()];
        words.extend(self.options());
        if let Some(port) = controller.port {
            words.extend(["-p".to_owned(), port.to_string()]);
        }
        words.extend([
            "-W".to_owned(),
            target.to_owned(),
            "--".to_owned(),
            controller.destination(),
        ]);
        words
            .iter()
            .map(|word| shell_quote(word).replace('%', "%%"))
            .collect::<Vec<_>>()
            .join(" ")
    }

    /// `ssh` arguments to run `remote` (a shell command line) on the controller.
    fn controller_args(&self, controller: &Controller, remote: &str) -> Vec<String> {
        let mut args = self.options();
        if let Some(port) = controller.port {
            args.extend(["-p".to_owned(), port.to_string()]);
        }
        args.extend(["--".to_owned(), controller.destination(), remote.to_owned()]);
        args
    }
}

/// How the lease is released.
#[derive(Debug, Clone, PartialEq, Eq)]
enum Release {
    Adhoc(String),
    Hosted(String),
}

/// How to reach the worker.
#[derive(Debug, Clone, PartialEq, Eq)]
enum Address {
    Direct(String),
    /// The controller's loopback relay port (GitHub leases).
    Relay(u16),
}

/// A leased worker with its pinned host key.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Worker {
    name: String,
    user: String,
    address: Address,
    host_key: String,
    release: Release,
    /// Reach a direct worker through the controller instead of straight.
    via_controller: bool,
}

/// What kind of worker to ask for.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Profile {
    /// The controller's default (OpenStack) profile, or the named one.
    Adhoc(Option<String>),
    /// A GitHub runner, by rworker's runner label.
    Hosted(&'static str),
}

impl Profile {
    /// `gh-aarch64` and `gh-x86_64` lease GitHub runners; everything else is
    /// an OpenStack profile of the controller.
    pub fn parse(name: &str) -> Result<Self> {
        ensure!(
            !name.is_empty()
                && !name.starts_with('-')
                && name
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'_' | b'-')),
            "invalid worker profile"
        );
        Ok(match name {
            "gh-aarch64" => Self::Hosted("linux-arm64"),
            "gh-x86_64" => Self::Hosted("linux-x64"),
            "default" => Self::Adhoc(None),
            other => Self::Adhoc(Some(other.to_owned())),
        })
    }
}

/// What `up` needs to know about us.
#[derive(Debug, Clone)]
pub struct Request {
    pub public_key: String,
    pub owner: String,
    pub topic: String,
    pub ttl: String,
}

fn words(items: &[&str]) -> String {
    items
        .iter()
        .map(|item| shell_quote(item))
        .collect::<Vec<_>>()
        .join(" ")
}

fn adhoc_up(request: &Request, profile: Option<&str>) -> String {
    let topic = format!("topic={}", request.topic);
    let mut items = vec![
        "rworker",
        "up",
        "--ssh-key",
        &request.public_key,
        "--owner",
        &request.owner,
        "--meta",
        "agent=nixpp-setup",
        "--meta",
        &topic,
        "--ttl",
        &request.ttl,
    ];
    if let Some(profile) = profile {
        items.extend(["--profile", profile]);
    }
    words(&items)
}

fn hosted_up(request: &Request, runner: &str) -> String {
    words(&[
        "rworker",
        "github-up",
        runner,
        &request.ttl,
        &request.public_key,
        &request.owner,
        &request.topic,
    ])
}

fn release_command(release: &Release, owner: &str) -> String {
    match release {
        Release::Adhoc(name) => words(&["rworker", "down", name, "--owner", owner]),
        Release::Hosted(id) => words(&["rworker", "github-down", id, owner]),
    }
}

/// The request the rworker client sends for a CI lease's niks3 push token.
fn niks3_token_command(worker: &str, owner: &str) -> String {
    words(&["rworker", "niks3-token", worker, "--owner", owner])
}

/// The cache server and the lease's push token, from the controller's reply.
/// Not `Debug`: the token must never reach a log.
struct CacheToken {
    server_url: String,
    token: String,
}

/// Parse the `niks3-token` reply. Errors never quote the reply.
fn parse_niks3_reply(reply: &str) -> Result<CacheToken> {
    let value: Value =
        serde_json::from_str(reply.trim()).map_err(|_| anyhow::anyhow!("invalid token reply"))?;
    let issued = &value["niks3_token"];
    if issued["ok"] != true {
        let reason = issued["error"]
            .as_str()
            .filter(|reason| {
                reason.len() <= 40
                    && reason
                        .bytes()
                        .all(|b| b.is_ascii_lowercase() || matches!(b, b'-' | b' '))
            })
            .unwrap_or("unknown reason");
        bail!("the controller issued none: {reason}");
    }
    let server_url = issued["server_url"].as_str().unwrap_or_default();
    let token = issued["token"].as_str().unwrap_or_default();
    // A JWT: three base64url parts.
    ensure!(
        server_url.starts_with("https://")
            && server_url.len() <= 256
            && server_url
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'-' | b':' | b'/' | b'_'))
            && !token.is_empty()
            && token.len() <= 8192
            && token
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'-' | b'_')),
        "invalid token reply"
    );
    Ok(CacheToken {
        server_url: server_url.to_owned(),
        token: token.to_owned(),
    })
}

/// Where the runner's `niks3` wrapper (installed by its job agent) reads the
/// server and the token, relative to the build user's home.
const NIKS3_SETTINGS: &str = ".config/rworker-niks3";

/// Installs the token from stdin (0700 directory, 0600 files, like the
/// rworker client). Only the public server URL is in the command line.
fn niks3_install_script(server_url: &str) -> String {
    format!(
        "umask 077; d=\"$HOME/{NIKS3_SETTINGS}\"; mkdir -p \"$d\" && chmod 0700 \"$d\" \
         && printf '%s\\n' {} > \"$d/server-url\" \
         && cat > \"$d/token.new\" && mv -f \"$d/token.new\" \"$d/token\"",
        shell_quote(server_url)
    )
}

/// Pushes the whole closure of `generation` (a bare `niks3 push PATH` skips
/// the references when PATH itself is cached) in the lease's own store.
fn niks3_push_script(generation: &str) -> String {
    format!(
        "set -eu\n{HOSTED_NIX_CONFIG}\
         PATH=\"$HOME/.local/bin:$PATH\"; export PATH\n\
         list=$(mktemp); err=$(mktemp); trap 'rm -f \"$list\" \"$err\"' EXIT\n\
         nix path-info -r {} > \"$list\"\n\
         if ! niks3 push --stdin < \"$list\" > /dev/null 2> \"$err\"; then\n\
         \x20 tail -n 1 \"$err\" >&2\n\
         \x20 exit 1\n\
         fi\n",
        shell_quote(generation)
    )
}

/// `command` with stderr discarded: a probe whose failure is an expected answer.
pub fn quiet(command: &[String]) -> Vec<String> {
    ["sh", "-c", "exec \"$@\" 2>/dev/null", "sh"]
        .map(str::to_owned)
        .into_iter()
        .chain(command.iter().cloned())
        .collect()
}

/// `nix path-info` of `generation` in the signed cache: is it there? (`nix
/// copy` prints a red error when it is not.) Run it through [`quiet`].
pub fn cache_probe_command(store: &str, public_keys: &str, generation: &str) -> Vec<String> {
    [
        "nix",
        "--refresh",
        "--option",
        "trusted-public-keys",
        public_keys,
        "path-info",
        "--store",
        store,
        generation,
    ]
    .map(str::to_owned)
    .to_vec()
}

fn field<'a>(value: &'a Value, name: &str) -> Result<&'a str> {
    value
        .get(name)
        .and_then(Value::as_str)
        .filter(|text| !text.is_empty())
        .with_context(|| format!("the controller reply has no {name}"))
}

fn valid_worker_name(name: &str) -> bool {
    store::is_host_name(name)
}

fn valid_address(address: &str) -> bool {
    !address.starts_with('-')
        && !address.is_empty()
        && address
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'-' | b':'))
}

fn parse_host_key(key: &str) -> Result<String> {
    // Validated like the controller's key; the name is the alias.
    let mut parts = key.split_whitespace();
    match (parts.next(), parts.next()) {
        (Some(kind), Some(data))
            if (kind.starts_with("ssh-") || kind.starts_with("ecdsa-"))
                && data
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'+' | b'/' | b'=')) =>
        {
            Ok(format!("{kind} {data}"))
        }
        _ => bail!("the controller returned an invalid worker host key"),
    }
}

/// The reply of `rworker up`: `name`, `ip`, `host_key`.
fn parse_adhoc(reply: &str) -> Result<Worker> {
    let value: Value = serde_json::from_str(reply.trim()).context("invalid `up` reply")?;
    let name = field(&value, "name")?;
    let address = field(&value, "ip")?;
    ensure!(
        valid_worker_name(name) && valid_address(address),
        "the controller returned an invalid worker name or address"
    );
    Ok(Worker {
        name: name.to_owned(),
        user: login_user(value.get("user").and_then(Value::as_str), false)?,
        address: Address::Direct(address.to_owned()),
        host_key: parse_host_key(field(&value, "host_key")?)?,
        release: Release::Adhoc(name.to_owned()),
        via_controller: false,
    })
}

/// The first reply of `github-up`: the lease id and the worker's name suffix.
fn parse_hosted_started(reply: &str) -> Result<(String, String)> {
    let value: Value = serde_json::from_str(reply.trim()).context("invalid `github-up` reply")?;
    let id = field(&value, "id")?;
    let suffix = value
        .get("worker_suffix")
        .and_then(Value::as_str)
        .unwrap_or(id);
    ensure!(
        store::is_host_name(id) && store::is_host_name(suffix),
        "the controller returned an invalid lease"
    );
    Ok((id.to_owned(), format!("gha-{suffix}")))
}

enum Hosted {
    Waiting,
    Ended(String),
    Ready(Worker),
}

fn parse_hosted_status(reply: &str, id: &str, name: &str) -> Result<Hosted> {
    let value: Value =
        serde_json::from_str(reply.trim()).context("invalid `github-status` reply")?;
    Ok(match value.get("state").and_then(Value::as_str) {
        Some("ready") => {
            let endpoint = value.get("endpoint").unwrap_or(&Value::Null);
            let port = endpoint
                .get("port")
                .and_then(Value::as_u64)
                .and_then(|port| u16::try_from(port).ok())
                .filter(|port| *port >= 1024)
                .context("the runner has no relay port")?;
            Hosted::Ready(Worker {
                name: name.to_owned(),
                user: login_user(endpoint.get("user").and_then(Value::as_str), true)?,
                address: Address::Relay(port),
                host_key: parse_host_key(field(endpoint, "host_key")?)?,
                release: Release::Hosted(id.to_owned()),
                via_controller: true,
            })
        }
        Some("ended" | "cancelling" | "dispatch_unknown") => Hosted::Ended(
            value
                .get("state")
                .and_then(Value::as_str)
                .unwrap_or("ended")
                .to_owned(),
        ),
        _ => Hosted::Waiting,
    })
}

impl Worker {
    /// `known_hosts` entry that pins this worker under its name.
    pub fn known_hosts_line(&self) -> String {
        format!("{} {}", self.name, self.host_key)
    }

    /// What is particular to this worker: its pinned alias and the route.
    fn pairs(&self, side: &Side, controller: &Controller) -> Vec<(String, String)> {
        let mut pairs = vec![("HostKeyAlias".to_owned(), self.name.clone())];
        match &self.address {
            Address::Direct(address) => {
                pairs.push(("Hostname".to_owned(), address.clone()));
                if self.via_controller {
                    let proxy = side.proxy(controller, &format!("{address}:22"));
                    pairs.push(("ProxyCommand".to_owned(), proxy));
                }
            }
            Address::Relay(port) => {
                pairs.push(("Hostname".to_owned(), "127.0.0.1".to_owned()));
                pairs.push(("Port".to_owned(), port.to_string()));
                let proxy = side.proxy(controller, &format!("127.0.0.1:{port}"));
                pairs.push(("ProxyCommand".to_owned(), proxy));
            }
        }
        pairs
    }

    /// `ssh` options for this worker (destination: [`Worker::destination`]).
    pub fn ssh_options(&self, side: &Side, controller: &Controller) -> Vec<String> {
        let mut options = side.options();
        for (key, value) in self.pairs(side, controller) {
            options.extend(["-o".to_owned(), format!("{key}={value}")]);
        }
        options
    }

    /// A GitHub runner: reached through the controller's relay.
    pub fn is_hosted(&self) -> bool {
        matches!(self.release, Release::Hosted(_))
    }

    /// `user@name`: the alias carries the real address.
    pub fn destination(&self) -> String {
        format!("{}@{}", self.user, self.name)
    }

    /// The Nix store URI of the worker. A GitHub runner keeps the lease's
    /// store in the build user's home and serves it with its own daemon.
    pub fn store_uri(&self) -> String {
        if self.is_hosted() {
            format!(
                "ssh-ng://{}?remote-program=/home/{}/{HOSTED_DAEMON}",
                self.destination(),
                self.user
            )
        } else {
            format!("ssh-ng://{}", self.destination())
        }
    }

    /// An ssh_config for `side` that reaches only this worker, for tools that
    /// cannot take a ProxyCommand on their command line (`nix copy`).
    pub fn ssh_config(&self, side: &Side, controller: &Controller) -> String {
        let mut config = format!("Host {}\n", self.name);
        for (key, value) in side.pairs().into_iter().chain(self.pairs(side, controller)) {
            config.push_str(&format!("  {key} {value}\n"));
        }
        config
    }
}

/// A lease that is released when dropped, also after a failure.
pub struct Lease {
    controller: Controller,
    side: Side,
    owner: String,
    worker: Worker,
    released: bool,
    /// The runner holds a niks3 push token: its builds can go to the cache.
    cache_push: bool,
}

impl Lease {
    pub fn worker(&self) -> &Worker {
        &self.worker
    }

    /// Let a GitHub runner push what it builds to the signed cache, so the
    /// phone fetches from the cache instead of through the controller relay.
    /// The controller mints a push token for the lease (through the gate, for
    /// the phone's own lease only) and the token goes to the runner over SSH,
    /// on stdin. Never fails the caller: without a token the build is copied
    /// from the worker, as before.
    pub fn enable_cache_push(&mut self) {
        if !self.worker.is_hosted() {
            return;
        }
        match self.install_cache_token() {
            Ok(()) => self.cache_push = true,
            Err(error) => eprintln!(
                "Could not give the worker a cache push token ({error:#}); \
                 the system is copied from the worker."
            ),
        }
    }

    fn install_cache_token(&self) -> Result<()> {
        let command = niks3_token_command(&self.worker.name, &self.owner);
        // The gate's refusal text is of no use to the phone's user: one line
        // from the caller says what happens next.
        let reply = controller_output_with(&self.side, &self.controller, &command, Stdio::null())?;
        let token = parse_niks3_reply(&reply)?;
        drop(reply);
        run_on_worker(
            self,
            None,
            &niks3_install_script(&token.server_url),
            Some(&token.token),
            false,
        )
        .map(drop)
    }

    /// Upload the closure of `generation` from the runner to the signed cache
    /// (a no-op without a token). A failure is reported and does not fail
    /// the caller.
    pub fn push_to_cache(&self, generation: &str) {
        if !self.cache_push {
            return;
        }
        upgrade_events::step(Step::Upload);
        if let Err(error) = run_on_worker(self, None, &niks3_push_script(generation), None, false) {
            eprintln!(
                "Could not upload to the signed cache ({error:#}); the system is copied from the worker."
            );
        }
    }

    /// Delete the worker. Idempotent.
    pub fn release(&mut self) {
        if std::mem::replace(&mut self.released, true) {
            return;
        }
        let command = release_command(&self.worker.release, &self.owner);
        upgrade_events::step(Step::Release(self.worker.name.clone()));
        let status = self
            .side
            .command("ssh", &[])
            .args(self.side.controller_args(&self.controller, &command))
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .status();
        if !status.is_ok_and(|status| status.success()) {
            eprintln!(
                "Could not release worker {}; the controller removes it when its lease expires.",
                self.worker.name
            );
        }
    }
}

impl Drop for Lease {
    fn drop(&mut self) {
        self.release();
    }
}

fn controller_output(side: &Side, controller: &Controller, remote: &str) -> Result<String> {
    controller_output_with(side, controller, remote, Stdio::inherit())
}

fn controller_output_with(
    side: &Side,
    controller: &Controller,
    remote: &str,
    stderr: Stdio,
) -> Result<String> {
    let output = side
        .command("ssh", &[])
        .args(side.controller_args(controller, remote))
        .stdin(Stdio::null())
        .stderr(stderr)
        .output()
        .context("unable to start ssh")?;
    if !output.status.success() {
        // A piped stderr carries the gate's reason ("refused: ...").
        let reason = String::from_utf8_lossy(&output.stderr);
        match reason.lines().map(str::trim).rfind(|line| !line.is_empty()) {
            Some(reason) => bail!(
                "the rworker controller refused the request ({}: {reason})",
                output.status
            ),
            None => bail!(
                "the rworker controller refused the request ({})",
                output.status
            ),
        }
    }
    Ok(String::from_utf8(output.stdout)?)
}

/// Lease a worker, trying the profiles in order until one is ready.
pub fn lease(
    controller: &Controller,
    side: &Side,
    request: &Request,
    profiles: &[Profile],
    queue_timeout: Duration,
) -> Result<Lease> {
    ensure!(!profiles.is_empty(), "no worker profile to lease");
    let mut failures = Vec::new();
    for profile in profiles {
        upgrade_events::step(Step::Lease(format!("{profile:?}")));
        let result = match profile {
            Profile::Adhoc(name) => {
                controller_output(side, controller, &adhoc_up(request, name.as_deref()))
                    .and_then(|reply| parse_adhoc(&reply))
            }
            Profile::Hosted(runner) => hosted(side, controller, request, runner, queue_timeout),
        };
        match result {
            Ok(worker) => {
                return Ok(Lease {
                    controller: controller.clone(),
                    side: side.clone(),
                    owner: request.owner.clone(),
                    worker,
                    released: false,
                    cache_push: false,
                });
            }
            Err(error) => {
                eprintln!("Could not lease a worker: {error:#}");
                failures.push(format!("{profile:?}: {error:#}"));
            }
        }
    }
    bail!("no build worker available ({})", failures.join("; "))
}

fn hosted(
    side: &Side,
    controller: &Controller,
    request: &Request,
    runner: &str,
    queue_timeout: Duration,
) -> Result<Worker> {
    let (id, name) = parse_hosted_started(&controller_output(
        side,
        controller,
        &hosted_up(request, runner),
    )?)?;
    let release = Release::Hosted(id.clone());
    let started = Instant::now();
    // A status poll can fail transiently (the forge API, the controller):
    // retry quietly, and name the last failure only if the wait times out.
    let mut last_error = None;
    let result = (|| loop {
        if started.elapsed() >= queue_timeout {
            match last_error.take() {
                Some(error) => {
                    bail!("timed out waiting for a runner (last status error: {error:#})")
                }
                None => bail!("timed out waiting for a runner"),
            }
        }
        let reply = controller_output_with(
            side,
            controller,
            &words(&["rworker", "github-status", &id]),
            Stdio::piped(),
        );
        match reply.and_then(|reply| parse_hosted_status(&reply, &id, &name)) {
            Ok(Hosted::Ready(worker)) => return Ok(worker),
            Ok(Hosted::Ended(state)) => bail!("the runner lease ended ({state})"),
            Ok(Hosted::Waiting) => last_error = None,
            Err(error) => last_error = Some(error),
        }
        std::thread::sleep(Duration::from_secs(3));
    })();
    if result.is_err() {
        // Do not leave a queued runner behind.
        let _ = side
            .command("ssh", &[])
            .args(side.controller_args(controller, &release_command(&release, &request.owner)))
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .status();
    }
    result
}

/// A private ssh-agent holding only the enrollment key.
pub struct Agent {
    child: Child,
    socket: PathBuf,
}

impl Agent {
    pub fn start(side: &Side, directory: &Path, key: &Path) -> Result<Self> {
        let socket = directory.join("agent.sock");
        let child = side
            .command("ssh-agent", &[])
            .args(["-D", "-a"])
            .arg(side.path(&socket))
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .spawn()
            .context("unable to start ssh-agent")?;
        let agent = Self { child, socket };
        for _ in 0..50 {
            if agent.socket.exists() {
                break;
            }
            std::thread::sleep(Duration::from_millis(100));
        }
        let status = side
            .command("ssh-add", &[("SSH_AUTH_SOCK", &agent.socket)])
            .arg(side.path(key))
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .status()
            .context("unable to run ssh-add")?;
        ensure!(status.success(), "ssh-add rejected the enrollment key");
        Ok(agent)
    }

    pub fn socket(&self) -> &Path {
        &self.socket
    }
}

impl Drop for Agent {
    fn drop(&mut self) {
        let _ = self.child.kill();
        let _ = self.child.wait();
        let _ = fs::remove_file(&self.socket);
    }
}

/// The root inputs of a flake lock file that are fetched from GitHub, as
/// `(name, owner, repo, rev)`.
fn locked_github_inputs(lock: &Value) -> Vec<(String, String, String, String)> {
    let nodes = &lock["nodes"];
    let root = nodes["root"]["inputs"].as_object();
    root.into_iter()
        .flatten()
        .filter_map(|(name, node)| {
            // A list is a `follows` path: nothing to fetch.
            let locked = &nodes[node.as_str()?]["locked"];
            (locked["type"] == "github").then_some((
                name.clone(),
                locked["owner"].as_str()?.to_owned(),
                locked["repo"].as_str()?.to_owned(),
                locked["rev"].as_str()?.to_owned(),
            ))
        })
        .collect()
}

fn is_rev(value: &str) -> bool {
    value.len() == 40
        && value
            .bytes()
            .all(|b| matches!(b, b'0'..=b'9' | b'a'..=b'f'))
}

fn is_repo_part(value: &str) -> bool {
    !value.is_empty()
        && value
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'_' | b'-'))
}

/// `--override-input NAME git+ssh://...?rev=REV` for each named input, at the
/// revision the lock file records: the same source tree as the GitHub tarball
/// the lock names, but fetched with the forwarded SSH key instead of a token.
pub fn ssh_input_overrides(lock: &str, names: &[String]) -> Result<Vec<(String, String)>> {
    let lock: Value = serde_json::from_str(lock).context("invalid flake.lock")?;
    let inputs = locked_github_inputs(&lock);
    names
        .iter()
        .map(|name| {
            let (_, owner, repo, rev) = inputs
                .iter()
                .find(|(input, ..)| input == name)
                .with_context(|| format!("the flake has no locked GitHub input {name}"))?;
            ensure!(
                is_repo_part(owner) && is_repo_part(repo) && is_rev(rev),
                "invalid lock entry for input {name}"
            );
            Ok((
                name.clone(),
                format!("git+ssh://git@github.com/{owner}/{repo}?rev={rev}"),
            ))
        })
        .collect()
}

/// The flake reference of the revision `nix flake prefetch --json` resolved,
/// so the lock file read and the system built are the same revision.
pub fn pinned_flake(prefetch: &str, flake: &str) -> Result<(String, PathBuf)> {
    let value: Value = serde_json::from_str(prefetch).context("invalid prefetch reply")?;
    let path = value["storePath"]
        .as_str()
        .filter(|path| store::is_store_root(path))
        .context("prefetch returned no store path")?;
    let locked = &value["locked"];
    let pinned = match (
        locked["type"].as_str(),
        locked["owner"].as_str(),
        locked["repo"].as_str(),
        locked["rev"].as_str(),
    ) {
        (Some("github"), Some(owner), Some(repo), Some(rev))
            if is_repo_part(owner) && is_repo_part(repo) && is_rev(rev) =>
        {
            format!("github:{owner}/{repo}/{rev}")
        }
        _ => flake.to_owned(),
    };
    Ok((pinned, PathBuf::from(path)))
}

/// What to build and how Nix may reach the cache and the private inputs.
#[derive(Debug, Clone)]
pub struct Build {
    pub flake: String,
    pub target_attribute: String,
    pub ssh_inputs: Vec<String>,
    pub cache: Option<CacheOptions>,
    /// GitHub host keys for `git+ssh`.
    pub github_known_hosts: String,
    /// Resolve the flake afresh instead of from Nix's cache of the last hour
    /// (`nixpp upgrade`: the latest revision or nothing).
    pub refresh: bool,
    /// The rworker job topic the build is listed under on the worker, so that
    /// `rworker jobs` and `rworker logs -f` can follow it.
    pub topic: String,
}

/// A read-only binary cache the worker may substitute from.
#[derive(Debug, Clone)]
pub struct CacheOptions {
    pub store: String,
    pub public_keys: String,
    /// AWS shared credentials file content (profile named in the store URI).
    pub credentials: String,
}

/// The shell script run on the worker, after the files it names are in place.
pub fn build_script(
    flake: &str,
    attribute: &str,
    overrides: &[(String, String)],
    cache: Option<&CacheOptions>,
    hosted: bool,
    refresh: bool,
    topic: &str,
) -> String {
    let mut script = String::from("set -eu\n");
    if hosted {
        script.push_str(HOSTED_NIX_CONFIG);
    }
    script.push_str(
        "export GIT_SSH_COMMAND=\"ssh -oBatchMode=yes -oStrictHostKeyChecking=yes \
         -oUserKnownHostsFile=$HOME/.cache/nixpp-setup/github_known_hosts\"\n",
    );
    let mut command = vec![
        "nix".to_owned(),
        "build".to_owned(),
        "--no-link".to_owned(),
        "--print-out-paths".to_owned(),
        // Build logs, for the job log on the worker and the phone's output,
        // as Nix's event stream: nixpp prints it as usual and shows the
        // build's progress (`upgrade_events::NixLog`).
        "-L".to_owned(),
        upgrade_events::NIX_JSON[0].to_owned(),
        upgrade_events::NIX_JSON[1].to_owned(),
        // The flake's own nixConfig (its extra substituters and keys).
        "--accept-flake-config".to_owned(),
    ];
    if refresh {
        command.push("--refresh".to_owned());
    }
    if let Some(cache) = cache {
        script.push_str("export AWS_SHARED_CREDENTIALS_FILE=\"$HOME/.cache/nixpp-setup/aws\"\n");
        command.extend(
            [
                "--option",
                "extra-substituters",
                &cache.store,
                "--option",
                "extra-trusted-public-keys",
                &cache.public_keys,
            ]
            .map(str::to_owned),
        );
    }
    for (name, url) in overrides {
        command.extend(["--override-input".to_owned(), name.clone(), url.clone()]);
    }
    command.extend(["--".to_owned(), format!("{flake}#{attribute}")]);
    script.push_str(&rworker_job(
        topic,
        &command
            .iter()
            .map(|word| shell_quote(word))
            .collect::<Vec<_>>()
            .join(" "),
    ));
    script
}

/// Where the rworker job tools keep a worker's jobs (`rworker jobs`), one
/// directory each with `topic`, `started`, `pid`, `log` and, when done,
/// `exit`: `$RWORKER_JOBS_DIR` on current workers, the shared
/// `/var/lib/rworker/jobs` (group `rworker`), or the login account's own on
/// older ones; the same order as rworker's `src/jobs.sh`. A job in the shared
/// directory is readable and writable for the group, like rworker's own.
const RWORKER_JOBS: &str = r#"if [ -n "${RWORKER_JOBS_DIR:-}" ]; then root=$RWORKER_JOBS_DIR
elif [ -d /var/lib/rworker/jobs ] && [ -w /var/lib/rworker/jobs ]; then root=/var/lib/rworker/jobs
else root="$HOME/.local/state/rworker/jobs"
fi
"#;

/// Run `command` as an rworker job: its output (build logs, `-L`) also goes to
/// the job's log, so `rworker logs -f` follows the build like any other job.
/// The output path stays on standard output for nixpp. Without a job
/// directory (an older worker image, a full disk) the build just runs.
fn rworker_job(topic: &str, command: &str) -> String {
    let topic: String = topic
        .chars()
        .map(|c| if c.is_control() { ' ' } else { c })
        .take(255)
        .collect();
    format!(
        r#"{RWORKER_JOBS}job=""
if mkdir -p "$root" 2>/dev/null && job=$(mktemp -d "$root/nixpp-XXXXXXXX" 2>/dev/null)
then
  if [ "$root" != "$HOME/.local/state/rworker/jobs" ]
  then
    umask 007
    # Without the setgid bit (refused in some sandboxes) the group still gets in.
    chmod 2770 "$job" 2>/dev/null || chmod 0770 "$job"
  fi
  printf '%s\n' {topic} > "$job/topic"
  date -u +%FT%TZ > "$job/started"
  printf '%s\n' "$$" > "$job/pid"
  : > "$job/log"
fi
if [ -z "$job" ]
then
  exec {command}
fi
# fd 3 keeps the output path on standard output; the logs go through tee.
# Nix's event stream (--log-format internal-json) goes to the phone as is;
# the job log gets Nix's usual output when jq can render it, else the stream.
exec 3>&1
sink="$job/log"
render=""
if command -v jq >/dev/null 2>&1 && mkfifo "$job/events" 2>/dev/null
then
  {{ jq -nrR --unbuffered {render} || cat; }} < "$job/events" >> "$job/log" 2>/dev/null 3>&- &
  render=$!
  sink="$job/events"
fi
# The script runs under set -e: a failed build must not end the group before
# its status is recorded.
{{ {command} 2>&1 1>&3 3>&- && status=0 || status=$?; printf '%s\n' "$status" > "$job/exit"; }} | tee -a "$sink" >&2
if [ -n "$render" ]
then
  wait "$render"
  rm -f "$job/events"
fi
exit "$(cat "$job/exit" 2>/dev/null || echo 1)"
"#,
        topic = shell_quote(&topic),
        render = shell_quote(JQ_NIX_LOG),
    )
}

/// Renders Nix's event stream as Nix's usual output, like
/// [`upgrade_events::NixLog`]: messages, the text of activities at the
/// default verbosity and build logs as `NAME> LINE`; other lines unchanged.
const JQ_NIX_LOG: &str = r#"foreach inputs as $line ({names: {}, out: null};
  if ($line | startswith("@nix ")) then
    ($line[5:] | fromjson? // null) as $e
    | if $e == null then .out = $line
      elif $e.action == "msg" then .out = $e.msg
      elif $e.action == "start" then
        (if $e.type == 105 then
           .names[$e.id | tostring] = ($e.fields[0] // "" | tostring
             | sub("^.*/[0-9a-z]{32}-"; "") | sub("\\.drv$"; ""))
         else . end)
        | .out = (if ($e.level // 0) <= 3 and ($e.text // "") != ""
                  then $e.text else null end)
      elif $e.action == "stop" then del(.names[$e.id | tostring]) | .out = null
      elif $e.action == "result" and ($e.type == 101 or $e.type == 107) then
        .out = "\(.names[$e.id | tostring] // "build")> \($e.fields[0])"
      else .out = null end
  else .out = $line end;
  .out // empty)"#;

/// The `ssh` command for `script` on the worker; with an agent socket the
/// agent is forwarded (`-A`), so the key never leaves the phone.
fn worker_command(lease: &Lease, agent_socket: Option<&Path>, script: &str) -> Command {
    let env: Vec<(&str, &Path)> = agent_socket
        .map(|socket| ("SSH_AUTH_SOCK", socket))
        .into_iter()
        .collect();
    let mut command = lease.side.command("ssh", &env);
    command.args(lease.worker.ssh_options(&lease.side, &lease.controller));
    if agent_socket.is_some() {
        command.arg("-A");
    }
    command.args(["--", &lease.worker.destination(), script]);
    command
}

fn run_on_worker(
    lease: &Lease,
    agent: Option<&Agent>,
    script: &str,
    stdin: Option<&str>,
    capture: bool,
) -> Result<String> {
    let mut command = worker_command(lease, agent.map(Agent::socket), script);
    command
        .stdin(if stdin.is_some() {
            Stdio::piped()
        } else {
            Stdio::null()
        })
        .stderr(Stdio::inherit());
    if capture {
        command.stdout(Stdio::piped());
    } else {
        command.stdout(Stdio::null());
    }
    let mut child = command.spawn().context("unable to start ssh")?;
    if let (Some(input), Some(mut pipe)) = (stdin, child.stdin.take()) {
        pipe.write_all(input.as_bytes())?;
    }
    let output = child.wait_with_output()?;
    ensure!(
        output.status.success(),
        "the build worker command failed ({})",
        output.status
    );
    Ok(String::from_utf8(output.stdout)?)
}

/// Run the build `script` and return its standard output; its standard
/// error is Nix's event stream, printed through [`upgrade_events::NixLog`].
fn run_on_worker_decoding(lease: &Lease, agent: Option<&Agent>, script: &str) -> Result<String> {
    let mut command = worker_command(lease, agent.map(Agent::socket), script);
    command
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped());
    let mut child = command.spawn().context("unable to start ssh")?;
    let stderr = child.stderr.take().context("no standard error of ssh")?;
    let printer = upgrade_events::print_nix_stream(stderr);
    let output = child.wait_with_output()?;
    let _ = printer.join();
    ensure!(
        output.status.success(),
        "the build worker command failed ({})",
        output.status
    );
    Ok(String::from_utf8(output.stdout)?)
}

fn put_file(lease: &Lease, name: &str, content: &str) -> Result<()> {
    let script =
        format!("umask 077; mkdir -p \"$HOME/{WORKER_DIR}\"; cat > \"$HOME/{WORKER_DIR}/{name}\"");
    run_on_worker(lease, None, &script, Some(content), false).map(drop)
}

/// Build the target on the leased worker and return its store path.
pub fn build(lease: &Lease, agent: Option<&Agent>, spec: &Build) -> Result<String> {
    let mut flake = spec.flake.clone();
    let mut overrides = Vec::new();
    if !spec.ssh_inputs.is_empty() {
        upgrade_events::step(Step::Lock);
        let store = if lease.worker.is_hosted() {
            HOSTED_NIX_CONFIG
        } else {
            ""
        };
        let prefetch = run_on_worker(
            lease,
            None,
            &format!(
                "{store}exec nix flake prefetch --json {}-- {}",
                if spec.refresh { "--refresh " } else { "" },
                shell_quote(&spec.flake)
            ),
            None,
            true,
        )?;
        let (pinned, path) = pinned_flake(&prefetch, &spec.flake)?;
        // Through Nix: a runner's store lives under the build user's home.
        let lock = run_on_worker(
            lease,
            None,
            &format!(
                "{store}exec nix store cat {}/flake.lock",
                shell_quote(&fsutil::path_str(&path)?)
            ),
            None,
            true,
        )?;
        overrides = ssh_input_overrides(&lock, &spec.ssh_inputs)?;
        flake = pinned;
        put_file(lease, "github_known_hosts", &spec.github_known_hosts)?;
    }
    if let Some(cache) = &spec.cache {
        put_file(lease, "aws", &cache.credentials)?;
    }
    upgrade_events::step(Step::Evaluate(lease.worker.name.clone()));
    let script = build_script(
        &flake,
        &spec.target_attribute,
        &overrides,
        spec.cache.as_ref(),
        lease.worker.is_hosted(),
        spec.refresh,
        &spec.topic,
    );
    let output = run_on_worker_decoding(lease, agent, &script)?;
    let generation = output
        .lines()
        .rev()
        .map(str::trim)
        .find(|line| !line.is_empty())
        .unwrap_or_default();
    ensure!(
        store::is_store_root(generation),
        "Nix returned an invalid generation"
    );
    Ok(generation.to_owned())
}

/// A private temporary directory removed on drop.
pub struct Scratch(PathBuf);

impl Scratch {
    pub fn new(prefix: &str) -> Result<Self> {
        let nanos = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map_or(0, |time| time.subsec_nanos());
        let path = std::env::temp_dir().join(format!("{prefix}.{}.{nanos:x}", std::process::id()));
        DirBuilder::new().mode(0o700).create(&path)?;
        Ok(Self(path))
    }

    pub fn path(&self) -> &Path {
        &self.0
    }
}

impl Drop for Scratch {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.0);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const KEY: &str = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIExampleExampleExampleExampleExample";

    fn controller() -> Controller {
        Controller::new("jump@controller.example:2222", KEY).unwrap()
    }

    #[test]
    fn a_native_side_runs_openssh_in_the_guest_with_guest_paths() {
        let side = Side {
            native_runtime: Some(PathBuf::from("/data/runtime")),
            key: PathBuf::from("/data/scratch/id_ed25519"),
            known_hosts: PathBuf::from("/data/scratch/known_hosts"),
        };
        let command = side.command(
            "ssh-add",
            &[("SSH_AUTH_SOCK", Path::new("/data/s/agent.sock"))],
        );
        assert_eq!(command.get_program(), "/data/runtime/session.sh");
        let args: Vec<_> = command
            .get_args()
            .map(|arg| arg.to_str().unwrap())
            .collect();
        assert_eq!(
            args,
            [
                "--legacy",
                "--",
                "env",
                "SSH_AUTH_SOCK=/android/data/s/agent.sock",
                "ssh-add"
            ]
        );
        let options = side.options();
        assert!(options.contains(&"IdentityFile=/android/data/scratch/id_ed25519".to_owned()));
        assert!(
            options.contains(&"UserKnownHostsFile=/android/data/scratch/known_hosts".to_owned())
        );

        let guest = Side {
            native_runtime: None,
            ..side
        };
        let command = guest.command("ssh", &[]);
        assert_eq!(command.get_program(), "ssh");
        assert!(
            guest
                .options()
                .contains(&"IdentityFile=/data/scratch/id_ed25519".to_owned())
        );
    }

    fn side(name: &str) -> Side {
        Side {
            native_runtime: None,
            key: PathBuf::from(format!("/{name}/id")),
            known_hosts: PathBuf::from(format!("/{name}/known_hosts")),
        }
    }

    fn request() -> Request {
        Request {
            public_key: "ssh-ed25519 AAAAkey phone".to_owned(),
            owner: "user@host".to_owned(),
            topic: "enroll host".to_owned(),
            ttl: "2h".to_owned(),
        }
    }

    #[test]
    fn controller_spec_and_pinned_line() {
        let controller = controller();
        assert_eq!(controller.destination(), "jump@controller.example");
        assert_eq!(
            controller.known_hosts_line(),
            format!("[controller.example]:2222 {KEY}")
        );
        let plain = Controller::new("controller.example", &format!("{KEY} comment")).unwrap();
        assert_eq!(
            plain.known_hosts_line(),
            format!("controller.example {KEY}")
        );
        for bad in [
            "",
            "-oProxyCommand=x",
            "a b",
            "u@",
            "host:port",
            "host:99999",
        ] {
            assert!(Controller::new(bad, KEY).is_err(), "{bad}");
        }
        for bad in ["", "ssh-ed25519", "rsa AAAA", "ssh-ed25519 AA AA;x"] {
            let key = if bad == "ssh-ed25519 AA AA;x" {
                "ssh-ed25519 AA;x"
            } else {
                bad
            };
            assert!(Controller::new("controller.example", key).is_err(), "{key}");
        }
    }

    const TOKEN: &str = "eyJhbGciOiJFZERTQSJ9.eyJzdWIiOiJnaGEifQ.c2lnbmF0dXJl";
    const REPLY: &str = r#"{"name":"gha-0123abcd","niks3_token":{"ok":true,"expires_at":1,"server_url":"https://niks3.example.org","token":"eyJhbGciOiJFZERTQSJ9.eyJzdWIiOiJnaGEifQ.c2lnbmF0dXJl"}}"#;

    #[test]
    fn the_token_request_is_the_one_the_rworker_client_sends() {
        assert_eq!(
            niks3_token_command("gha-0123abcd", "user@host"),
            "rworker niks3-token gha-0123abcd --owner user@host"
        );
        // Quoted like every other request: the gate sees one word per argument.
        assert_eq!(
            niks3_token_command("gha-1", "a b"),
            "rworker niks3-token gha-1 --owner 'a b'"
        );
    }

    #[test]
    fn the_token_reply_is_parsed_strictly_and_never_quoted() {
        let token = parse_niks3_reply(REPLY).unwrap();
        assert_eq!(token.server_url, "https://niks3.example.org");
        assert_eq!(token.token, TOKEN);
        let refused = parse_niks3_reply(r#"{"niks3_token":{"ok":false,"error":"not-configured"}}"#)
            .err()
            .unwrap();
        assert!(refused.to_string().contains("not-configured"), "{refused}");
        for bad in [
            "",
            "not json",
            "{}",
            r#"{"niks3_token":{"ok":true}}"#,
            r#"{"niks3_token":{"ok":true,"server_url":"http://x.example","token":"a.b.c"}}"#,
            r#"{"niks3_token":{"ok":true,"server_url":"https://x.example","token":""}}"#,
            r#"{"niks3_token":{"ok":true,"server_url":"https://x.example","token":"a b"}}"#,
            r#"{"niks3_token":{"ok":true,"server_url":"https://x.example;id","token":"a.b.c"}}"#,
            r#"{"niks3_token":{"ok":true,"server_url":"https://x.example","token":"a.b.c\n"}}"#,
            // An error text that is not a plain word is not shown.
            r#"{"niks3_token":{"ok":false,"error":"SECRET-Value; rm -rf"}}"#,
        ] {
            let error = parse_niks3_reply(bad).err().unwrap().to_string();
            assert!(
                !error.contains("SECRET") && !error.contains("a.b.c"),
                "{error}"
            );
        }
    }

    #[test]
    fn the_install_script_takes_the_token_from_stdin_only() {
        let script = niks3_install_script("https://niks3.example.org");
        assert!(!script.contains(TOKEN) && !script.contains("eyJ"));
        assert!(script.starts_with("umask 077;"), "{script}");
        assert!(script.contains("chmod 0700 \"$d\""));
        assert!(script.contains("$HOME/.config/rworker-niks3"));
        assert!(script.contains("printf '%s\\n' https://niks3.example.org > \"$d/server-url\""));
        // The token file is written from stdin and moved into place.
        assert!(script.contains("cat > \"$d/token.new\" && mv -f \"$d/token.new\" \"$d/token\""));
        // A hostile URL stays data.
        assert!(niks3_install_script("https://x';id;'").contains("'https://x'\"'\"';id;'\"'\"''"));
    }

    #[test]
    fn the_push_script_uploads_the_whole_closure_from_the_lease_store() {
        let path = "/nix/store/aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa-termuxpp-system-phone";
        let script = niks3_push_script(path);
        assert!(script.starts_with("set -eu\n"));
        // The lease's own store, where the build lives.
        assert!(script.contains("store = $HOME/.local/share/nix/rworker"));
        assert!(script.contains("PATH=\"$HOME/.local/bin:$PATH\""));
        assert!(script.contains(&format!("nix path-info -r {path} > \"$list\"")));
        assert!(script.contains("niks3 push --stdin < \"$list\""));
        assert!(!script.contains("eyJ"));
        // It parses.
        let status = Command::new("sh")
            .args(["-n", "-c", &script])
            .status()
            .unwrap();
        assert!(status.success());
        let status = Command::new("sh")
            .args([
                "-n",
                "-c",
                &niks3_install_script("https://niks3.example.org"),
            ])
            .status()
            .unwrap();
        assert!(status.success());
    }

    #[test]
    fn the_probe_is_silent_and_uses_the_cache_keys() {
        let probe = cache_probe_command("s3://b?profile=p", "k:1 k:2", "/nix/store/x-y");
        assert_eq!(
            probe,
            [
                "nix",
                "--refresh",
                "--option",
                "trusted-public-keys",
                "k:1 k:2",
                "path-info",
                "--store",
                "s3://b?profile=p",
                "/nix/store/x-y"
            ]
        );
        let quiet = quiet(&probe);
        assert_eq!(quiet[..4], ["sh", "-c", "exec \"$@\" 2>/dev/null", "sh"]);
        assert_eq!(quiet[4..], probe);
        // A miss prints nothing and fails; a success prints nothing either.
        let out = Command::new("sh")
            .args(quiet_of(&["sh", "-c", "echo noise >&2; exit 1"]))
            .output()
            .unwrap();
        assert!(!out.status.success() && out.stderr.is_empty() && out.stdout.is_empty());
    }

    fn quiet_of(words: &[&str]) -> Vec<String> {
        // `quiet` output minus the leading `sh`, to run with `sh` as program.
        let words: Vec<String> = words.iter().map(|w| (*w).to_owned()).collect();
        quiet(&words).into_iter().skip(1).collect()
    }

    #[test]
    fn controller_requests() {
        let side = side("native");
        let args = side.controller_args(&controller(), "rworker down w --owner o");
        assert_eq!(args[..2], ["-F", "/dev/null"]);
        assert!(args.contains(&"StrictHostKeyChecking=yes".to_owned()));
        assert!(args.contains(&"UserKnownHostsFile=/native/known_hosts".to_owned()));
        assert!(args.windows(2).any(|pair| pair == ["-p", "2222"]));
        assert_eq!(
            args[args.len() - 3..],
            ["--", "jump@controller.example", "rworker down w --owner o"]
        );
        let up = adhoc_up(&request(), Some("standard"));
        assert_eq!(
            up,
            "rworker up --ssh-key 'ssh-ed25519 AAAAkey phone' --owner user@host \
             --meta agent=nixpp-setup --meta 'topic=enroll host' --ttl 2h --profile standard"
        );
        assert!(!adhoc_up(&request(), None).contains("--profile"));
        assert_eq!(
            hosted_up(&request(), "linux-arm64"),
            "rworker github-up linux-arm64 2h 'ssh-ed25519 AAAAkey phone' user@host 'enroll host'"
        );
        assert_eq!(
            release_command(&Release::Adhoc("adhoc-1".into()), "user@host"),
            "rworker down adhoc-1 --owner user@host"
        );
        assert_eq!(
            release_command(&Release::Hosted("abc".into()), "user@host"),
            "rworker github-down abc user@host"
        );
    }

    #[test]
    fn profiles() {
        assert_eq!(
            Profile::parse("gh-aarch64").unwrap(),
            Profile::Hosted("linux-arm64")
        );
        assert_eq!(
            Profile::parse("gh-x86_64").unwrap(),
            Profile::Hosted("linux-x64")
        );
        assert_eq!(Profile::parse("default").unwrap(), Profile::Adhoc(None));
        assert_eq!(
            Profile::parse("large-builder").unwrap(),
            Profile::Adhoc(Some("large-builder".into()))
        );
        assert!(Profile::parse("-x").is_err());
        assert!(Profile::parse("a b").is_err());
    }

    #[test]
    fn adhoc_reply_pins_the_returned_host_key() {
        let reply = format!(
            r#"{{"name":"adhoc-6d1b4f57","ip":"100.64.1.2","host_key":"{KEY} root@x","expires_at":1}}"#
        );
        let worker = parse_adhoc(&reply).unwrap();
        assert_eq!(worker.known_hosts_line(), format!("adhoc-6d1b4f57 {KEY}"));
        assert_eq!(worker.destination(), "agent@adhoc-6d1b4f57");
        let options = worker.ssh_options(&side("native"), &controller());
        assert!(options.contains(&"HostKeyAlias=adhoc-6d1b4f57".to_owned()));
        assert!(options.contains(&"Hostname=100.64.1.2".to_owned()));
        assert!(
            !options
                .iter()
                .any(|option| option.starts_with("ProxyCommand"))
        );
        for bad in [
            r#"{"name":"w","ip":"-oProxyCommand=x","host_key":"ssh-ed25519 AAAA"}"#,
            r#"{"name":"w x","ip":"1.2.3.4","host_key":"ssh-ed25519 AAAA"}"#,
            r#"{"name":"w","ip":"1.2.3.4","host_key":"nonsense"}"#,
            r#"{"name":"w","ip":"1.2.3.4"}"#,
            "not json",
        ] {
            assert!(parse_adhoc(bad).is_err(), "{bad}");
        }
    }

    #[test]
    fn hosted_lease_goes_through_the_controller_relay() {
        let (id, name) =
            parse_hosted_started(r#"{"id":"0123456789abcdef","worker_suffix":"01234567"}"#)
                .unwrap();
        assert_eq!(
            (id.as_str(), name.as_str()),
            ("0123456789abcdef", "gha-01234567")
        );
        assert!(matches!(
            parse_hosted_status(r#"{"state":"queued"}"#, &id, &name).unwrap(),
            Hosted::Waiting
        ));
        assert!(matches!(
            parse_hosted_status(r#"{"state":"ended"}"#, &id, &name).unwrap(),
            Hosted::Ended(_)
        ));
        let ready =
            format!(r#"{{"state":"ready","endpoint":{{"port":40123,"host_key":"{KEY}"}}}}"#);
        let Hosted::Ready(worker) = parse_hosted_status(&ready, &id, &name).unwrap() else {
            panic!("expected a ready worker");
        };
        assert_eq!(worker.destination(), "rworker-build@gha-01234567");
        let options = worker.ssh_options(&side("native"), &controller());
        assert!(options.contains(&"Hostname=127.0.0.1".to_owned()));
        assert!(options.contains(&"Port=40123".to_owned()));
        let proxy = options
            .iter()
            .find_map(|option| option.strip_prefix("ProxyCommand="))
            .unwrap();
        assert!(proxy.contains("-W 127.0.0.1:40123"));
        assert!(proxy.contains("jump@controller.example"));
        assert!(proxy.contains("-p 2222"));
        // Nix gets the relay through an ssh config of the guest's own paths.
        let guest = side("guest");
        let config = worker.ssh_config(&guest, &controller());
        assert!(config.starts_with("Host gha-01234567\n"));
        assert!(config.contains("  ProxyCommand ssh -q -F /dev/null"));
        assert!(config.contains("  HostKeyAlias gha-01234567\n"));
        assert!(config.contains("  IdentityFile /guest/id\n"));
        assert!(config.contains("UserKnownHostsFile=/guest/known_hosts"));
        // The runner serves the lease's own store with the job agent's daemon.
        assert_eq!(
            worker.store_uri(),
            "ssh-ng://rworker-build@gha-01234567?remote-program=/home/rworker-build/.local/bin/rworker-nix-daemon"
        );
        // Current runners report their account, rworker.
        let reported = format!(
            r#"{{"state":"ready","endpoint":{{"port":40123,"host_key":"{KEY}","user":"rworker"}}}}"#
        );
        let Hosted::Ready(worker) = parse_hosted_status(&reported, &id, &name).unwrap() else {
            panic!("expected a ready worker");
        };
        assert_eq!(
            worker.store_uri(),
            "ssh-ng://rworker@gha-01234567?remote-program=/home/rworker/.local/bin/rworker-nix-daemon"
        );
        let invalid = format!(
            r#"{{"state":"ready","endpoint":{{"port":40123,"host_key":"{KEY}","user":"x; rm"}}}}"#
        );
        assert!(parse_hosted_status(&invalid, &id, &name).is_err());
        let ports = parse_hosted_status(
            r#"{"state":"ready","endpoint":{"port":22,"host_key":"ssh-ed25519 AAAA"}}"#,
            &id,
            &name,
        );
        assert!(ports.is_err(), "privileged relay ports are refused");
    }

    #[test]
    fn hosted_builds_forward_the_agent_and_upload_no_key() {
        let ready =
            format!(r#"{{"state":"ready","endpoint":{{"port":40123,"host_key":"{KEY}"}}}}"#);
        let Hosted::Ready(worker) =
            parse_hosted_status(&ready, "0123456789abcdef", "gha-01234567").unwrap()
        else {
            panic!("expected a ready worker");
        };
        assert!(worker.is_hosted());
        let lease = Lease {
            controller: controller(),
            side: side("native"),
            owner: "user@host".to_owned(),
            worker,
            released: true,
            cache_push: false,
        };
        let command = worker_command(&lease, Some(Path::new("/run/agent.sock")), "true");
        let args: Vec<_> = command
            .get_args()
            .map(|arg| arg.to_string_lossy())
            .collect();
        assert!(args.iter().any(|arg| arg == "-A"));
        assert!(!args.iter().any(|arg| arg.contains("ForwardAgent=no")));
        assert_eq!(
            command
                .get_envs()
                .find(|(name, _)| *name == "SSH_AUTH_SOCK")
                .and_then(|(_, value)| value),
            Some(std::ffi::OsStr::new("/run/agent.sock"))
        );
        let none = worker_command(&lease, None, "true");
        assert!(!none.get_args().any(|arg| arg == "-A"));
        let script = build_script("f", "a", &[], None, true, false, "t");
        assert!(!script.contains("nixpp-setup/key"));
        assert!(!script.contains("-oIdentitiesOnly"));
    }

    const LOCK: &str = r#"{
      "nodes": {
        "root": {"inputs": {"private": "private_2", "public": "public", "alias": ["public"], "tree": "tree"}},
        "private_2": {"locked": {"type": "github", "owner": "someone", "repo": "secrets",
          "rev": "0123456789abcdef0123456789abcdef01234567", "narHash": "sha256-x"}},
        "public": {"locked": {"type": "github", "owner": "o", "repo": "r",
          "rev": "fedcba9876543210fedcba9876543210fedcba98"}},
        "tree": {"locked": {"type": "tarball", "url": "https://example.invalid/x.tar.gz"}}
      },
      "root": "root", "version": 7
    }"#;

    #[test]
    fn ssh_input_override_uses_the_locked_revision() {
        let overrides = ssh_input_overrides(LOCK, &["private".to_owned()]).unwrap();
        assert_eq!(
            overrides,
            [(
                "private".to_owned(),
                "git+ssh://git@github.com/someone/secrets?rev=0123456789abcdef0123456789abcdef01234567"
                    .to_owned()
            )]
        );
        // follows entries, missing names and non-GitHub inputs are refused
        for name in ["alias", "missing", "tree"] {
            assert!(
                ssh_input_overrides(LOCK, &[name.to_owned()]).is_err(),
                "{name}"
            );
        }
        let injected = LOCK.replace("someone", "x/../y");
        assert!(ssh_input_overrides(&injected, &["private".to_owned()]).is_err());
        let short = LOCK.replace("0123456789abcdef0123456789abcdef01234567", "abc");
        assert!(ssh_input_overrides(&short, &["private".to_owned()]).is_err());
    }

    #[test]
    fn prefetch_pins_the_revision() {
        let reply = r#"{"storePath":"/nix/store/aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa-source",
          "locked":{"type":"github","owner":"o","repo":"r","rev":"fedcba9876543210fedcba9876543210fedcba98"}}"#;
        let (flake, path) = pinned_flake(reply, "github:o/r/main").unwrap();
        assert_eq!(flake, "github:o/r/fedcba9876543210fedcba9876543210fedcba98");
        assert_eq!(
            path,
            PathBuf::from("/nix/store/aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa-source")
        );
        let other = r#"{"storePath":"/nix/store/aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa-source","locked":{"type":"git"}}"#;
        assert_eq!(
            pinned_flake(other, "git+https://e/x").unwrap().0,
            "git+https://e/x"
        );
        assert!(pinned_flake(r#"{"storePath":"/tmp/x"}"#, "f").is_err());
    }

    #[test]
    fn worker_job_logs_show_nix_events_as_nix_output() {
        if Command::new("jq").arg("--version").output().is_err() {
            eprintln!("skipped: no jq");
            return;
        }
        let home = tempfile::tempdir().unwrap();
        let events = [
            r#"@nix {"action":"msg","level":1,"msg":"warning: dirty"}"#,
            r#"@nix {"action":"start","id":7,"level":3,"type":105,"text":"building '/nix/store/air59vmr8k9imqk8sm6jh2cb0fba81i9-a-1.drv'","fields":["/nix/store/air59vmr8k9imqk8sm6jh2cb0fba81i9-a-1.drv","",1,1]}"#,
            r#"@nix {"action":"result","id":7,"type":101,"fields":["compiling"]}"#,
            r#"@nix {"action":"result","id":1,"type":105,"fields":[1,2,0,0]}"#,
            "plain line",
        ];
        let emit: String = events
            .iter()
            .map(|line| format!("printf '%s\\n' {} >&2; ", shell_quote(line)))
            .collect();
        let script = rworker_job(
            "t",
            &format!(
                "sh -c {}",
                shell_quote(&format!("{emit}echo /nix/store/out"))
            ),
        )
        .replace("/var/lib/rworker/jobs", "/nonexistent/rworker/jobs");
        let output = Command::new("sh")
            .arg("-c")
            .arg(&script)
            .env("HOME", home.path())
            .env_remove("RWORKER_JOBS_DIR")
            .output()
            .unwrap();
        assert_eq!(output.stdout, b"/nix/store/out\n");
        // The phone gets the stream itself.
        assert_eq!(
            String::from_utf8(output.stderr).unwrap(),
            events.join("\n") + "\n"
        );
        let jobs = home.path().join(".local/state/rworker/jobs");
        let job = fs::read_dir(&jobs).unwrap().next().unwrap().unwrap().path();
        assert_eq!(
            fs::read_to_string(job.join("log")).unwrap(),
            "warning: dirty\n\
             building '/nix/store/air59vmr8k9imqk8sm6jh2cb0fba81i9-a-1.drv'\n\
             a-1> compiling\n\
             plain line\n"
        );
        assert!(!job.join("events").exists());
    }

    #[test]
    fn worker_builds_are_rworker_jobs_with_their_logs() {
        let home = tempfile::tempdir().unwrap();
        // The script prefers a writable /var/lib/rworker/jobs, which every
        // rworker has; point it elsewhere so the test does not depend on the
        // machine it runs on.
        // Under set -eu, like the worker build script: the failed build's
        // status still reaches the job's exit file and the caller.
        let script = format!(
            "set -eu\n{}",
            rworker_job(
                "nixpp upgrade p11\nx",
                "sh -c 'echo /nix/store/out; echo building >&2; exit 3'",
            )
        )
        .replace("/var/lib/rworker/jobs", "/nonexistent/rworker/jobs");
        let output = Command::new("sh")
            .arg("-c")
            .arg(&script)
            .env("HOME", home.path())
            .env_remove("RWORKER_JOBS_DIR")
            .output()
            .unwrap();
        // Only the output path on standard output; the logs on standard error.
        assert_eq!(output.stdout, b"/nix/store/out\n");
        assert_eq!(output.stderr, b"building\n");
        assert_eq!(output.status.code(), Some(3));
        let jobs = home.path().join(".local/state/rworker/jobs");
        let job = fs::read_dir(&jobs).unwrap().next().unwrap().unwrap().path();
        assert!(
            job.file_name()
                .unwrap()
                .to_str()
                .unwrap()
                .starts_with("nixpp-")
        );
        assert_eq!(
            fs::read_to_string(job.join("topic")).unwrap(),
            "nixpp upgrade p11 x\n"
        );
        assert_eq!(fs::read_to_string(job.join("log")).unwrap(), "building\n");
        assert_eq!(fs::read_to_string(job.join("exit")).unwrap(), "3\n");
        assert!(!job.join("events").exists());
        assert!(job.join("started").is_file() && job.join("pid").is_file());

        // In a shared job directory (RWORKER_JOBS_DIR) the job is the group's too.
        let shared = tempfile::tempdir().unwrap();
        let output = Command::new("sh")
            .arg("-c")
            .arg(&script)
            .env("HOME", home.path())
            .env("RWORKER_JOBS_DIR", shared.path())
            .output()
            .unwrap();
        assert_eq!(output.stdout, b"/nix/store/out\n");
        let job = fs::read_dir(shared.path())
            .unwrap()
            .next()
            .unwrap()
            .unwrap()
            .path();
        use std::os::unix::fs::PermissionsExt;
        // 2770 on a worker; build sandboxes refuse the setgid bit.
        assert_eq!(
            fs::metadata(&job).unwrap().permissions().mode() & 0o777,
            0o770
        );
        assert_eq!(
            fs::metadata(job.join("log")).unwrap().permissions().mode() & 0o777,
            0o660
        );

        // Without a place for jobs the build still runs.
        let output = Command::new("sh")
            .arg("-c")
            .arg(&script)
            .env("HOME", "/nonexistent/home")
            .output()
            .unwrap();
        assert_eq!(output.stdout, b"/nix/store/out\n");
        assert_eq!(output.status.code(), Some(3));
    }

    #[test]
    fn build_script_has_overrides_and_cache_options() {
        let cache = CacheOptions {
            store: "s3://bucket?region=r&profile=niks3".to_owned(),
            public_keys: "key-1:abc key-2:def".to_owned(),
            credentials: "[niks3]\n".to_owned(),
        };
        let script = build_script(
            "github:o/r/rev",
            "termuxppConfigurations.host.system",
            &[(
                "private".to_owned(),
                "git+ssh://git@github.com/a/b?rev=c".to_owned(),
            )],
            Some(&cache),
            false,
            false,
            "nixpp upgrade host",
        );
        assert!(script.starts_with("set -eu\nexport GIT_SSH_COMMAND=\""));
        assert!(!script.contains("--refresh"));
        assert!(
            script.contains("  exec nix build ") || script.contains("  exec 'nix' 'build' "),
            "{script}"
        );
        assert!(
            script.contains(" -L ") || script.contains(" '-L' "),
            "{script}"
        );
        assert!(
            script.contains(" '--accept-flake-config' ")
                || script.contains(" --accept-flake-config ")
        );
        assert!(!script.contains("IdentitiesOnly"));
        assert!(!script.contains(" -i "), "the agent supplies the key");
        assert!(!script.contains("trap "));
        assert!(script.contains("-oStrictHostKeyChecking=yes"));
        assert!(script.contains("AWS_SHARED_CREDENTIALS_FILE=\"$HOME/.cache/nixpp-setup/aws\""));
        assert!(
            script.contains("--option extra-substituters 's3://bucket?region=r&profile=niks3'")
        );
        assert!(script.contains("--option extra-trusted-public-keys 'key-1:abc key-2:def'"));
        assert!(script.contains("--override-input private 'git+ssh://git@github.com/a/b?rev=c'"));
        assert!(script.contains("-- 'github:o/r/rev#termuxppConfigurations.host.system'\n"));
        assert!(
            !script.contains("[niks3]"),
            "credentials never enter the command line"
        );
        let plain = build_script("f", "a", &[], None, false, false, "t");
        assert!(!plain.contains("AWS_SHARED"));
        assert!(!plain.contains("--override-input"));
        assert!(!plain.contains("NIX_CONFIG"));
        let hosted = build_script("f", "a", &[], Some(&cache), true, false, "t");
        assert!(hosted.starts_with(&format!("set -eu\n{HOSTED_NIX_CONFIG}")));
        assert!(hosted.contains("store = $HOME/.local/share/nix/rworker"));
        let latest = build_script("f", "a", &[], None, false, true, "t");
        assert!(latest.contains("--refresh"));
    }
}
