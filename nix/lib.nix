# lib.nixppSystem: a TermuxPP guest system from a configuration's modules, as
# nixpkgs.lib.nixosSystem builds a NixOS one. `pkgs` is the guest's aarch64
# package set; `specialArgs` reach every module (pass the configuration's own
# `inputs` there). TermuxPP's own modules get this flake's inputs as
# `nixppInputs`.
{ nixppInputs }:
{
  pkgs,
  modules ? [ ],
  specialArgs ? { },
}:
import ./system/eval.nix {
  inherit nixppInputs pkgs specialArgs;
  modules = [ ./system/termuxpp.nix ] ++ modules;
}
