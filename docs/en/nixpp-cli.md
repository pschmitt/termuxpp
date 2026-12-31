# nixpp command

`nixpp` manages the [Nix guest system](nix-system.md) of a phone. It is a Rust
executable built from one source for the Linux guest and for Android/Bionic
(`pkgs/nixpp/`). The native controller runs independently of the guest, so a
broken guest activation cannot disable recovery. Neither side needs a Python
interpreter.

Human-readable output uses restrained terminal colors; redirected output and
`NO_COLOR` disable automatic styling. Use `--json` for machine-readable
results. Nix, Home Manager activation and the launcher remain upstream tools,
not reimplementations inside the manager.

```sh
# In the guest, with the matching native controller running:
nixpp status
nixpp doctor
nixpp list-generations
nixpp check HASH-termuxpp-system-HOST
nixpp switch HASH-termuxpp-system-HOST
# Back up (<file>.nixpp.bak) files that block the Home Manager activation:
nixpp switch HASH-termuxpp-system-HOST --backup
nixpp rollback
nixpp recover

# Check or install the system CI published for this guest in the signed cache:
nixpp upgrade --dry-run
nixpp upgrade

# Evaluate and build the flake configured in /etc/nixpp/upgrade.json instead:
nixpp upgrade --build --dry-run
nixpp upgrade --build

# Build or rebuild an explicit target using configured remote builders:
nixpp build --flake /path/to/config --host HOST
nixpp rebuild --flake /path/to/config --host HOST
# Evaluate on the first reachable configured builder too (only the flake is
# locked here; a local flake's source is copied over):
nixpp rebuild --flake /path/to/config --host HOST --remote-eval
# Alternatively lease a worker to build there (through the rworker controller
# of the `lease` section of /etc/nixpp/upgrade.json, else through rworker-nix);
# it evaluates there too:
nixpp rebuild --flake /path/to/config --host HOST --rworker
```

`status` shows the active and previous systems. Use `status --all` or
`generations` to list all retained systems. `doctor` checks the native
controller, the local Nix store, configured SSH builders and the signed cache
pin. `fetch latest` runs the configured upgrade.

## Upgrade

`upgrade` and `rebuild` copy their output to `~/.local/state/nixpp/upgrade.log`
(`$XDG_STATE_HOME/nixpp/upgrade.log`) and keep an Android notification on the
"Nix system upgrades" channel up to date: the current step, a progress bar and
a "Show log" button that follows the log in a new terminal session. Without
`tpp` or the notification permission the upgrade only prints one warning.
`nixpp logs` prints the log; `nixpp logs -f` follows it until the running
upgrade ends. Only one upgrade or rebuild runs at a time; a second one stops
at once.

Plain `upgrade` (formerly `--from-cache`, still accepted) reads the host's
published pin, verifies the system against the configured cache signing keys
and copies its closure. It uses the read-only cache credentials rendered by
SOPS. It does not fetch or evaluate the flake and does not require SSH to a
builder. Ordinary Nix commands also use this S3 cache as a substituter, with
the rendered read-only credentials when `AWS_SHARED_CREDENTIALS_FILE` is unset.

`upgrade --build` selects the host and flake from the system configuration. It
accepts `--flake` and `--host` overrides, `--rworker` to build on a leased
disposable worker instead of the configured builders, and `--remote-eval` to
evaluate where the system is built (the first reachable configured builder;
the worker with `--rworker` always evaluates); each of them implies `--build`.
`--rworker` leases a native ARM runner through the rworker controller named by
the `lease` section of `/etc/nixpp/upgrade.json` (the phone's own key, no
mesh), builds the latest revision there and copies it back: it installs that
system or fails, never an older or cached one. A configuration without a
`lease` section uses the `rworker-nix` wrapper instead (see
[builds](nix-builds.md)). With `--build`, `--dry-run` runs Nix's build planner
without contacting the native controller.

`build` returns a store path. `rebuild` builds, prepares a candidate if needed,
then requests a coordinated switch. `--max-jobs 0` prevents phone-side
compilation when using normal builders; `--rworker` uses the existing wrapper,
which enforces the same policy. The guest's remote builders are the Home
Manager `nix.settings.builders` in its `nix.conf`. The chosen remote builder
must already be trusted. This is a guest-system rebuild, not `nixos-rebuild`
or Android OS management.

### `/etc/nixpp/upgrade.json`

The system module `nixpp.upgrade` writes this file, which the controller and
`nixpp upgrade` read:

| Key | Source | Meaning |
| --- | --- | --- |
| `flake` | `nixpp.upgrade.flake` | Flake whose `termuxppConfigurations.<host>.system` is built; without it the file is not written. |
| `host` | `nixpp.upgrade.host` (default `networking.hostName`) | The host's name in that flake. |
| `cache` | `nixpp.upgrade.cache` (default: the user's Home Manager `nixpp.upgradeCache`) | Signed binary cache: `store`, `pin_reader`, `public_keys`, `credentials_file`. |
| `lease` | `nixpp.upgrade.lease` | Settings of `--rworker`: the rworker controller to lease a worker from. |
| `homeManagerBackupExtension` | `system.homeManagerBackupExtension` | Extension of the default `--backup`. |

## Offline archives

An offline archive carries what `nixpp setup` and `nixpp upgrade` would
download: the system's closure as a `file://` binary cache, the bootstrap
packages, the phone's secrets, a git bundle of the dotfiles and the phone's
setup config. Prepare it on a workstation, drop it into the app's folder before
the first start, and the app installs from it (see
[Install a phone from an archive](#install-a-phone-from-an-archive)), or install
from it by hand:

```sh
# On a workstation with Nix, git and rbw (the phone's setup.conf for defaults):
nixpp archive export --host HOST --config setup.conf -o HOST.nixpp
# The system built from a flake instead of the published one:
nixpp archive export --host HOST --config setup.conf --flake FLAKE -o HOST.nixpp

# On the phone, by hand: a fresh install from the seed guest, or an upgrade of
# an installed guest (shared storage needs the app's storage permission)
nixpp setup --archive /data/data/dev.pschmitt.termux/files/home/HOST.nixpp
nixpp upgrade --archive /android/sdcard/Download/HOST.nixpp
```

The archive is a tar stream encrypted with an [age](https://age-encryption.org)
passphrase (scrypt): `age -d` reads it too. The export generates a passphrase
and writes it to `OUTPUT.passphrase` (mode 0600); keep it apart from the
archive, for example in Bitwarden. `--passphrase-file FILE` uses your own.
On the phone, `--passphrase-file` reads it from a single-use 0600 file
(deleted after reading), else it is asked on the terminal. The archive is
unpacked into a private scratch directory, so the phone needs about twice its
size free while it installs.

| Content | Source of the export | Use on the phone |
| --- | --- | --- |
| `cache/` | The published pin from the signed cache (verified there), or `--system PATH`, or a build of `--flake` on the configured Nix builders | The system, verified like `nixpp upgrade`; the bootstrap packages of `setup` |
| bootstrap packages in `cache/` | `lib.nixppSessionPackages` of `--termuxpp-flake` (default `github:pschmitt/termuxpp`), from cache.nixos.org | Imported before cache.nixos.org; a missing one is downloaded |
| `secrets/` | Bitwarden, the same items as `setup` | `setup` uses them instead of Bitwarden |
| `dotfiles.bundle` | A mirror clone with the deploy key | `setup` clones it; `origin` points to the repository |
| `setup.conf` | The `--config` file (left out with `--no-secrets`) | `setup`'s defaults on a phone without its own setup config |

What is trusted:

- **A signed system** (the published pin or `--system`) is verified on the
  phone against its own cache keys (`/etc/nixpp/upgrade.json`, or
  `cache_public_keys` of the setup config), in plaintext and encrypted
  archives alike. Only a phone without a setup config of its own (an APK
  built without one) takes the archive's `setup.conf`, keys included, and
  only from an encrypted archive: the passphrase vouches for it as it does
  for the secrets.
- **A flake build** is not signed by the cache. Only an encrypted archive may
  carry it; the passphrase vouches for it, and Nix copies it without
  signature checks.
- **Secrets, dotfiles and the setup config** make encryption mandatory: `--plaintext` refuses
  them unless `--insecure-plaintext` is given, and `setup` refuses a plaintext
  archive's secrets the same way.

`--no-secrets`, `--no-dotfiles` and `--no-bootstrap` leave parts out (the
phone then gets them from Bitwarden, GitHub and cache.nixos.org). `upgrade
--archive` uses only the system and ignores the rest.

### Install a phone from an archive

The app installs an archive it finds in its own folder on shared storage at
the first start, with no network needed for the Nix setup. Install an APK
whose bootstrap is the slim outer environment (see
[custom AArch64 bootstrap](aarch64-bootstrap.md); it needs no `setup.conf` of
its own, version code 1001 or later) and do not open it. Then, on a
workstation with an unlocked rbw, adb and nixpp from this flake
(`packages.x86_64-linux.nixpp`), with the phone's private `setup.conf`
(nixos-config `packages.x86_64-linux.termuxpp-setup-conf`, mode 0600):

```sh
nixpp archive install --host HOST --config setup.conf --serial SERIAL
```

It exports the archive to `$XDG_CACHE_HOME/nixpp/HOST.nixpp`, pushes it with
its passphrase and opens TermuxPP, which installs from it; then it deletes
both local files (`--keep` keeps them). `--ask-passphrase` leaves the
passphrase on the workstation and the phone asks for it. `--serial`
completes the connected adb devices. All `archive export` options apply.

The same in steps:

1. **Export:**
   `nixpp archive export --host HOST --config setup.conf -o HOST.nixpp`
   writes `HOST.nixpp` and `HOST.nixpp.passphrase` (both 0600). While it
   runs, `HOST.nixpp.staging` next to the output holds the unpacked cache, so
   it needs about twice the archive's size free there.
2. **Push:** `nixpp archive push HOST.nixpp --serial SERIAL [--passphrase-file
   HOST.nixpp.passphrase] [--start]`. It checks that the phone runs Android 11
   or later and has a TermuxPP that installs archives (`--apk APK` installs
   one when it is missing or too old), and that the app is not set up yet:
   the app writes `.bootstrapped` into that folder once its prefix exists; an
   older app replaced by `--apk` counts as set up, and
   clearing its data deletes it. If it is set up, push offers to clear its
   data (`--clear` without asking), which deletes its native prefix and the
   whole guest. It then copies the archive to
   `/sdcard/Android/data/dev.pschmitt.termux/HOST.nixpp` (under a
   temporary name until it is complete). Only the app, adb and root can write
   there, Android hands that folder to the app even when adb creates it, and
   the app reads it without any permission. The archive goes into that folder
   itself: a folder adb creates below it (`files` included) belongs to the
   shell user, and the app cannot read it. Exactly one `*.nixpp` may be there.
3. **First start.** Open the app (or `--start`). Its first-start card names
   the archive and the host it installs, asks for the passphrase (unless the
   passphrase file is there; three attempts, *Skip* sets up from the network
   instead), decrypts the archive into
   `~/.local/share/termuxpp-nix.archive`, deletes the archive and the
   passphrase file from the folder and imports the bootstrap packages from
   it. The card then runs `nixpp setup --archive` on that directory as its
   last step, *Install the system*: it verifies, copies and activates the
   system, runs the runtime checks and clones the dotfiles from the bundle,
   and the first session opens in the new system. An archive with secrets
   needs no Bitwarden login.
4. **Check** `nixpp status`. Setup removes the unpacked copy when it
   finishes. If it fails, the card says so and the copy stays: the first
   terminal session retries it, and deleting
   `~/.local/share/termuxpp-nix.archive` sets up without it.

The phone needs room for the archive, its unpacked copy and the installed
system at once (about 1.9 GB, 1.9 GB and 6.2 GiB for zf10).

By hand, from the seed guest of an app that is already set up, copy the
archive into the app's home (with a debug APK:
`adb exec-in run-as dev.pschmitt.termux sh -c 'umask 077; cat > files/home/HOST.nixpp' < HOST.nixpp`)
and run `nixpp setup --archive /data/data/dev.pschmitt.termux/files/home/HOST.nixpp`
with `--passphrase-file` (a single-use 0600 file) or the passphrase typed on
the terminal. Give native paths: they work there unchanged (`~` would be the
guest's home).

## Files in the way: `--backup`

Home Manager refuses to activate when a file it manages already exists as an
unmanaged file ("Existing file ... would be clobbered"). The activating
commands (`switch`, `upgrade`, `fetch latest`, `rebuild`) take
`--backup[=EXT]`: the native controller then runs the Home Manager activation
with `HOME_MANAGER_BACKUP_EXT=EXT`, and Home Manager moves each such file to
`<file>.EXT` (`EXT` defaults to `nixpp.bak`: `~/.config/tmux/tmux.conf` becomes
`~/.config/tmux/tmux.conf.nixpp.bak`). Nothing is deleted or overwritten: if
`<file>.EXT` already exists, Home Manager fails before changing anything and
names it. Move that file away (or pick another `EXT`), run `nixpp recover`, and
retry. Only the activation of the new generation gets the variable, not
`recover`, `rollback` or the acceptance checks. `EXT` is 1 to 32 letters,
digits, `.`, `_` or `-`.

It is on by default: `system.homeManagerBackupExtension` (default `nixpp.bak`)
is written as `homeManagerBackupExtension` to `/etc/nixpp/upgrade.json`, and
every activating command backs up with it, scheduled upgrades included, so the
Nix configuration is enforced. Set another extension in the host's system
module, or `null` to fail on such files instead. `--no-backup` turns it off
for one run, an explicit `--backup=EXT` overrides the configured `EXT`. The
request carries the extension to the controller as the optional
`backupExtension` key of the `switch` management request; a controller started
before the option existed rejects it and the client says so.

Without `--backup`, a failed activation leaves the journal ("recovery is
required"), and the error points at `nixpp recover` and `--backup`.

## Generations

`nixpp gc --keep-generations 3 --dry-run` previews a cleanup. GC preserves the
active and rollback generations and any generation used by a running session.
It defers cleanup while activation is unfinished or a session is still running
with a launcher that predates generation leases. When a generation is pruned,
GC also drops its unused Home Manager profile links so they release the old
closure. It removes the old versions of the user's Nix profile too (two per
switch, each with the packages of its system; `nix profile rollback` then has
nothing to go back to, `nixpp rollback` is not affected), and the root of the
Home Manager generation from before the first switch once no rollback leads to it.
A job left in the background over SSH (`nohup ... &`) holds no generation lease
and defers the cleanup as well.

`nixpp diff` compares the previous generation with the active one. The
terminal output uses `dix` to show version changes, added and removed packages
and a closure size summary. To compare two retained generations, get their
numbers with `nixpp list-generations` and pass them in order, for example
`nixpp diff 12 14`. `nixpp --json diff` includes the generation paths.

## Controller and runtime

`NIXPP_RUNTIME` supplies the native runtime directory through `/android`;
`NIXPP_SOCKET` supplies the guest-visible management socket. The launcher sets
both. `rebuild --runtime PATH` can override the former. The native service
runs outside the guest, permits only same-UID clients and fixed management
operations, and executes no arbitrary client-supplied native command.

How a switch works, how it is recovered and how candidates are prepared:
[activation and recovery](nix-activation.md).
