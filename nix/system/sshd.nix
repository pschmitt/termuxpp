{
  config,
  lib,
  pkgs,
  ...
}:
let
  home = config.home-manager.configuration.config;
  certificate = "${pkgs.cacert}/etc/ssl/certs/ca-bundle.crt";
  keyNames = [
    "ssh/host_keys/ed25519/privkey"
    "ssh/host_keys/rsa/privkey"
  ];
  hostKey =
    name: lib.replaceStrings [ "%r" ] [ config.nixpp.sops.runtimeDir ] config.sops.secrets.${name}.path;
  sessionEnvironment = lib.concatStringsSep " " [
    "PATH=${config.user.home}/.nix-profile/bin:/run/current-system/sw/bin:/bin:/usr/bin"
    "NIXPP_RUNTIME=/run/nixpp-runtime"
    "NIX_CONF_DIR=${home.xdg.configHome}/nix"
    "NIX_SSL_CERT_FILE=${certificate}"
    "SSL_CERT_FILE=${certificate}"
  ];
in
{
  options.nixpp.sshd.extraAuthorizedKeys = lib.mkOption {
    type = lib.types.listOf lib.types.str;
    default = [ ];
    example = [ ''command="/bin/true",restrict ssh-ed25519 AAAA...'' ];
    description = ''
      Further authorized_keys lines for the guest user, after the main
      user's keys. Restrict service keys with a forced command.
    '';
  };

  config = {
    sops = {
      age.sshKeyPaths = home.sops.age.sshKeyPaths;
      secrets = lib.genAttrs keyNames (_: { });
    };

    # The environment of SSH sessions, which do not pass the launcher. Only the
    # phone knows the uid in the runtime directory's path, and sshd takes one
    # SetEnv, so all of it is given here rather than in sshd_config.
    services.sshd.command = [
      (toString (
        pkgs.writeShellScript "nixpp-sshd" ''
          exec ${pkgs.openssh}/bin/sshd -D -e -f /etc/ssh/sshd_config \
            -o "SetEnv=${sessionEnvironment} XDG_RUNTIME_DIR=/run/user/$(${pkgs.coreutils}/bin/id -u)"
        ''
      ))
    ];

    environment.etc = {
      "ssh/sshd_config".text = ''
        Port 2222
        ${lib.concatMapStringsSep "\n" (name: "HostKey ${hostKey name}") keyNames}
        PidFile /tmp/sshd.pid
        AuthenticationMethods publickey
        PasswordAuthentication no
        KbdInteractiveAuthentication no
        PermitRootLogin no
        UsePAM no
        AllowUsers ${config.user.name}
        AuthorizedKeysFile /etc/ssh/authorized_keys %h/.ssh/authorized_keys
        Subsystem sftp internal-sftp
      '';
      "ssh/authorized_keys".text = lib.concatLines (
        builtins.filter (key: key != "") home.mainUser.authorizedKeys
        ++ config.nixpp.sshd.extraAuthorizedKeys
      );
    };
  };
}
