{
  config,
  lib,
  pkgs,
  ...
}:
let
  inherit (lib) mkOption types;
  cfg = config.nixpp.bootScripts;
  bootDir = ".config/termuxpp/boot";
  # Only what differs from the defaults goes into metadata.yaml.
  metadata = lib.filterAttrs (_: entry: entry != { }) (
    lib.mapAttrs (
      _: script: lib.optionalAttrs (script.environment != "termux") { inherit (script) environment; }
    ) cfg
  );
in
{
  imports = [ ./native-files.nix ];

  # Boot scripts of TermuxPP's Boot component: native scripts in
  # ~/.config/termuxpp/boot of the app's native home, with their settings in
  # metadata.yaml next to them. Each one's output goes to
  # ~/.local/state/termuxpp/boot/NAME.log; `tpp boot` lists and runs them.
  options.nixpp.boot.rootWait = mkOption {
    type = types.ints.unsigned;
    default = 0;
    example = 600;
    description = ''
      Seconds the boot scripts that need root (nixpp.adbTcpPort,
      nixpp.shizuku.startAtBoot) wait for `su` to work. 0 checks once: right
      for unrooted devices and for root that is there at boot. Set it where
      root comes late, from an exploit run by another boot script.
    '';
  };

  options.nixpp.bootScripts = mkOption {
    type = types.attrsOf (
      types.submodule (
        { name, config, ... }:
        {
          options = {
            text = mkOption {
              type = types.nullOr types.lines;
              default = null;
              description = "The script; it runs on the Android side, so no guest paths. Start it with a shebang.";
            };
            source = mkOption {
              type = types.path;
              description = "File with the script (set from `text` when that is given).";
            };
            environment = mkOption {
              type = types.enum [
                "termux"
                "android"
              ];
              default = "termux";
              description = ''
                `termux`: the TermuxPP prefix's environment, /system/bin after it on PATH.
                `android`: /system/bin and /system/xbin first, without the prefix's
                LD_PRELOAD and LD_LIBRARY_PATH (for su, exploits and Android's tools).
              '';
            };
          };
          config.source = lib.mkIf (config.text != null) (pkgs.writeText name config.text);
        }
      )
    );
    default = { };
    example = lib.literalExpression ''
      {
        "hello.sh" = {
          text = '''
            #!/system/bin/sh
            echo hello
          ''';
          environment = "android";
        };
      }
    '';
    description = "TermuxPP boot scripts, keyed by file name.";
  };

  config = lib.mkIf (cfg != { }) {
    nixpp.nativeFiles = lib.mkMerge [
      (lib.mapAttrs' (
        name: script: lib.nameValuePair "${bootDir}/${name}" { inherit (script) source; }
      ) cfg)
      (lib.mkIf (metadata != { }) {
        # YAML is a superset of JSON.
        "${bootDir}/metadata.yaml" = {
          source = pkgs.writeText "boot-metadata.yaml" (builtins.toJSON metadata);
          mode = "600";
        };
      })
    ];
  };
}
