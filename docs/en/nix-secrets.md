# Secrets (sops-nix)

Both layers can install secrets with the pinned upstream
[sops-nix](https://github.com/Mic92/sops-nix) installer; there is no systemd,
no root and no daemon.

## System layer

`nix/system/sops.nix` reuses the pinned upstream Home Manager module for every
`sops.*` option (including templates), its assertions, its manifest and its
installer script. It is evaluated against inert option sinks for the few Home
Manager and systemd options that module writes; nothing reads them and no
systemd is run or faked. The installer script is read from the unit's
`ExecStart`, and `sops.environment` is applied from its literal values.

**Contract with the runtime.** The manifest gains an optional field

```json
"systemSecrets": "/nix/store/<hash>-activate-secrets/bin/activate-secrets"
```

and the toplevel exposes the same executable as `bin/activate-secrets` (a
symlink). It is present only when `sops.secrets` is not empty, and absent
otherwise and in older generations. The controller runs it with no arguments
in the freshly selected candidate environment, after the journal is persisted
and before the matching Home Manager `activate`, for switch, rollback and
recover. A non-zero exit fails the activation, so no Home Manager mutation
happens after a failed system secret install. It uses `$XDG_RUNTIME_DIR` when
set and falls back to `nixpp.sops.runtimeDir` (`/run`). It is idempotent and
re-runnable for recovery.

## Home Manager layer

`nix/home-manager/sops.nix` reuses the pinned upstream Home Manager sops-nix
module for options, assertions, manifest generation and the installer, but
replaces its activation: upstream restarts a systemd user unit, which does not
exist here. Upstream's installer script instead runs from
`home.activation.sops-nix` (after `linkGeneration`, before
`androidAcceptance`), so a failed decryption fails the activation. The
upstream unit files are disabled. Like upstream, nothing is added without
secrets, so existing generations and guests are unaffected.

```nix
sops = {
  defaultSopsFile = ./secrets.yaml;       # in the store; contains only ciphertext
  age.keyFile = "/home/me/.config/sops/age/keys.txt";  # outside the store
  secrets.example = { };
};
```

Home Manager generations live in `$XDG_RUNTIME_DIR/secrets.d`. The launcher
sets `XDG_RUNTIME_DIR` to `/run/user/<uid>`. Override the fallback for an unset
variable with `nixpp.sops.runtimeDir`. The system's `sops.defaultSopsFile` is
handed down to Home Manager (see [nix-system.md](nix-system.md)).

## Namespaces, stale secrets and limits

**Separate namespaces.** The system layer uses `/run/secrets` (link) and
`/run/secrets.d` (generations); Home Manager uses `~/.config/sops-nix/secrets`
and `/run/user/<uid>/secrets.d`. Both run as the same Android UID, so this is
organization, not a security boundary: file modes are the only access control.

**Stale secrets and baseline.** Cleanup is upstream's and there is no state of
ours. A secret dropped from a still-configured set disappears with the pruned
generation (`keepGenerations`); its custom `path` symlink dangles. Removing
every secret leaves no hook, so nothing runs and the previously installed data
stays until removed by hand; the same holds for rolling back to a generation
without `systemSecrets` (for example the original Home-Manager-only baseline).
A changed `runtimeDir` is a different location and the earlier one is not
touched. Revocation is therefore not guaranteed by activation.

**Limits.** Decrypted secrets live under `$XDG_RUNTIME_DIR`, which is
`/tmp/run`: persistent app storage in the guest, not tmpfs. They are not in the
Nix store, but they do survive reboots until removed. `sops.environment` values
are literal strings (not pre-quoted as for systemd units).

## Tests

[`nix/system/sops-tests.nix`](../../nix/system/sops-tests.nix) (ephemeral age
key and synthetic sops file generated inside the build) covers install, modes,
templates in both layers, namespace separation, the `%r` fallback, the exact
`systemSecrets` hook in the built manifest, failure propagation (wrong or
missing key keeps what is installed), a removed secret, the retained data when
every secret is removed, upstream's assertions and no systemd. Run it on a
build machine:

```sh
nix build .#checks.x86_64-linux.nixpp-sops
```
