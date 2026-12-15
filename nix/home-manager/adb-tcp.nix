{
  config,
  lib,
  ...
}:
let
  cfg = config.nixpp.adbTcpPort;
in
{
  imports = [ ./boot.nix ];

  options.nixpp.adbTcpPort = lib.mkOption {
    type = lib.types.nullOr lib.types.port;
    default = null;
    example = 5555;
    description = ''
      TCP port for adbd (ADB over the network) that a TermuxPP boot script
      opens at every boot through root. Null leaves ADB over the network alone.
    '';
  };

  config = lib.mkIf (cfg != null) {
    # Android forgets the adbd TCP port on reboot; reopen it (needs root,
    # which may only come a while after boot: nixpp.boot.rootWait).
    nixpp.bootScripts."adb-tcp-port.sh" = {
      environment = "android";
      text = ''
        #!/system/bin/sh
        WAIT_FOR_ROOT_SECONDS=${toString config.nixpp.boot.rootWait}
        ${builtins.readFile ./scripts/wait-for-root.sh}
        wait_for_root || exit 1
        port=${toString cfg}
        if [ "$(getprop service.adb.tcp.port)" = "$port" ] && [ "$(getprop init.svc.adbd)" = running ]
        then
          echo "adbd already listens on TCP port $port."
          exit 0
        fi
        # adbd reads the port when it starts; USB ADB reconnects after the restart.
        su -c "setprop service.adb.tcp.port $port && stop adbd && start adbd" || exit
        sleep 2
        echo "adbd: $(getprop init.svc.adbd), TCP port $(getprop service.adb.tcp.port)"
      '';
    };
  };
}
