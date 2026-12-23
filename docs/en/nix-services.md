# Guest services and `svc`

Guest services are declared with `services.<name>.command` in a
[system configuration](nix-system.md) (`nix/system/services.nix`). Enabled
services start when a guest session opens. The `svc` command
(`nix/system/scripts/svc.sh`) lists their state, starts, stops or restarts one
service, and returns its most recent 200 log lines with `svc logs NAME`.
Service processes run under the guest user and are supervised with runit; the
native `nixpp` daemon runs the supervisor (`svc supervise`).

Optional ready-made services are exported as `nixppModules.sshd` (a Nix-managed
OpenSSH server in the guest, `nix/system/sshd.nix`) and
`nixppModules.adb-reverse-tunnel` (`nix/system/adb-reverse-tunnel.nix`). Add
them to `modules`.

SSH sessions do not pass the guest launcher, so the sshd service gives them
their environment itself: `PATH`, the Nix settings and `XDG_RUNTIME_DIR`
(`/run/user/<uid>`), also for commands such as `ssh HOST nixpp upgrade`.
`nixpp` sets `XDG_RUNTIME_DIR` to that directory when it is started without it.

## Generation handover

After a switch the supervisor starts the services, including sshd, from the new
generation. The previous service tree keeps running only while it still has SSH
sessions, and those sessions keep the old system: its `/etc`
(`authorized_keys` included) and `PATH`. A shared SSH client connection
(`ControlMaster`) counts as such a session and is reused by every new `ssh` to
the host, so close it with `ssh -O exit HOST` after a switch.

When activation publishes a new generation, the supervisor stops the old
listeners and starts the new services. A retiring supervisor keeps its own
control files and logs while old SSH sessions drain. Active service commands
address the replacement, and established sessions stay in their original
generation. Retired service logs are under
`/run/nixpp-runtime/service-state/retired.*/logs`. Explicitly stopped services
stay stopped. Keep a separate terminal open when testing a handoff.

## Restricting a service to Wi-Fi networks

`services.<name>.allowedSsids` restricts a service to exact Wi-Fi names. The
TermuxPP app writes the connected network to `network.json` in the runtime
directory (`/run/nixpp-runtime/network.json` in the guest) on every change and
at least once a minute. Android reveals the name in the background only with
location access "Allow all the time"; `tpp permissions grant ACCESS_BACKGROUND_LOCATION`
sets it. The guest supervisor starts the service on an allowed network and
stops it elsewhere. With no Wi-Fi, a withheld name or state older than five
minutes it stays down, and `svc list` shows that it is waiting for an allowed
network. `svc start` refuses to start it elsewhere; a manual `svc stop` is
kept.

`svc start --force SERVICE` starts it anyway, for example `sshd` on a phone's
hotspot. The app offers the same as *Force start* when a start fails for this
reason. It holds across other networks and ends when the service is stopped, an
allowed network is back or the phone restarts; then the restriction applies again.

TermuxPP's settings (Nix guest services) change a service at run time through
`service-state/settings.json`, whose keys replace the configured values:
`enabled` (start on boot), `wifiRestricted` (stop outside the allowed networks
and restart once back; services that are off or were stopped by hand stay off)
and `allowedSsids`. Start on boot and the Wi-Fi restriction are independent.
`svc show SERVICE` (or `svc --json show`) lists the state, PID, uptime,
listening ports, command and where each setting comes from; `svc --json list`
reports the same for every service. The ADB shell listener belongs to the app
and uses `nixpp.adbShell.allowedSsids` (Home Manager) instead.

Wi-Fi names identify places, so keep them in SOPS: `allowedSsidsFile` (and
`nixpp.adbShell.allowedSsidsFile`) read one name per line from a [secret](nix-secrets.md)
at run time instead, so the names never reach the Nix store. An unreadable file
allows no network for a service; the ADB property is then left unchanged. Set
the system-layer option in the system configuration and the Home Manager one
in the user's Home Manager configuration.

Test the gating with real runit:

```sh
nix shell nixpkgs#jq nixpkgs#runit nixpkgs#util-linux \
  -c bash nix/system/scripts/test-svc-network.sh
```
