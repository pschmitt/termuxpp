{ source }:
let
  legacy = import source { system = "aarch64-linux"; };
  flake = (builtins.getFlake (toString source)).legacyPackages.aarch64-linux;
  check =
    pkgs:
    {
      rsync = pkgs.rsync.drvPath;
      neovim = pkgs.neovim-unwrapped.drvPath;
      nixos-rebuild-ng = pkgs.nixos-rebuild-ng.drvPath;
    };
in
{
  legacy = check legacy;
  flake = check flake;
}
