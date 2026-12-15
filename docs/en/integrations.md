---
page_ref: /docs/apps/termux/integrations.html
---

# Built-in integrations

The TermuxPP APK includes **API, Tasker, Boot, Styling, and Widget**.
Open **Settings → Integrations** for their available controls and diagnostics.

## API

API receivers and services run in TermuxPP. Shell commands such as
`tpp battery` use the TermuxPP build of the API command-line tools,
provided by the nixpp guest. See [Android helpers](aarch64-bootstrap.md#android-helpers).
Grant the Android permissions required by the commands you use. Expiring
shell notifications display a countdown in the Android notification shade.
Critical notifications stay visible until dismissed.

## Tasker and Locale

In Tasker, add a plug-in action and select the TermuxPP entry provided by the
main APK. Grant Tasker the `com.termux.permission.RUN_COMMAND` permission in
Android settings. The built-in plug-in keeps the Termux Tasker/Locale intent
protocol and uses TermuxPP's properties, including the managed guest's
properties when available.

Put scripts in `~/.config/termuxpp/tasker/`. Relative names also resolve in
`~/.config/termux/tasker/` and `~/.termux/tasker/`, in that order. Commands
outside these directories require `allow-external-apps=true`. Keep this
disabled unless an automation needs it. The plug-in can return command output
and exit status. Its **Kill TermuxPP** action stops shells and the app, with an
optional relaunch.

With the Nix guest, a relative name is looked up in the guest's
`~/.config/termuxpp/tasker/` (and its legacy directories) first. A script found
there runs inside the guest through `nixpp login`, with the guest's login
environment: its `PATH`, `HOME` and Nix profile, so `git`, `tpp`, `svc` and the
rest of your tools work without wrappers or exported variables. Arguments, stdin
and the returned output work as for native scripts; a working directory is a
guest path. The plug-in's edit screen shows "Runs in the Nix guest" for such a
script and suggests the guest's script names. Scripts that Home Manager links
into `/nix/store` are found too. Native scripts keep running in the native app
shell, which sets `PREFIX`, `HOME`, `PATH` and `TMPDIR` for the native prefix.

```sh
mkdir -p ~/.config/termuxpp/tasker
printf '#!/usr/bin/env bash\ngit -C ~/notes pull --quiet && echo "notes updated"\n' \
  > ~/.config/termuxpp/tasker/pull-notes
```

In Tasker, set the executable to `pull-notes`.

## Intent scripts

Other apps can run scripts in TermuxPP with a broadcast, without Tasker: for
example Home Assistant's companion app with `command_broadcast_intent`. Put the
scripts in `~/.config/termuxpp/intents/`. A broadcast names one script:

- With the action `dev.pschmitt.termux.INTENT`, the string extra `tpp_script`
  names it. This works with a package-only broadcast.
- A broadcast sent to the receiver's class,
  `com.termux.app.intents.IntentScriptReceiver`, may carry any action; the
  action is then the script's name.

Names are letters, digits, `.`, `_` and `-`, at most 128 characters, and do not
start with a dot, so they cannot leave the directory.

Nothing runs until one of these is configured:

- **A token.** Put a random string in `~/.config/termuxpp/intents.token` (the
  first line counts) and send it as the extra `tpp_token`. Keep this file out
  of the Nix store: with Home Manager, link it to a secret (sops-nix or agenix)
  rather than writing it with `home.file.*.text`.
- **Allowed packages.** **Apps that may run intent scripts** in **Settings →
  Properties → Integrations** (`integrations.intents.allowed-packages` in
  `config.yaml`, `intents-allowed-packages` in `termuxpp.properties`) lists
  package names, comma-separated. Such a sender needs no token. Android only
  tells the receiver who sent a broadcast from Android 14 on, and only when the
  sender opted in with `BroadcastOptions.setShareIdentityEnabled(true)`
  ([`BroadcastReceiver.getSentFromPackage`](https://developer.android.com/reference/android/content/BroadcastReceiver#getSentFromPackage())).
  Most apps, `adb shell am broadcast` and Home Assistant's companion app (as of
  December 2026) do not, so they need the token.

A refused broadcast is logged (without the token) and runs nothing. An allowed
one runs the script in the background, without a terminal, for at most ten
minutes:

- With the Nix guest ready, a script in the guest's
  `~/.config/termuxpp/intents/` runs inside the guest through `nixpp login`,
  with the guest's login environment. Home Manager links into `/nix/store`
  work. Otherwise the native directory is used and the script runs in the
  native app shell.
- The extras that are strings, numbers, booleans or characters (except
  `tpp_token` and `tpp_script`) are in `TPP_INTENT_EXTRA_<KEY>`, the key in
  upper case with other characters replaced by `_`, and as one JSON object on
  stdin, where numbers and booleans keep their type.
- `TPP_INTENT_NAME` is the script's name, `TPP_INTENT_ACTION` the action and
  `TPP_INTENT_SENDER` the sender's package, empty when it is unknown.

A failure shows up like a failed Tasker command: in the app log and as an error
notification.

```sh
mkdir -p ~/.config/termuxpp/intents
head -c 32 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' > ~/.config/termuxpp/intents.token
printf '#!/usr/bin/env bash\ntpp toast "$TPP_INTENT_EXTRA_MESSAGE"\n' \
  > ~/.config/termuxpp/intents/toast
chmod +x ~/.config/termuxpp/intents/toast
# Test from a computer:
adb shell am broadcast -a dev.pschmitt.termux.INTENT -p dev.pschmitt.termux \
  --es tpp_script toast --es tpp_token TOKEN --es message hello
```

A Home Assistant script that calls it through the companion app:

```yaml
sequence:
  - action: notify.mobile_app_phone
    data:
      message: command_broadcast_intent
      data:
        intent_package_name: dev.pschmitt.termux
        intent_action: dev.pschmitt.termux.INTENT
        intent_extras: "tpp_script:toast:String,tpp_token:TOKEN:String,message:hello:String"
```

`!secret` cannot be part of a string, so keep the token out of a shared
configuration by moving the whole `intent_extras` value into `secrets.yaml`,
or by building it in a template from a helper or secret-backed sensor. The
companion app splits `intent_extras` at `,` and `:`. A value without a type
that is all digits becomes an integer, and `true`/`false` a boolean; give
`:String` to keep text. Pass values that contain `:` or `,` (URLs) URL-encoded
with the type `:urlencoded`.

## Boot, Styling, and Widget

| Integration | Where to use it |
| --- | --- |
| **Boot** | Open **Settings → Services → Run at boot** to see the scripts Android will schedule. Tap the info icon for setup and an example. Put scripts in the native TermuxPP home's `~/.config/termuxpp/boot/`. TermuxPP schedules them in filename order. For duplicate names, that directory takes precedence over `~/.config/termux/boot/` and `~/.termux/boot/`. See [Boot scripts](#boot-scripts) for logs, `metadata.yaml` and `tpp boot`. |
| **Styling** | Open **Settings → Display** to choose a font and color scheme. See [Terminal settings](terminal-settings.md#configuration-files) for custom files. |
| **Widget** | Add the TermuxPP widget from your launcher. Put terminal shortcuts in the native home's `~/.shortcuts/` and background tasks in `~/.shortcuts/tasks/`. |
| **Shortcuts** | Scripts in `~/.config/termuxpp/shortcuts/` (guest or native) run by name from the shortcuts picker, the command palette or `tpp ui shortcuts`, in a session or in the background. See [Shortcuts](terminal-settings.md#shortcuts). |

After boot and after an app update, TermuxPP also starts its service in the foreground (a notification appears), so that Android does
not freeze the app process and the programs it runs, such as an SSH server, keep answering. This is the
`power.start-at-boot` setting in `config.yaml` (**Settings → Properties → Power**), on by default; with it off, the
service starts only when you open the app or a boot script needs it. Installing an update stops the app; the
start after the update needs no tap.

API, Tasker, and widget log levels are in **Settings → Debugging → Integration logging**.

### Boot scripts

Every boot script writes its output (stdout and stderr) to its own log in the native home,
`~/.local/state/termuxpp/boot/NAME.log` (`$XDG_STATE_HOME`'s default). A run starts the log over and
keeps the previous one as `NAME.log.1`. The log starts with the time, the boot ID, the command and
the environment, and ends with the exit status:

```text
== 2026-12-15 08:01:12 +0100 boot 2f6c…: /data/…/boot/adb-tcp-port.sh (android environment)
Root after 40s.
adbd: running, TCP port 5555
== 2026-12-15 08:01:55 +0100 exit status 0
```

Settings → Services → Run at boot shows each script's environment and last exit status. Hidden files
and `metadata.yaml` in the boot directories are not run.

`metadata.yaml` next to the scripts sets how each one runs, keyed by file name:

```yaml
lsprivilege.sh:
  environment: android   # or termux, the default
```

| Environment | What the script gets |
| --- | --- |
| `termux` | The TermuxPP prefix's environment (`PATH=$PREFIX/bin`, the prefix's `LD_LIBRARY_PATH` and `LD_PRELOAD`), with `/system/bin` appended to `PATH`. A shebang like `#!/bin/sh` or `#!/usr/bin/env` maps to the prefix, as for every command TermuxPP runs. |
| `android` (alias `system`) | Android's: `/system/bin` and `/system/xbin` first on `PATH`, without the prefix's `LD_LIBRARY_PATH`, `LD_PRELOAD` and `TERMUX_PKG_REDIRECT_SO`. For `su`, root exploits and Android's own tools. The shebang is used as written; a script without one runs with `/system/bin/sh`. |

A script that cannot be made executable (for example a link into a read-only store) runs with the
interpreter of its shebang.

From a shell, native or the Nix guest, `tpp boot` works with them through the app:

```text
tpp boot                          # list: name, environment, last exit status and time, path
tpp boot log adb-tcp-port.sh      # the last run's output (-n LINES for the end only)
tpp boot log -f shizuku.sh        # follow it until the script exits
tpp boot log --previous NAME      # the run before (NAME.log.1)
tpp boot run NAME                 # run it now in the background, as at boot
tpp boot cat NAME                 # print the script
```

In the Nix guest's Home Manager configuration, `nixpp.bootScripts.NAME = { text = ...; environment
= "android"; }` (or `source`) installs a boot script and writes `metadata.yaml` for all of them. Two
ready-made ones use it. Both need root: they check `su` once and give up without it, or wait up
to `nixpp.boot.rootWait` seconds where root comes late, from an exploit run by another boot script
(for example `nixpp.boot.rootWait = 600;`):

- `nixpp.adbTcpPort = 5555;` reopens adbd's TCP port (`adb-tcp-port.sh`).
- `nixpp.shizuku.startAtBoot = true;` starts the Shizuku server with root (`shizuku.sh`, with
  Shizuku's `libshizuku.so` starter). Without root it gives up; Shizuku's own start on boot through
  wireless debugging covers that case.

## Migrating from standalone companions

Update the main TermuxPP APK in place with a build signed by the same
certificate. On startup, eligible companion preferences are copied once from
installed legacy packages into empty TermuxPP preference files. Reopen and save
Tasker actions against the built-in plug-in when they still reference a legacy
package. Test your actions and recreate launcher widgets before removing legacy
apps through Android settings. [APK updates](self-update.md).

## Component sources

The Gradle projects are linked into the main APK. Build the app from the
repository root using the [Android build instructions](../../AGENTS.md).
The native API tools and the TermuxAm helper have their own build instructions.

| Component | Source |
| --- | --- |
| API | [Android component](../../android/components/termux-api/) and [CLI tools](../../pkgs/tpp-api-bridge/TERMUXPP.md) |
| Tasker | [Plug-in component](../../android/components/termux-tasker/) |
| Boot | [Boot component](../../android/components/termux-boot/) |
| Styling | [Styling component](../../android/components/termux-styling/) |
| Widget | [Widget component](../../android/components/termux-widget/) |
| TermuxAm | [Helper](../../android/components/termux-am/TERMUXPP.md) |

## ADB shell Wi-Fi restriction

Set **ADB shell Wi-Fi networks** in **Settings → Properties → Integrations** or
`integrations.adb-shell.allowed-ssids` in `config.yaml` to a comma-separated
list of exact Wi-Fi names.
The ADB shell listener closes active connections when the network becomes
ineligible and resumes when an allowed SSID is available. With a list set,
an unknown SSID also blocks access. Android may require Location to be on
and TermuxPP to have location permission to read the connected network.

An empty list leaves the ADB shell service available on any network when
enabled. This setting controls the TermuxPP listener. Android's own ADB
debugging and debug-build `run-as` are controlled separately by Android.
