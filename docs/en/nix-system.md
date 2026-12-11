# Nix guest system

The flake builds the guest's Nix side much like `nixpkgs.lib.nixosSystem`
builds a NixOS machine: one evaluation produces the system closure (packages,
`/etc`, native prefix files) and the matching Home Manager generation. The
phone is activated with `nixpp upgrade` or `nixpp switch`, which build
`termuxppConfigurations.<host>.system` of the configured flake.

## Minimal configuration

```nix
{
  inputs = {
    nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";
    termuxpp = {
      url = "github:pschmitt/termuxpp";
      inputs.nixpkgs.follows = "nixpkgs";
      inputs.home-manager.follows = "home-manager";
      inputs.sops-nix.follows = "sops-nix";
    };
    home-manager = {
      url = "github:nix-community/home-manager";
      inputs.nixpkgs.follows = "nixpkgs";
    };
    sops-nix = {
      url = "github:Mic92/sops-nix";
      inputs.nixpkgs.follows = "nixpkgs";
    };
  };

  outputs =
    { nixpkgs, termuxpp, ... }:
    {
      termuxppConfigurations.myphone = termuxpp.lib.nixppSystem {
        pkgs = import nixpkgs {
          system = "aarch64-linux";
          overlays = [ termuxpp.overlays.default ];
        };
        modules = [
          {
            networking.hostName = "myphone";
            user = {
              name = "me";
              home = "/home/me";
            };
            nixpp.upgrade.flake = "github:me/config";
            home-manager.users.me = {
              home.stateVersion = "26.05";
            };
          }
        ];
      };
    };
}
```

`specialArgs` is optional and reaches every module; pass the configuration's
own `inputs` there if its modules need them.

Make termuxpp's `nixpkgs`, `home-manager` and `sops-nix` inputs follow your
own, as above. Otherwise the guest evaluates two versions of each and the
closure carries both.

The pages below cover the rest:

| Page | Content |
| --- | --- |
| [nixpp command](nixpp-cli.md) | status, upgrade, rebuild, `--backup`, generations, `upgrade.json` |
| [Activation and recovery](nix-activation.md) | system closure, candidates, switch, recover, rollback, runtime gate |
| [Services](nix-services.md) | `services.*`, `svc`, Wi-Fi gating, sshd handover |
| [Secrets](nix-secrets.md) | sops-nix in the system and Home Manager layers |
| [Building](nix-builds.md) | native aarch64 builds, remote builders, `rworker-nix` |
| [Android integration](nix-android-integration.md) | bridge, `notify-send`, `rish`, permissions, Tasker |
| [Native prefix and launcher](nix-native-prefix.md) | outer layer, bootstrap tools, launcher updates |
| [Runtime compatibility](nix-runtime-compat.md) | overlay and signal stacks |
| [Architecture](nix-architecture.md) | layers, failure modes, design principles |

## Module layout

All Nix code lives under `nix/`:

| Path | Content |
| --- | --- |
| `nix/lib.nix` | `lib.nixppSystem` |
| `nix/system/` | The system modules: native prefix files, bootstrap tools, base packages, `/etc`, services, sops, the Home Manager integration and `/etc/nixpp/upgrade.json` (`nixpp.upgrade.*`) |
| `nix/home-manager/` | The Home Manager modules (`homeManagerModules.default`) |
| `nix/overlay/` | The runtime overlay (`overlays.default`): Neovim without LuaJIT's JIT, comma on the flake registry, iputils without capabilities |

The Home Manager modules cover the bridge to Android (`bridge.nix`), app
properties and settings (`properties.nix`), lifecycle and runtime checks
(`lifecycle.nix`), permissions, self-update, `su`/`sudo`, timers, native files
and services, the pinned package set and registry (`package-set.nix`), the
signed cache (`cache.nix`), ADB listeners (`adb-shell.nix`, `adb-tcp.nix`),
sops (`sops.nix`) and the optional `rworker.nix`.

Optional system modules are exported as `nixppModules.sshd` and
`nixppModules.adb-reverse-tunnel`; add them to `modules`.

## What the Home Manager integration passes down

`home-manager.users.<name>` takes the guest user's Home Manager modules. The
system always imports termuxpp's Home Manager modules for that user and, like
NixOS's Home Manager module, hands down:

- `home.username` and `home.homeDirectory` from `user.name` and `user.home`;
- `nixpp.lifecycle.thorough` from `system.thoroughCheck`;
- `sops.defaultSopsFile` from the system's `sops.defaultSopsFile`.

`home-manager.extraSpecialArgs` reaches the Home Manager modules, and
`home-manager.sharedModules` adds Home Manager modules besides the user's. The
system's `pkgs` is used as is, so overlays belong on `pkgs`.

## Upgrade and setup settings

`nixpp.upgrade` is rendered to `/etc/nixpp/upgrade.json`, which `nixpp
upgrade` reads ([nixpp-cli.md](nixpp-cli.md)):

- `flake`: the flake to build `termuxppConfigurations.<host>.system` of; null
  writes no file;
- `host`: defaults to `networking.hostName`;
- `cache`: defaults to the user's Home Manager `nixpp.upgradeCache`, which
  also points the user's Nix at the cache (its credentials are the user's);
- `lease`: the settings of `--rworker`. Each field (`controller`,
  `controller_host_key`, `owner`, `key`, `profiles`, `ssh_inputs`) defaults
  from `nixpp.setup`, so a configuration usually sets only what differs, such
  as `lease.profiles`.

`nixpp.setup` holds the defaults of `nixpp setup` on a new install: user,
email, rworker controller and its host key, SSH-only inputs, worker profiles,
dotfiles repository and the signed cache (store, public keys, pin URL). When
set, the native prefix ships them as `etc/nixpp/setup.conf`, the lease
defaults from them and the user's `nixpp.cachePublicKeys` (the default of
`nixpp.upgradeCache.public_keys`) are its `cachePublicKeys`. These values are
usually private: keep them in a private input. For a bootstrap built outside
a guest system, `lib.nixppSetupConfig pkgs settings` renders the same file
for `scripts/build-aarch64-bootstrap.py --nixpp-setup-config`.

`system.thoroughCheck` (off by default) makes the controller run the
thorough runtime checks around a switch; a manifest without it gets the
plain checks.

## Optional Home Manager modules

- `nixpp.rworker`: the `rworker-nix` wrapper, nixpp's fallback worker backend
  when `upgrade.json` has no `lease` ([nix-builds.md](nix-builds.md)). Set
  `nixpp.rworker.package` to an rworker client built without an SSH control
  master.
- `nixpp.gestureCommand.enable`: a zsh widget that runs the triple-tap
  gesture's `command`. Configure the gesture as `action: send-keys`,
  `keys: CTRL SHIFT F12` and a `command`; local sessions run the command on an
  empty prompt.

termuxpp's own modules receive the flake's inputs, including `self`, as the
special argument `nixppInputs`. A configuration's `inputs` stay its own.

## Checks

```sh
nix build .#checks.x86_64-linux.nixpp-system
nix build .#checks.x86_64-linux.nixpp-sops
nix build .#checks.x86_64-linux.nixpp-guest
bash nix/home-manager/scripts/rworker-nix-test.sh
```

`nixpp-system` evaluates the modules and checks the closure and manifest.
`nixpp-sops` covers the sops integration with an ephemeral age key.
`nixpp-guest` evaluates a test phone (Home Manager integration, lifecycle,
registry, upgrade cache, `/etc` files, sops paths). Build on a build machine,
not on the phone.

## Upstream model

The design follows
[nix-on-droid](https://github.com/nix-community/nix-on-droid): Nix module
evaluation, a separate system path, a declarative `/etc`, a generation profile
and a child Home Manager activation. Its activation builder includes
proot-static and runtime-specific login programs, which do not fit the
droid-nix launcher. This implementation uses Nixpkgs `lib.evalModules` and the
public Home Manager API; it does not vendor upstream code or add a second guest
runtime.
