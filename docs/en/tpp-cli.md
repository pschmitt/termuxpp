---
page_ref: /docs/apps/termux/tpp-cli.html
---

# tpp command line

`tpp` is one executable for controlling Android and the TermuxPP app from a
shell. It replaces the upstream `termux-*` API scripts.

- [Where it comes from](#where-it-comes-from)
- [Usage](#usage)
- [Commands](#commands)
- [JSON output](#json-output)
- [Plugins](#plugins)
- [Differences from termux-api](#differences-from-termux-api)

## Where it comes from

- **Native shell.** The app installs `bin/tpp` into its prefix at app and
  session start, with Bash, Zsh, and Fish completions. An app
  update updates the CLI too, so there is no package to install. API commands
  still call `am` from the prefix, so keep the `termux-am` package installed.
- **Nix guest.** The nixpp guest builds the same `tpp` and converts guest
  paths (`/android/...`, `/home`, `/nix`) to Android paths.

Source: [`pkgs/tpp-cli`](../../pkgs/tpp-cli/), with the API backends in
[`pkgs/tpp-api`](../../pkgs/tpp-api/) and the build notes in
[TERMUXPP.md](../../pkgs/tpp-api-bridge/TERMUXPP.md).

## Usage

```text
tpp [--json] COMMAND [ACTION] [ARGS...]
tpp help [COMMAND [ACTION]]
```

Every command and action accepts `-h`/`--help`. Help has no side effects, so
it is safe on commands such as `camera photo` or `sms send`. You can shorten a
command or action to any unique prefix (`tpp bat`). Output is colored on a
terminal and plain when piped, with `NO_COLOR` or with `TERM=dumb`.

```sh
tpp battery
tpp clipboard get > shot.png               # Text, or the image bytes
tpp clipboard get --text                   # Text only
echo hello | tpp clipboard set
curl -s URL | tpp clipboard set --image     # An image, byte for byte
tpp notification send -t Build -c "Finished"
tpp location get
tpp torch on
tpp volume set music 8
tpp ui settings --search "font size"
tpp ui palette toggle
ls -al | tpp ui picker
tpp session new --name logs -- tail -f build.log
```

When a command needs an Android permission, the app asks for it and the
command fails with an `API_ERROR`. Run it again after you grant it.

`tpp toast -g POSITION` places a toast at `top`, `middle` or `bottom`, or at
one of the nine positions of the toast position setting (`top-left` …
`bottom-right`). `tpp toast -a` gives it the look of TermuxPP's own toasts (the
session title messages), at `appearance.toast-position` unless `-g` says
otherwise:

```sh
tpp toast -a "Backup done"
tpp toast -g bottom-right "Deployed"
```

A notification can run commands: `--action` when it is tapped, up to three
buttons (`--button1 LABEL --button1-action CMD`, and 2 and 3), and `--on-dismiss`
when it is dismissed (`--on-delete`, upstream's name, works too). Sent from the Nix guest, these run in the guest, in a bash
login shell with its paths and tools; natively they run in the native shell.
`--action-context guest` or `native` chooses explicitly.

```sh
tpp notification send --id build -t "Build failed" -c "See the log" \
  --action "tpp session new --name build-log -- less +G ~/build.log" \
  --button1 "Copy log" --button1-action "tail -n 200 ~/build.log | tpp clipboard set" \
  --button2 "Rebuild" --button2-action "make -C ~/src/app"
```

## Commands

Run `tpp help` for the list as installed, and `tpp help COMMAND` for its
actions and options.

**App and terminal**

| Command | Actions | Details |
| --- | --- | --- |
| `session` | `new`, `list`, `focus`, `rename`, `move`, `close`, `kill`, `switcher`, ... | [Session commands](terminal-settings.md#session-commands) |
| `shortcuts` | `list`, `run` (`--foreground`, `--background`, `--session`), `cat` | [Shortcuts](terminal-settings.md#shortcuts) |
| `timers` | `list`, `run`, `reload`, `log` (`--lines`) | [Timers](timers.md) |
| `action` | `NAME`, `list` | Run a bindable action of the app, like `next-tmux-window` or `minimize-extra-keys`. [Running actions from the shell](terminal-settings.md#running-actions-from-the-shell) |
| `ui` | `clear`, `more`, `palette`, `picker`, `session-switcher`, `settings`, `shortcuts`, `sidebar`, `tmux-switcher` (pickers take `--fullscreen`) | [Opening the app interface](terminal-settings.md#opening-the-app-interface) |
| `settings` | `reload` | Reload `config.yaml`, fonts, and colors. |
| `ime` | `voice`, `image` with `on`, `off`, `toggle`, `reset`, `status` | Switch the keyboard's voice or image input until the app restarts. [Keyboard voice input](termuxpp-differences.md#keyboard-voice-input) |
| `voice` | `toggle` (default), `start`, `stop`; `--language TAG` | Dictate into the current session with Android's speech recognizer; the transcript is pasted, not submitted. [Voice input without the keyboard](termuxpp-differences.md#voice-input-without-the-keyboard) |
| `tmux` | `attach`, `switcher`, `next`, `previous`, `new` | [Remote tmux integration](termuxpp-differences.md#remote-tmux-integration) |
| `zellij`, `zj` | `switcher`, `next`, `previous`, `new` | [Zellij tab controls](zellij-plugin.md#shell-commands) |
| `api` | `start`, `stop` | Start or stop the API keep-alive service. |

**Android**

| Area | Commands |
| --- | --- |
| Device | `battery`, `brightness`, `torch`, `vibrate`, `volume`, `wake-lock`, `wallpaper`, `sensor`, `fingerprint`, `keystore`, `infrared`, `usb`, `nfc` |
| Clipboard and sharing | `clipboard`, `share`, `download`, `storage`, `saf` |
| Intents | `intent start`, `intent broadcast`, `intent service` (`am`-style options, see `tpp intent --help`) |
| Notifications and UI | `notification`, `toast`, `dialog`, `job-scheduler` |
| Media | `audio`, `camera`, `media`, `tts`, `speech-to-text` |
| Phone | `telephony`, `sms`, `call-log`, `contacts` |
| Network and location | `wifi`, `location` |

### Dialogs

`tpp dialog show [WIDGET] [OPTIONS]` opens a dialog in the app's look and prints
only the answer, so `name=$(tpp dialog show text --title Name)` works as is:

| Widget | Prints |
| --- | --- |
| `text`, `counter`, `date`, `time`, `radio`, `spinner`, `sheet`, `speech` | the answer |
| `checkbox` | the chosen values, one per line |
| `confirm` | `yes` (status 0) or `no` (status 1) |
| `login` | the username and the password, on two lines |

A cancelled dialog (Cancel, Back or a tap outside) prints nothing and exits with
status 1. Ctrl-C in the terminal closes the dialog on the device and exits with
status 130. `--json` prints the answer object without the Android button code,
for example `{"username": "ada", "password": "..."}` for `login`.

```sh
{ read -r user; read -r pass; } < <(tpp dialog show login --title "Sign in" --username "$USER")
if tpp dialog show confirm --hint "Deploy now?"; then deploy; fi
tpp dialog show radio --values "a,b,c" --bottom-sheet
```

The dialogs are built like the `tpp ui` pickers: text fields are the
command palette's search pill, choices are its rows (the chosen ones carry its
selection), and they open where `terminal-picker-position` puts the pickers.

`--icon` (`-I`) shows an icon next to the title, in the round container of the
palette rows: a built-in name (the app's own icons, such as `lock`, `person`,
`terminal` or `program-rust`), an image file (a value with a `/`, or an
existing file), or a glyph such as an emoji. A mistyped name fails before the
dialog opens. Shell
completion offers the icon names after `--icon`, and file names once the word
looks like a path (`./`, `~/`, `/`).

`--subtitle` (`-s`) adds a line under the title, in the secondary text colour.

Opening a dialog closes the ones still open; each of those exits with the error
"Closed by another dialog". `--keep` (`-k`) leaves them open.

`--bottom-sheet` (`-b`) shows a widget as a bottom sheet instead of a centred
dialog. `sheet` is a bottom sheet anyway. `date` and `time` are a calendar and a
clock under the same header as the other widgets, with the icon and subtitle.
`tpp dialog show --help` lists the widgets, their options and the icon names.

```sh
tpp dialog show confirm --icon warning --title "Delete?" --subtitle "3 files" --hint "This cannot be undone"
tpp dialog show radio --icon ~/.cache/avatar.png --values "a,b,c"
```

## The app's tpp from the guest

In the Nix guest, `tpp --outer COMMAND ...` runs the native `tpp` that the
installed app ships (`bin/tpp` of the native prefix) instead of the guest's
build, with the same `am` and path conversion. The app's build is the one an
app update changes, so this is the first step towards a single `tpp`. Shell
completion offers `--outer` and completes the words after it like any `tpp`
command line.

The native prefix itself is bound at `/outer` in the guest (the app's
`files/usr`, also reachable through `/android`). Its binaries are Android
executables: run them through `/system/bin/linker64`, as `tpp --outer` does.

## JSON output

`--json` can go before the command or after it (`tpp --json battery`,
`tpp battery --json`). It prints the result as JSON instead of text:

- Structured results are printed as JSON. Without `--json` they are printed
  as readable text.
- Plain-text output is wrapped as `{"output": TEXT}`.
- For binary output, such as an image from `clipboard get` or a recording,
  `--json` is refused.
- Errors are printed as JSON objects with a non-zero exit status.

## Plugins

Any executable named `[a-z][a-z0-9-]*` in `$PREFIX/libexec/tpp/plugins` runs
as `tpp NAME`, and its name is listed under "Plugins" in `tpp help`. Set
`TPP_PLUGIN_DIR` to a colon-separated list of directories to change where tpp
looks, or set it empty to turn plugins off. Built-in commands take precedence
over plugins with the same name.

## Differences from termux-api

- Commands are grouped as `tpp GROUP ACTION` instead of `termux-GROUP-ACTION`
  scripts, and they address `dev.pschmitt.termux`, not `com.termux`.
- `clipboard get` also returns images, and `clipboard set --image` puts one
  on the clipboard. See
  [Reading clipboard images](termuxpp-differences.md#reading-clipboard-images-with-tpp)
  and [Setting clipboard images](termuxpp-differences.md#setting-clipboard-images-with-tpp).
- Missing permissions return `API_ERROR`, and `notification list` fails
  instead of hanging when notification access is missing. See
  [Upstream and TermuxPP differences](termuxpp-differences.md).
- Stock `termux-api` tools do not work with TermuxPP, and `tpp` does not work
  with stock Termux.
