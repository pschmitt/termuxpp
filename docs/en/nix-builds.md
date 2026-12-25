# Building guest systems

Never compile a guest system on the phone or on a workstation. Build on a
disposable worker and let the phone substitute the result from a signed cache.
These are the procedures for a flake that defines
`termuxppConfigurations.<host>` (see [Nix guest system](nix-system.md)).

## Build on a native aarch64 rworker

The systems are `aarch64-linux`; build them natively on a GitHub ARM runner
lease rather than under emulation. `rworker up` sets the lease up for the
private S3 cache, private flake inputs and a niks3 push token (opt out with
`--no-credentials`), so plain `nix` and `niks3` work there:

```sh
rev=$(git rev-parse origin/main)   # a pushed commit of your configuration
w=$(rworker up --profile gh-aarch64 --ttl 2h --topic "termuxpp systems $rev" --json | jq -r .name)
rworker start "$w" -- "nix build --accept-flake-config -L --max-jobs 4 --cores 0 \
  --no-link --print-out-paths \
  github:me/config/$rev#termuxpp-system-phone > systems.txt \
  && nix path-info -r \$(cat systems.txt) | niks3 push --stdin"
rworker logs -f "$w"
rworker down "$w"
```

Push the whole closure (`nix path-info -r ... | niks3 push --stdin`), not only
the top-level path, then let the phones substitute (`nixpp upgrade`). A
configuration can alias `termuxppConfigurations.<host>.system` as a package
output (`packages.aarch64-linux.termuxpp-system-<host>` above) so it can be
built by attribute.

The whole system builds on `aarch64-linux`, the Android executables included:
the runtime `nixpp-runtime-termux`, its bootstrap seed, the launcher and
`rbw-termux` come from TermuxPP's packages for the aarch64 nixpkgs, which link
with nixpkgs' clang and lld against the NDK's Bionic sysroot (the NDK's own
toolchain runs on x86_64 only). An ARM lease or ARM builder therefore needs no
x86_64 prerequisite after a TermuxPP or nixpkgs bump. To check that nothing
crosses to x86_64, list the `x86_64-linux` derivations in a system's closure
(an evaluation: run it in a checkout on a worker; it prints nothing when none
is left):

```sh
nix derivation show -r "$(nix eval --raw .#packages.aarch64-linux.termuxpp-system-phone.drvPath)" |
  jq -r '(.derivations // .) | to_entries[] | select(.value.system == "x86_64-linux") | .key'
```

`nixpp setup` on a phone performs the same native build itself: it leases a
`gh-aarch64` worker with the phone's key and builds there.

Checks of this repository's own modules (build on a worker):

```sh
nix build .#checks.x86_64-linux.nixpp-system .#checks.x86_64-linux.nixpp-sops
nix shell nixpkgs#shellcheck -c shellcheck nix/home-manager/scripts/*.sh
nix shell nixpkgs#python3 -c bash nix/home-manager/scripts/test-check-runtime.sh
```

To evaluate and build remotely without a cache, build the system on a worker,
then fetch the result directly on the phone:

```sh
# Worker, after syncing the source and configuring private-input authentication:
nix build '.#termuxppConfigurations.phone.system' -o phone-system
readlink -f phone-system

# Guest, using a privately configured SSH alias and pinned host key:
nix copy --from ssh://build-worker /nix/store/HASH-termuxpp-system-phone
```

A signed binary cache is an alternative to direct SSH transfer. Do not route
large closures through the workstation. Large closures must be imported
directly on the device from a signed cache or built remotely. The runtime must
already be qualified for the device's ABI and page size: the launcher accepts
only AArch64 devices with 4096-byte pages.

The package-set checks (`nix/home-manager/package-set-tests.nix`) evaluate the
generated Nixpkgs source that the guest registers. On a worker, build that
source (the `home.file.".local/share/nixpp/nixpkgs".source` of the
configuration's Home Manager configuration) to `nixpp-nixpkgs`, then run the
test against it. It forces evaluation of rsync, Neovim and `nixos-rebuild-ng`,
including their patch paths:

```sh
nix eval --impure --json --file nix/home-manager/package-set-tests.nix \
  --apply "test: test { source = $(readlink -f nixpp-nixpkgs); }"
```

Standard flake builds use pure evaluation, so the editor module cannot scan the
build host's home for user plugins. Private runtime dotfiles must not become
build inputs.

## Interactive Nix and remote builders

The guest pins both `<nixpkgs>` and the `nixpkgs` flake registry to the
configuration's input (`nix/home-manager/package-set.nix`). Use
`nix-shell -p iputils` or `nix shell nixpkgs#iputils` for `ping`; the package
is named `iputils`, not `ping`. The installed `iputils` disables Linux
capability setup to avoid the `prctl: Operation not permitted` failure
observed in SSH-launched sessions. Stock `iputils` also works in the user's
interactive app session; the failure is context-dependent, not a universal
Android limitation. Android still controls ICMP permissions, so verify actual
probes in the intended execution context. `NIX_CONF_DIR` points to the guest's
user configuration directory to avoid the runtime's `/etc` mapping during
flake-registry lookup.

For a new guest with no Nix package profile, see
[activation](nix-activation.md#activation).

`max-jobs = 0` disables local builds. Cached outputs can be downloaded;
uncached derivations require a reachable remote builder and fail rather than
compiling on the phone when none is available. The builders are the Home
Manager `nix.settings.builders`, set privately together with the corresponding
SSH configuration, authorized identity and trusted host keys. Do not embed
worker addresses or host keys in a public configuration. An ephemeral worker
entry must be replaced or removed when that worker expires. The builder must
support `aarch64-linux`, natively or through configured emulation.

## Disposable workers: `rworker-nix`

`nix/home-manager/rworker.nix` packages the `rworker-nix` wrapper (option
`nixpp.rworker.package`; the optional module also exposes `nixpp.rworker`
defaults). `rworker-nix build`, `rworker-nix shell` and `rworker-nix develop`
lease a worker for that command and delete it afterwards, including command
failure and ordinary termination signals. They do not rewrite the normal
machines file. A lost network connection or an uncatchable kill can prevent
cleanup; the worker TTL remains the backstop, and `rworker-nix --down NAME`
retries explicit cleanup.

For local evaluation, the wrapper tries native workers for its configured Nix
target system. On ARM64 that includes the `gh-aarch64` runner, which builds in
a lease-owned Nix store. When no native profile is configured or the native
workers stay queued for two minutes and cancellation succeeds, the wrapper
tries the controller default. The fallback must provide the target platform
through Nix's `extra-platforms` and an enabled binfmt handler. Supply
`--profile` to choose a worker explicitly.

Configure a trusted controller SSH alias in `~/.config/rworker-nix/local.conf`
(`controller=rworker-controller`), or pass it in the environment. The managed
`config` supplies defaults; `local.conf` overrides them and is never sourced as
shell code. For example:

```sh
RWORKER_NIX_CONTROLLER=rworker-controller rworker-nix --ttl 1h build '.#package'
RWORKER_NIX_CONTROLLER=rworker-controller rworker-nix shell nixpkgs#hello -c hello
```

`rworker-nix remote-build` uses the controller default so private flake and
cache access can be configured. The worker evaluates the flake and fetches the
flake and its inputs itself: `rworker setup nix` (run by `rworker up`) gives it
the local host's Nix `access-tokens`, so private GitHub and GitLab inputs work.
Only what the worker cannot fetch (a local path flake, `git+file`, ssh-only
git) is uploaded. `--upload-inputs all` uploads every locked input instead,
`--upload-inputs none` nothing (`RWORKER_NIX_UPLOAD_INPUTS` or `upload_inputs=`
in the config also set it); the default is `--upload-inputs auto`.

The public key defaults to `~/.ssh/id_ed25519.pub`; override it with
`RWORKER_NIX_KEY`. The matching private key and pinned controller host key must
already be available. No cloud credentials are needed on the phone;
environment variables supply private runtime values without putting them in
the Nix store. The phone-packaged controller client disables SSH multiplexing
because Android's translated app-private control-socket paths exceed Unix
socket limits.

The command checks the worker's pinned host key and refuses an x86 worker
unless its image advertises `aarch64-linux` and enables the corresponding qemu
binfmt handler. Local compilation remains disabled. Nix evaluation still runs
on the phone; this helper offloads builds, not evaluation. To offload
expensive evaluations, sync the source and run Nix on a worker.

## Build the APKs with Nix

The flake builds the app itself, with Gradle's dependencies pinned in
`nix/deps.json`. A `justfile` wraps the commands (`just --list`); do not build
on a workstation, use a worker (`rworker`) or pass remote-builder flags through:

```sh
just apk                  # universal debug APK: result/termuxpp-debug.apk
just apk-release          # the five release APKs (universal and per ABI) in out/release/
just apk-release --builders "ssh://worker x86_64-linux" --max-jobs 0
just install SERIAL       # adb install of the arm64 release APK (or: install SERIAL debug)
just update-deps          # regenerate nix/deps.json after a dependency change (on a worker)
```

`just apk` is `nix build .#apk`; `just apk-release` is `nix build .#apk-release`.
Both set the version name to `<versionName of app/build.gradle>+<commit>` like
the CI release build (`-dirty` is appended for an uncommitted tree), and the version
code to the number of commits. An uncommitted tree has no such number and gets 1001,
which Android refuses over a newer build: commit first. They check in
the derivation that the APKs have that version name and are debuggable exactly
for the debug build. The Nix outputs never contain a private key: `apk-release`
is unsigned, and the justfile signs the APKs with the release key from rbw
(`scripts/sign-apks.sh`) into `out/`. `SIGN=0 just apk-release` skips signing
(workers have no rbw); the `TPP_SIGNING_KEYSTORE`, `TPP_SIGNING_PASS_FILE` and
`TPP_SIGNING_ALIAS` variables sign with other key material.
