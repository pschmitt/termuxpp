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
      type = types.nullOr (types.attrsOf types.anything);
      default = null;
      description = "Settings of `nixpp upgrade --rworker`, which leases a build worker.";
    };
  };

  config = {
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
      ];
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
