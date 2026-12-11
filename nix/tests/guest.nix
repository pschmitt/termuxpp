# Generic properties of a TermuxPP guest built from termuxpp's own modules:
# `nix build .#checks.x86_64-linux.nixpp-guest`.
#
# Two synthetic phones are evaluated (the guest is aarch64, nothing of it is
# built) and the properties that come from termuxpp's modules, not from any
# configuration's own choices, are asserted at evaluation time: the Home
# Manager integration, the lifecycle checks, the flake registry, the upgrade
# cache wrapper, the sops layers and the files of the system's /etc. The
# returned derivation is a trivial one for the host's `pkgs`.
{ pkgs, nixppInputs }:
let
  guestPkgs = import nixppInputs.nixpkgs {
    system = "aarch64-linux";
    overlays = [ (import ../overlay) ];
  };
  inherit (guestPkgs) lib;
  nixppSystem = import ../lib.nix { inherit nixppInputs; };

  cache = {
    store = "s3://example-cache?endpoint=cache.example.org";
    pin_reader = "https://pins.example.org/phone";
    credentials_file = "/home/guest/.config/aws/credentials";
    public_keys = [ "example-cache-1:AAAA" ];
  };
  lease = {
    controller = "controller.example.org";
    controller_host_key = "controller.example.org ssh-ed25519 AAAA";
    owner = "guest@phone";
    key = "/home/guest/.ssh/id_ed25519";
    profiles = [ "example" ];
    ssh_inputs = [ ];
  };
  upgradeFlake = "github:example/config";

  # sops without secrets of the fixture: the file is never decrypted here.
  sopsFile = guestPkgs.writeText "guest-fixture-secrets.yaml" "token: synthetic\n";

  # The full phone: upgrade settings, cache with credentials, zsh, lifecycle
  # checks and sops in both layers.
  phone = nixppSystem {
    pkgs = guestPkgs;
    modules = [
      {
        networking.hostName = "phone";
        user = {
          name = "guest";
          home = "/home/guest";
        };
        system.thoroughCheck = true;
        nixpp.upgrade = {
          flake = upgradeFlake;
          inherit lease;
        };
        sops = {
          defaultSopsFile = sopsFile;
          age.keyFile = "/nonexistent/key.txt";
          secrets.system_token = { };
        };
        home-manager.users.guest = {
          home = {
            stateVersion = "26.05";
            enableNixpkgsReleaseCheck = false;
          };
          programs.zsh.enable = true;
          nixpp = {
            lifecycle.enable = true;
            upgradeCache = cache;
          };
          sops = {
            age.keyFile = "/nonexistent/key.txt";
            secrets.hm_token = { };
          };
        };
      }
    ];
  };

  # The smallest phone: nothing optional enabled, no cache, no upgrade flake.
  bare = nixppSystem {
    pkgs = guestPkgs;
    modules = [
      {
        networking.hostName = "bare";
        user = {
          name = "guest";
          home = "/home/guest";
        };
        home-manager.users.guest =
          { pkgs, ... }:
          {
            home = {
              stateVersion = "26.05";
              enableNixpkgsReleaseCheck = false;
            };
            nix.package = pkgs.nix;
          };
      }
    ];
  };

  home = phone.config.home-manager.configuration;
  c = home.config;
  system = phone.config;
  etc = system.environment.etc;
  bareHome = bare.config.home-manager.configuration.config;
  bareEtc = bare.config.environment.etc;
  upgradeJson = builtins.fromJSON etc."nixpp/upgrade.json".text;
  nixPackage = c.nix.package;
  hasFlag = flag: builtins.elem flag;

  assertions =
    # Home Manager integration: the user, the home and the check level come
    # from the system.
    assert c.home.username == system.user.name && c.home.homeDirectory == system.user.home;
    assert c.home.username == "guest" && c.home.homeDirectory == "/home/guest";
    assert c.nixpp.lifecycle.thorough == system.system.thoroughCheck && c.nixpp.lifecycle.thorough;
    assert !bareHome.nixpp.lifecycle.thorough;
    assert c.sops.defaultSopsFile == sopsFile;
    # Packages are the guest's: aarch64 only.
    assert c.programs.zsh.package.stdenv.hostPlatform.system == "aarch64-linux";
    assert builtins.all (p: p.stdenv.hostPlatform.system == "aarch64-linux") c.home.packages;
    # Lifecycle checks run around the activation, in the right order.
    assert hasFlag "writeBoundary" c.home.activation.androidPreflight.before;
    assert hasFlag "linkGeneration" c.home.activation.androidAcceptance.after;
    assert hasFlag "onFilesChange" c.home.activation.androidAcceptance.after;
    assert hasFlag "installPackages" c.home.activation.androidAcceptance.after;
    assert !(bareHome.home.activation ? androidPreflight);
    assert !(bareHome.home.activation ? androidAcceptance);
    # The Nixpkgs registry and the guest's flake registry file.
    assert builtins.match "file:///nix/store/.*" c.nix.settings.flake-registry != null;
    assert c.nix.registry.nixpkgs.to.type == "path";
    assert
      c.nix.registry.termuxPkgs.to == {
        type = "path";
        path = toString nixppInputs.self.outPath;
      };
    assert c.nix.nixPath == [ "nixpkgs=${c.nix.registry.nixpkgs.to.path}" ];
    # Overlay: iputils without capabilities, which the guest cannot set.
    assert hasFlag "-DUSE_CAP=false" guestPkgs.iputils.mesonFlags;
    # The launcher's handler runs on its own stack: no program needs the old
    # signal-stack preload any more.
    assert builtins.all (name: !(guestPkgs.${name} ? nixppSignalStackPrograms)) [
      "bat"
      "eza"
      "fd"
      "ripgrep"
      "rbw"
      "zoxide"
    ];
    # The upgrade cache points the guest's Nix at the cache and wraps it with
    # the credentials file; without a cache Nix is left alone.
    assert c.nixpp.upgradeCache == cache;
    assert c.nix.settings.extra-substituters == [ cache.store ];
    assert c.nix.settings.extra-trusted-public-keys == cache.public_keys;
    assert nixPackage != guestPkgs.nix && nixPackage.name == guestPkgs.nix.name;
    assert lib.hasInfix
      "--set-default AWS_SHARED_CREDENTIALS_FILE ${lib.escapeShellArg cache.credentials_file}"
      nixPackage.drvAttrs.buildCommand;
    assert hasFlag nixPackage system.environment.systemPackages;
    assert bareHome.nixpp.upgradeCache == null;
    assert bareHome.nix.package == bare.pkgs.nix;
    assert !(bareHome.nix.settings ? extra-substituters);
    assert hasFlag bareHome.nix.package bare.config.environment.systemPackages;
    # The system's files: /etc/zshenv follows Home Manager's zsh dotDir and
    # only exists with zsh enabled.
    assert lib.hasInfix ''export ZDOTDIR="''${ZDOTDIR:-${c.programs.zsh.dotDir}}"'' etc.zshenv.text;
    assert !(bareEtc ? zshenv);
    assert !(c.home.file.".zshenv".enable or false);
    # /etc/nixpp/upgrade.json: flake, host, cache and lease, from the options.
    assert upgradeJson.flake == upgradeFlake && upgradeJson.host == "phone";
    assert upgradeJson.cache == cache;
    assert upgradeJson.lease == lease;
    assert !(bareEtc ? "nixpp/upgrade.json");
    assert lib.hasInfix "ID=termuxpp" etc.termuxpp-release.text;
    # Sops: both layers, each with its own mount point and symlink.
    assert c.home.activation ? sops-nix;
    assert c.sops.defaultSecretsMountPoint == "%r/secrets.d";
    assert system.sops.defaultSecretsMountPoint == "/run/secrets.d";
    assert system.sops.defaultSymlinkPath == "/run/secrets";
    assert system.system.build.secretsActivation != null;
    assert bare.config.system.build.secretsActivation == null;
    assert !(bareHome.home.activation ? sops-nix);
    true;
in
assert assertions;
pkgs.runCommand "nixpp-guest-tests" { } "touch $out"
