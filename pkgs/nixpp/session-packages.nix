# The packages of the pinned session manifest (session-manifest.nix) that
# come from cache.nixos.org, in manifest order; guest nixpp, which the seed
# carries, follows them there. `nixpp archive export` copies these into an
# offline archive (flake output `lib.nixppSessionPackages`).
{ inputs }:
let
  guest = import inputs.nixpkgs { system = "aarch64-linux"; };
  nix = guest.nixVersions.nix_2_35;
  shell = guest.bashInteractive;
in
{
  inherit guest nix shell;
  packages = [
    shell
    guest.zsh
    guest.coreutils
    guest.findutils
    guest.gnugrep
    guest.gnused
    guest.gawk
    guest.less
    guest.gitMinimal
    guest.openssh
    # nixpp setup runs OpenSSH and curl here: the native prefix has neither.
    guest.curl
    guest.python3
    guest.ncurses
    guest.cacert
    nix
  ];
}
