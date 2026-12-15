{
  config,
  lib,
  ...
}:
let
  cfg = config.nixpp.shizuku;
in
{
  imports = [ ./boot.nix ];

  options.nixpp.shizuku.startAtBoot = lib.mkEnableOption ''
    a TermuxPP boot script that starts the Shizuku server with root after
    boot (waiting for root as long as nixpp.boot.rootWait says). TermuxPP uses Shizuku for
    self-updates and permission grants. Without root the script only logs
    that; Shizuku's own "start on boot" (wireless debugging) covers that case
  '';

  config = lib.mkIf cfg.startAtBoot {
    nixpp.bootScripts."shizuku.sh" = {
      environment = "android";
      text = ''
        #!/system/bin/sh
        WAIT_FOR_ROOT_SECONDS=${toString config.nixpp.boot.rootWait}
        ${builtins.readFile ./scripts/wait-for-root.sh}
        package=moe.shizuku.privileged.api
        apk=$(pm path "$package" 2>/dev/null | sed -n 's/^package://p' | head -n 1)
        if [ -z "$apk" ]
        then
          echo "Shizuku ($package) is not installed."
          exit 0
        fi
        wait_for_root || exit 1
        if su -c 'pidof shizuku_server' >/dev/null 2>&1
        then
          echo "Shizuku already runs."
          exit 0
        fi
        case "$(getprop ro.product.cpu.abi)" in
          arm64*) abi=arm64 ;;
          armeabi*) abi=arm ;;
          x86_64) abi=x86_64 ;;
          *) abi=x86 ;;
        esac
        # The starter Shizuku documents for adb and root: it starts shizuku_server and exits.
        starter="''${apk%/*}/lib/$abi/libshizuku.so"
        su -c "$starter"
        status=$?
        sleep 2
        if su -c 'pidof shizuku_server' >/dev/null 2>&1
        then
          echo "Shizuku runs."
        else
          echo "Shizuku did not start ($starter exited $status)." >&2
          exit 1
        fi
      '';
    };
  };
}
