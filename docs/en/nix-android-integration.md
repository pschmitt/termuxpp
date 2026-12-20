# Android integration of the guest

The guest reaches Android through one channel: the TermuxPP app's am socket.
The guest's `termux-am` runs with the app's identity, so Termux:API commands
(`termux-battery-status`, `termux-toast`, ...), `xdg-open` and `notify-send`
are plain intents to the app's own receivers. `android-bridge
ping|status|battery-status|toast` (`nix/home-manager/bridge.nix`) wraps
Termux:API. Native commands (`rish`, `nixpp enter --outer`) use the daemon's
`outer.sock` instead. See [architecture](nix-architecture.md) for the layers.

## Desktop command compatibility

`notify-send` posts through TermuxPP's Android integration. It accepts a
summary and optional body, app name, urgency, expiry, category, icon name or
image file, notification IDs for replacement, actions (`-A [NAME=]TEXT`, up to
three buttons) and `-w`.

```sh
notify-send -a backup -u low -i info "Backup complete"
notify-send -t 2500 "Build complete" "Tap to dismiss sooner"
id=$(notify-send -p -t 0 "Syncing")
notify-send -r "$id" -t 4000 "Sync complete"
choice=$(notify-send -A yes=Deploy -A no=Cancel "Deploy now?")
```

Expiry is in milliseconds. Use `-t 0` to keep a notification until dismissed.
Expiring notifications show an Android countdown. Critical notifications stay
until dismissed, even with an explicit timeout. Home Manager exposes the other
defaults as `programs.notify-send.android.timeout` with `low = 4000` and
`normal = 7000`.

Android uses its own notification settings for sound and display;
`-h string:sound-name:NAME` asks for the default sound, `silent` (or
`-h boolean:suppress-sound:true`) for none, and `-h int:value:N` shows a
progress bar. The app-name option adds a label. Named icons use the app's
Android icons, including freedesktop's `dialog-*` and kitty's names (`warn`,
`question`, `file-manager`, `system-monitor`, `text-editor`). Image paths use
bitmap formats Android can decode.

Like libnotify's, `notify-send` with actions or `-w` waits until a button is
pressed, the notification is tapped or it closes (dismissed or expired). It
prints the name of the chosen action; an action named `default` is the tap on
the notification. The buttons run in the guest, as with
`tpp notification send --action-context guest`.

`xdg-open URL` opens a link in the default Android app. `xdg-open PATH` opens
a readable file using TermuxPP's Android content provider. Use
`termuxpp-reload-settings` after editing properties or styling files.

## Shizuku shell

Run `rish` or `rish -c 'id -u'` from an interactive TermuxPP terminal. The
wrapper enters the native Android environment and extracts the matching
launcher and read-only DEX from the installed Shizuku APK. Start Shizuku and
grant TermuxPP access when prompted. A supervised TermuxPP terminal or an SSH
connection with a PTY can run an interactive Shizuku shell. Update the
Shizuku app through Android. The next `rish` invocation reads the new APK and
caches its matching assets automatically.

## Permissions

`tpp permissions` (or `tpp permissions list`) lists every runtime permission
TermuxPP requests and the special access Android grants on separate pages:
overlay, all-files, install apps, exact alarms, usage access, system settings,
unrestricted battery, and `processes`, the child process limit ("Disable child
process restrictions") that otherwise kills the nixpp controller.
`tpp permissions grant NAME...` grants only those permissions; `tpp
permissions grant --all` grants every missing permission. It asks Shizuku
first: when Shizuku runs and TermuxPP is not yet authorized, Shizuku shows its
dialog; once allowed, `rish` grants everything else without any confirmation.
When Shizuku is missing, not running or denied, the script says so and Android
shows its permission prompts and then each settings page in turn instead.
`list` shows the Shizuku state first and reads what the app reports in
`/run/nixpp-runtime/permissions.json` (a `shizuku` field, and the grants) when
`rish` is unavailable. Only the app's own Android user counts, so a work
profile does not show up twice. Home Manager side: `nix/home-manager/permissions.nix`.

Use `tpp permissions grant notification-access` to enable the notification
listener. Shizuku can grant access directly. Without it, TermuxPP opens the
Android notification access settings. The human-readable list sorts by
permission name and shows the corresponding Android identifier.

## Updating the app

`tpp update` updates the TermuxPP app with the same updater as Settings >
About: same release source, checksum and signature checks. `tpp update check`
only checks (exit status 10 when an update is available), `status` shows the
last state and `cancel` stops a running check or download. With Shizuku the
install needs no confirmation; without it, Android asks. Installing replaces
the app and ends its processes, so the shell that runs the command may close;
the app records its version and the updater state in
`/run/nixpp-runtime/update-status.json`. See also [self-update](self-update.md).

## Native shell and shared storage

From a fresh TermuxPP app terminal, run `nixpp enter --outer` for a native
shell, or `nixpp enter --outer -- /system/bin/id` for a single command.

SSH and tmux sessions use the native controller's same-UID socket at
`/run/nixpp-runtime/outer.sock`. Update both guest and native nixpp to use it.
Interactive commands get a native PTY. Commands without a PTY keep separate
stdin, stdout and stderr:

```sh
ssh -t phone 'nixpp enter --outer'
ssh -t phone 'rish'
ssh phone 'nixpp enter --outer -- /system/bin/id -u'
```

Run `termux-setup-storage` there to request Android storage access. After
granting access, run it again to create `~/storage/shared`,
`~/storage/downloads` and the other media shortcuts inside the guest. The
shortcuts also work from SSH and tmux once Android grants access. Existing
paths are preserved.

## Tasker execution

The TermuxPP Tasker plug-in remains a native Android entry point; selecting a
nixpp login does not automatically move existing Tasker scripts into the
guest. Keep a native launcher in `~/.config/termuxpp/tasker/`, the plug-in's
allowlisted script directory, and explicitly enter the managed guest:

```sh
#!/system/bin/sh
exec /system/bin/sh "$HOME/.local/share/termuxpp-nix/login.sh" -lc \
  'exec "$HOME/.local/bin/my-job"'
```

Here the outer `HOME` is the native home; the quoted job uses the guest home.
Select the launcher's filename in the plug-in, run in background mode, enable
wait-for-result, and use an absolute native working directory. Check `%result`
for the command exit status; `%stdout` and `%stderr` carry its output. Keep the
arguments field in the plug-in bundle even when it is null. A guest job should
use `exec` or propagate failures explicitly rather than hide them behind a
successful final command. The plug-in rejects an executable outside its
allowlisted directory without `allow-external-apps`. This does not qualify
unattended maintenance, vault authentication, Android background lifetime or
arbitrary native helpers inside the guest. See also
[integrations](integrations.md#tasker-and-locale).
