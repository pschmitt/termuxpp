# TermuxPP's Home Manager modules for the guest user: the Android bridge, the
# app's settings, the runtime checks run around activation, the guest's
# Nixpkgs registry and the helpers (su, self-update, timers, ...). The guest
# system's Home Manager integration (../system/home-manager.nix) imports them
# for the guest user; most are inert until enabled.
{
  imports = [
    ./adb-shell.nix
    ./adb-tcp.nix
    ./boot.nix
    ./bridge.nix
    ./cache.nix
    ./gesture-command.nix
    ./lifecycle.nix
    ./native-files.nix
    ./native-services.nix
    ./operations.nix
    ./package-set.nix
    ./permissions.nix
    ./properties.nix
    ./rworker.nix
    ./self-update.nix
    ./shizuku.nix
    ./sops.nix
    ./su.nix
    ./timers.nix
  ];
}
