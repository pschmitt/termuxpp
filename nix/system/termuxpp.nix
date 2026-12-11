# What every TermuxPP guest system ships besides the user's configuration:
# TermuxPP's native (Android/Bionic) programs and prefix files, the seed's
# bootstrap tools, the base packages, /etc/zshenv, /etc/termuxpp-release and
# the `nixpp upgrade` settings (/etc/nixpp/upgrade.json).
{
  config,
  lib,
  nixppInputs,
  pkgs,
  ...
}:
let
  inherit (lib) mkOption types;
  cfg = config.nixpp.upgrade;
  inherit (config.nixpp) setup;
  home =
    if config.home-manager.configuration == null then
      null
    else
      config.home-manager.configuration.config;
  # TermuxPP's Android/AArch64 executables (runtime, seed, launcher, rbw).
  # Built on aarch64 Linux, where termuxpp links with nixpkgs' clang against
  # the NDK's Bionic sysroot: the whole guest system then builds on native ARM
  # builders, without x86_64 prerequisites.
  android = nixppInputs.self.lib.nixpp.packagesFor nixppInputs.nixpkgs.legacyPackages.aarch64-linux;
  seed = "${android.nixpp-runtime-termux-seed}/share/nixpp";
  rbw = "${android.rbw-termux}";
in
{
  options.nixpp.upgrade = {
    flake = mkOption {
      type = types.nullOr types.str;
      default = null;
      example = "github:owner/config/main";
      description = ''
        The flake `nixpp upgrade` builds `termuxppConfigurations.<host>.system`
        of. null writes no /etc/nixpp/upgrade.json.
      '';
    };
    host = mkOption {
      type = types.str;
      default = config.networking.hostName;
      defaultText = lib.literalExpression "config.networking.hostName";
      description = "The host's name in the flake's `termuxppConfigurations`.";
    };
    cache = mkOption {
      type = types.nullOr (types.attrsOf types.anything);
      default = if home == null then null else home.nixpp.upgradeCache;
      defaultText = lib.literalExpression "home-manager's nixpp.upgradeCache";
      description = ''
        Signed binary cache and pin reader of `nixpp upgrade`. Defaults to
        the user's Home Manager `nixpp.upgradeCache`, which also points the
        user's Nix at the cache: its credentials are the user's (sops
        templates of the Home Manager layer).
      '';
    };
    lease = mkOption {
      type = types.nullOr (
        types.submodule {
          options = {
            controller = mkOption {
              type = types.str;
              default = setup.controller;
              defaultText = lib.literalExpression "config.nixpp.setup.controller";
              description = "SSH destination of the rworker controller.";
            };
            controller_host_key = mkOption {
              type = types.str;
              default = setup.controllerHostKey;
              defaultText = lib.literalExpression "config.nixpp.setup.controllerHostKey";
              description = "The controller's pinned SSH host key line.";
            };
            owner = mkOption {
              type = types.str;
              default = "${setup.user}@${config.networking.hostName}";
              defaultText = lib.literalExpression ''"''${config.nixpp.setup.user}@''${config.networking.hostName}"'';
              description = "Owner the leased workers are recorded under.";
            };
            key = mkOption {
              type = types.str;
              default = "${config.user.home}/.ssh/id_ed25519";
              defaultText = lib.literalExpression ''"''${config.user.home}/.ssh/id_ed25519"'';
              description = "The phone's SSH key for the controller.";
            };
            profiles = mkOption {
              type = types.listOf types.str;
              default = setup.workerProfiles;
              defaultText = lib.literalExpression "config.nixpp.setup.workerProfiles";
              description = "Worker profiles to lease, in order of preference.";
            };
            ssh_inputs = mkOption {
              type = types.listOf types.str;
              default = setup.sshInputs;
              defaultText = lib.literalExpression "config.nixpp.setup.sshInputs";
              description = "Flake inputs only reachable over SSH, which the phone uploads.";
            };
          };
        }
      );
      default = if setup == null then null else { };
      defaultText = lib.literalExpression "derived from config.nixpp.setup when set";
      description = "Settings of `nixpp upgrade --rworker`, which leases a build worker.";
    };
  };

  options.nixpp.setup = mkOption {
    type = types.nullOr (
      types.submodule {
        options = {
          user = mkOption {
            type = types.str;
            description = "Default user name of `nixpp setup`.";
          };
          email = mkOption {
            type = types.nullOr types.str;
            default = null;
          };
          controller = mkOption {
            type = types.str;
            description = "SSH destination of the rworker controller.";
          };
          controllerHostKey = mkOption {
            type = types.str;
            description = "The controller's pinned SSH host key line.";
          };
          sshInputs = mkOption {
            type = types.listOf types.str;
            default = [ ];
          };
          workerProfiles = mkOption {
            type = types.listOf types.str;
            default = [ ];
          };
          dotfilesRepo = mkOption {
            type = types.nullOr types.str;
            default = null;
          };
          cacheStore = mkOption {
            type = types.str;
            description = "Binary cache store URL a new install substitutes from.";
          };
          cachePublicKeys = mkOption {
            type = types.listOf types.str;
            description = "Keys the guest trusts; also the user's `nixpp.cachePublicKeys`.";
          };
          cachePinUrl = mkOption {
            type = types.str;
            description = "URL of the host's pin in the cache.";
          };
        };
      }
    );
    default = null;
    description = ''
      The defaults of `nixpp setup` on a new install, shipped as the native
      prefix's etc/nixpp/setup.conf (../setup-config.nix). They usually hold
      private values. Also the defaults of `nixpp.upgrade.lease`.
    '';
  };

  config = {
    # The keys a new install trusts are the user's Nix's too.
    home-manager.sharedModules = lib.optional (setup != null) {
      nixpp.cachePublicKeys = lib.mkDefault setup.cachePublicKeys;
    };

    system = {
      stateVersion = lib.mkDefault "1";
      nativeNixpp = lib.mkDefault android.nixpp-runtime-termux;
      # Built like nativeNixpp, with the syscall stub at the address of the
      # host's runtime (system.launcherStub); the daemon only installs a
      # launcher that still runs when exec'd under the current one's filter.
      nativeLauncher = lib.mkDefault (
        android.nixpp-runtime-termux-seed.launcher.withStub config.system.launcherStub
      );
      # TermuxPP's own files in the native prefix. The seed must be the one
      # nativeNixpp was built with (its hash is compiled in).
      nativePrefix = [
        {
          path = "bin/rbw";
          source = "${rbw}/bin/rbw";
          mode = "0700";
        }
        {
          path = "bin/rbw-agent";
          source = "${rbw}/bin/rbw-agent";
          mode = "0700";
        }
        {
          path = "share/licenses/rbw/LICENSE";
          source = "${rbw}/share/licenses/rbw/LICENSE";
        }
        {
          path = "share/nixpp/launcher";
          source = "${seed}/launcher";
          mode = "0700";
        }
        {
          path = "share/nixpp/manifest.json";
          source = "${seed}/manifest.json";
        }
        {
          path = "share/nixpp/bootstrap-aarch64.zip";
          source = "${seed}/bootstrap-aarch64.zip";
        }
        {
          path = "bin/nixpp-setup";
          # Exactly the slim outer bootstrap's wrapper: the native prefix has
          # no bash, Android's shell runs it.
          source = "${pkgs.writeText "nixpp-setup" "#!/system/bin/sh\nexec nixpp setup \"$@\"\n"}";
          mode = "0700";
        }
      ]
      ++ lib.optional (setup != null) {
        path = "etc/nixpp/setup.conf";
        source = "${import ../setup-config.nix { inherit (pkgs) lib writeText; } setup}";
        mode = "0600";
      };
      # The seed's static tools, so their fixes reach installed runtimes.
      bootstrapTools = lib.mkDefault {
        inherit (android.nixpp-runtime-termux-seed) busybox nix;
      };
    };

    environment = {
      systemPackages = with pkgs; [
        bashInteractive
        coreutils
        (if home == null then pkgs.nix else home.nix.package)
        openssh
        cacert
      ];
      etc = {
        # The guest zsh reads /etc/zshenv before any user file; point it at
        # the Home Manager dotDir so no ~/.zshenv is needed.
        "zshenv" = lib.mkIf (home != null && home.programs.zsh.enable) {
          text = ''
            # Sessions started before the move still export ~/.config/zsh-nix.
            [[ "''${ZDOTDIR:-}" == "$HOME/.config/zsh-nix" ]] && unset ZDOTDIR
            export ZDOTDIR="''${ZDOTDIR:-${home.programs.zsh.dotDir}}"
          '';
        };
        "nixpp/upgrade.json" = lib.mkIf (cfg.flake != null) {
          text = builtins.toJSON (
            {
              inherit (cfg) flake host cache;
            }
            // lib.optionalAttrs (cfg.lease != null) { inherit (cfg) lease; }
            // lib.optionalAttrs (config.system.homeManagerBackupExtension != null) {
              inherit (config.system) homeManagerBackupExtension;
            }
          );
        };
        "termuxpp-release".text = ''
          ID=termuxpp
          RUNTIME=droid-nix
          XDG_RUNTIME_DIR_LAYOUT=run-user
          SYSTEM_STATE_VERSION=1
        '';
      };
    };
  };
}
