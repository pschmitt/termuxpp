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

## Module layout

All Nix code lives under `nix/`:

| Path | Content |
| --- | --- |
| `nix/lib.nix` | `lib.nixppSystem` |
| `nix/system/` | The system modules: native prefix files, bootstrap tools, base packages, `/etc`, services, sops, the Home Manager integration and `/etc/nixpp/upgrade.json` (`nixpp.upgrade.*`) |
| `nix/home-manager/` | The Home Manager modules (`homeManagerModules.default`) |
| `nix/overlay/` | The runtime overlay (`overlays.default`): Neovim without LuaJIT's JIT, comma on the flake registry, iputils without capabilities |

Optional system modules are exported as `nixppModules.sshd` and
`nixppModules.adb-reverse-tunnel`; add them to `modules`.

## What the Home Manager integration passes down

`home-manager.users.<name>` takes the guest user's Home Manager modules. The
system always imports termuxpp's Home Manager modules for that user and, like
NixOS's Home Manager module, hands down:

- `home.username` and `home.homeDirectory` from `user.name` and `user.home`;
- `nixpp.lifecycle.thorough` from `system.thoroughCheck`;
- `sops.defaultSopsFile` from the system's `sops.defaultSopsFile`.

`home-manager.extraSpecialArgs` reaches the Home Manager modules. The system's
`pkgs` is used as is, so overlays belong on `pkgs`. `nixpp.upgrade.cache`
defaults to the user's `nixpp.upgradeCache`, whose `public_keys` default to
an empty list: set your cache's keys there.

termuxpp's own modules receive the flake's inputs, including `self`, as the
special argument `nixppInputs`. A configuration's `inputs` stay its own.

## Checks

```sh
nix build .#checks.x86_64-linux.nixpp-system
nix build .#checks.x86_64-linux.nixpp-sops
```

`nixpp-system` evaluates the modules and checks the closure and manifest.
`nixpp-sops` covers the sops integration with an ephemeral age key. Build on a
build machine, not on the phone.
