# A triple tap that runs a shell command: with `gestures.tap.triple` set to
# `action: send-keys`, `keys: CTRL SHIFT F12` and a `command`, the app sends
# Ctrl+Shift+F12 and this zsh widget runs the gesture's `command` on an empty
# prompt (local sessions only; SSH sessions get the keys).
{
  config,
  lib,
  pkgs,
  ...
}:
let
  readTripleTapCommand =
    pkgs.writers.writePython3 "termuxpp-triple-tap-command"
      {
        libraries = [ pkgs.python3Packages.pyyaml ];
      }
      ''
        import sys

        import yaml

        with open(sys.argv[1], encoding="utf-8") as source:
            config = yaml.safe_load(source) or {}
        triple = config.get("gestures", {}).get("tap", {}).get("triple", {})
        if str(triple.get("action", "")).casefold() == "send-keys":
            sys.stdout.write(str(triple.get("command", "")))
      '';
in
{
  options.nixpp.gestureCommand.enable = lib.mkEnableOption "the zsh widget that runs the triple-tap gesture's `command`";

  config = lib.mkIf config.nixpp.gestureCommand.enable {
    programs.zsh.initContent = lib.mkOrder 1500 ''
      if [[ -z ''${SSH_CONNECTION:-} ]]
      then
        function _termuxpp_triple_tap_command() {
          [[ -z "$BUFFER" ]] || return 0
          local properties="${config.xdg.configHome}/termuxpp/config.yaml"
          [[ -r "$properties" ]] || return 0
          local command
          command=$(${readTripleTapCommand} "$properties") || return 0
          [[ -n "$command" ]] || return 0
          BUFFER=$command
          zle accept-line
        }
        zle -N _termuxpp_triple_tap_command
        bindkey -M emacs $'\e[24;6~' _termuxpp_triple_tap_command
        bindkey -M viins $'\e[24;6~' _termuxpp_triple_tap_command
      fi
    '';
  };
}
