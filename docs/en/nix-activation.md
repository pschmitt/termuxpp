# Activation, recovery and runtime checks

How the [nixpp](nixpp-cli.md) controller turns a built system into the running
guest, what it checks first and how to undo a failed switch. This layer does
not replace Android, run systemd or claim NixOS compatibility.

## System closure

`termuxppConfigurations.<host>.system` builds a closure containing:

- `sw`: independently selected guest-system packages and `nixpp`;
- `etc`: declarative system files with safe relative paths;
- `home-manager`: the matching Home Manager generation;
- `manifest.json`: versioned identity, runtime, session and child Home
  Manager metadata.

An associated Home Manager generation enables `activationSupported`; a system
without Home Manager can be assembled and prepared but cannot use coordinated
activation. There are no `homeConfigurations` outputs: a phone's Home Manager
configuration is `termuxppConfigurations.<host>.config.home-manager.configuration`
and phones are activated by `nixpp upgrade` or `nixpp switch` only
(`home-manager switch --flake` is not a supported path). Core packages overlap
between the two layers; activation selects the system configuration and
packages together with the associated Home Manager generation.

## Candidate preparation

```sh
/nix/store/HASH-termuxpp-system-HOST/sw/bin/nixpp prepare \
  --runtime /android/ABSOLUTE_NATIVE_RUNTIME_DIRECTORY \
  /nix/store/HASH-termuxpp-system-HOST
```

Preparation validates schema, runtime ABI, identity and required session
paths, then materializes a private `/etc` snapshot and six-line data
descriptor under `system-candidates/HASH-termuxpp-system-HOST/`. Declared
files overlay runtime defaults. Android-owned `passwd` and `group` cannot be
overridden; symlinked directories and special files are rejected. Generated
files link to the guest store. nixpp copies `termuxpp-release` because the
native launcher reads it before mounting the store. The snapshot also carries
the Android-provided defaults. A direct GC root retains the system closure and
its matching Home Manager generation. Candidates are never overwritten, and
failed copies are not published.

Explicit `session.sh --system CANDIDATE -- COMMAND` uses that candidate without
selecting it or activating Home Manager. Sessions share the persistent home
and store; they are not disposable homes or a security sandbox. Acceptance
uses isolated fixtures, not real vault authentication or cloud operations.

## Activation

The matching native controller serializes mutations with a lock:

1. Validate the retained candidate and run isolated acceptance in a fresh
   session using its `/etc` and system package path: plain by default,
   thorough when the manifest sets `thoroughCheck = true`
   (`system.thoroughCheck`, which also adds `--thorough` to the active
   acceptance hook through Home Manager).
2. Persist a journal recording the old and proposed system/Home Manager pair.
3. Run the system secret activation, if any (see [secrets](nix-secrets.md)).
4. Activate the associated Home Manager generation in that fresh candidate
   environment. Its activation hooks include the preflight and the active
   acceptance.
5. Repeat candidate acceptance and atomically publish the default system
   selection and generation state. Remove the journal only after publication
   succeeds.

First migration requires a verified old Home Manager generation, passed to the
native `nixpp --runtime DIR controller switch CANDIDATE --previous-home-manager STORE_PATH`.
A direct GC root retains that baseline until `nixpp gc` runs after a second
switch. Later guest `nixpp switch` operations
use recorded state.

For a new guest with no Nix package profile, initialize a standard modern
profile before the first activation:

```sh
nix profile add /nix/store/HASH-home-manager-generation/home-path
```

Otherwise Home Manager selects its legacy `nix-env` path, which needs to build
a profile environment and correctly fails with phone compilation disabled.

Activation hooks run the isolated candidate gate before Home Manager's
`writeBoundary`, then the real-home gate after linking files and installing
packages. A preflight failure prevents activation; a postcheck failure reports
an unsuccessful activation.

## Recovery

Activation cannot make arbitrary Home Manager file changes atomic and there is
no automatic rollback. Failure or interruption after journaling leaves the
operation pending. The activating commands (`switch`, `upgrade`, `fetch latest`,
`rebuild`) clear that once by themselves: when the controller dies during a
switch, or an earlier activation was left unfinished, they recover and then run
the switch again. A second interruption, or an activation that fails with an
error, is reported and not retried. `nixpp recover` explicitly
reactivates the journal's old Home Manager generation in its old system
environment and restores the selection. A failed recovery retains the journal.
If the guest cannot start, invoke the native controller from recovery
(`nixpp native-shell` from an Android failsafe session).

`rollback` activates the retained previous pair, including the original
Home-Manager-only baseline after the first migration. That baseline is only as
good as its own acceptance: it fails the active check if it carries a fault
the current generation has fixed. Prepared system GC roots retain matching
closures; candidates and backups are not garbage-collected. When a recovery
finds the upstream Home Manager profile pointing elsewhere than the restored
generation, it reconciles it with `nix-env --set`.

New default sessions follow `current-system`. Existing sessions keep their
selected generation. In each managed session `/run/current-system/sw/bin`
contains that generation's system tools; the launcher and the guest SSH
server add this directory to `PATH`.

`--legacy` ignores the selection and uses the original runtime configuration,
while `--bootstrap` always retains independent native bootstrap recovery. A
NixOS `system` profile is deliberately not fabricated.

On an enrolled runtime, TermuxPP publishes its installed Android library path
at app startup and after package replacement. The native controller finishes
its current request, releases the socket, and restarts with libraries from the
installed APK. APK recovery requires the matching native nixpp and TermuxPP
app. For the first rollout to an existing installation, replace both the
prefix and staged runtime nixpp binaries, refresh the launch scripts with a
native nixpp login, and restart the legacy controller once.

Home Manager validates the candidate SSH configuration and host keys before
activation. How the services hand over to the new generation:
[services](nix-services.md).

## Runtime gate

`nixpp-check-runtime` (`nix/home-manager/lifecycle.nix`,
`nix/home-manager/scripts/check-runtime.py`) checks shell startup, bare and
configured Neovim, repeated fixture-based eza listings, the local Nix
registry, Unix sockets, tmux and an already built Go executable. It also
checks real `bat` plain, numbered and highlighted rendering, nine `rg` cases
including PCRE and no-match, seven `fd` searches, isolated `rbw version` and
`osc --version` startup, `vivid` theme generation, `zoxide` database
add/query, and recursive `rsync` copies with content, mode, symlink and update
verification. These checks use generated fixtures and scratch HOME/XDG
directories even in active mode; they do not access a real vault or
authenticate to a service. It never compiles a probe on the phone.

`--thorough` adds 60 eza listings, 20 consecutive bare Neovim starts and an
offline pinned Nixpkgs evaluation (about four minutes on slow storage).
Candidate mode uses a scratch home; active mode checks the real configuration.
Neither mode is a sandbox or proof that every installed package works. Neovim
uses LuaJIT built with the JIT disabled, because executable-memory allocation
in the guest made JIT-enabled startup intermittently fail; the gate asserts
the actual runtime's `jit.status()` is false rather than relying on a build
flag. Test the gate with `nix/home-manager/scripts/test-check-runtime.sh`.

Check a switch with `nixpp-check-runtime --thorough` and `nixpp generations`.
