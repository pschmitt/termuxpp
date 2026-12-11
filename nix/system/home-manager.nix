# Home Manager inside the guest system, the nixpp counterpart of Home
# Manager's NixOS module: `home-manager.users.<name>` holds the user's Home
# Manager modules and the system evaluates them with its own pkgs (as
# `useGlobalPkgs` does), so the HM generation belongs to this system
# generation. A guest has a single user, `user.name`.
#
# The system hands its facts down, as the NixOS module does: the user's name
# and home, the runtime check level and the system's sops file. TermuxPP's own
# Home Manager modules (../home-manager) are always imported.
{
  config,
  nixppInputs,
  lib,
  pkgs,
  ...
}:
let
  cfg = config.home-manager;
in
{
  options.home-manager = {
    users = lib.mkOption {
      type = lib.types.attrsOf lib.types.deferredModule;
      default = { };
      description = "Home Manager configuration of the guest user, keyed by `user.name`.";
    };
    sharedModules = lib.mkOption {
      type = lib.types.listOf lib.types.deferredModule;
      default = [ ];
      description = "Home Manager modules imported for the guest user besides `users.<name>`.";
    };
    extraSpecialArgs = lib.mkOption {
      type = lib.types.attrs;
      default = { };
      description = "Extra `specialArgs` passed to Home Manager.";
    };
  };

  config = lib.mkIf (cfg.users != { }) {
    assertions = [
      {
        assertion = builtins.attrNames cfg.users == [ config.user.name ];
        message = "home-manager.users can only configure the guest user ${config.user.name}.";
      }
    ];
    home-manager.configuration = nixppInputs.home-manager.lib.homeManagerConfiguration {
      inherit pkgs;
      extraSpecialArgs = cfg.extraSpecialArgs // {
        inherit nixppInputs;
      };
      modules = [
        ../home-manager
        {
          home = {
            username = config.user.name;
            homeDirectory = config.user.home;
          };
          nixpp.lifecycle.thorough = lib.mkDefault config.system.thoroughCheck;
          sops.defaultSopsFile = lib.mkIf (config.sops.defaultSopsFile != null) (
            lib.mkDefault config.sops.defaultSopsFile
          );
        }
        cfg.users.${config.user.name}
      ]
      ++ cfg.sharedModules;
    };
  };
}
