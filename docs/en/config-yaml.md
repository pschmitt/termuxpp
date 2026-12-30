---
page_ref: /docs/apps/termux/config-yaml.html
---

# config.yaml reference

TermuxPP reads its settings from `~/.config/termuxpp/config.yaml`. This page
lists every setting in the file. [Terminal settings](terminal-settings.md)
explains the larger features (gestures, extra keys, volume buttons, sidebars)
in more detail.

- [The file](#the-file)
- [Value types](#value-types)
- [appearance](#appearance)
- [terminal](#terminal)
- [sessions](#sessions)
- [sidebar](#sidebar)
- [keyboard](#keyboard)
- [extra-keys](#extra-keys)
- [gestures](#gestures)
- [integrations](#integrations)
- [power](#power)
- [Gesture actions](#gesture-actions)
- [Former names](#former-names)
- [Settings outside config.yaml](#settings-outside-configyaml)
- [Migration from termux.properties](#migration-from-termuxproperties)

## The file

- **Location:** `~/.config/termuxpp/config.yaml`. In a provisioned Nix guest,
  the app reads the file from the guest's home first and falls back to the
  native home. `XDG_CONFIG_HOME` does not change this path.
- **Symlinks:** the file may be a symlink, for example into your dotfiles.
  The app reads it, but does not change it: saving a setting in the app then
  shows an error, and you edit the linked file instead.
- **Reload:** the app reads the file at start. After editing it, run
  `tpp settings reload`.
- **Editing in the app:** **Settings → Properties** and **Settings → Display**
  edit the same file. A change edits only that setting and keeps the rest of
  the file, including comments. A missing group is added in the order used on
  this page. If the setting was written under a [former name](#former-names),
  the app replaces it with the current one.
- **Missing settings** use their default. You only need to write the settings
  you change.
- **Invalid values** are logged and replaced by the default. The app still
  starts.
- **Unknown paths** are ignored, logged and listed in a message on screen,
  so a typo such as `apperance:` does not go unnoticed.
- **A YAML syntax error or a duplicate key** rejects the whole file: the app
  shows a message and every setting uses its default until you fix it.

A minimal example:

```yaml
appearance:
  night-mode: system
terminal:
  cursor:
    style: bar
    blink-rate: 600
extra-keys:
  keys:
    - [ESC, {key: /, popup: BACKSLASH}, HOME, UP, END, PGUP]
    - [TAB, CTRL, ALT, LEFT, DOWN, RIGHT, PGDN]
gestures:
  tap:
    double:
      action: open-session-switcher
```

## Value types

| Type | Accepted values |
| --- | --- |
| bool | `true` or `false` |
| int, float | A YAML number inside the range given |
| enum | One of the listed words. Case does not matter. |
| color | `#RGB`, `#RRGGBB` or `#AARRGGBB`. Quote it in YAML (`"#201b29"`), because `#` starts a comment. |
| keys | A key sequence, see [Sending keys](terminal-settings.md#sending-keys) |
| command | Shell text, see [Running commands](terminal-settings.md#running-commands) |
| action | A [gesture action](#gesture-actions) |

The **Properties** screen groups the settings like this page, with a readable
title for each, for example **Triple tap: action** for
`gestures.tap.triple.action`. The search in Settings also finds a setting by
its path and by its key in the former `termux.properties` format.

## appearance

| Path | Type | Default | Description |
| --- | --- | --- | --- |
| `night-mode` | enum: `true`, `false`, `system` | `system` | Dark theme always, never, or following the device. |
| `accent` | enum: `default`, `adaptive`, `blue`, `teal`, `rose` | `default` | Accent color of the app interface. Set on **Settings → Display**. |
| `color-scheme` | `config`, `default` or a preset name | `config` | Terminal colors. `config` reads `colors.properties`, `default` uses the built-in colors. Set on **Settings → Display**, which lists the presets. |
| `font` | `config`, `default` or a preset name | `config` | Terminal font. `config` reads `font.ttf` and its variants. Set on **Settings → Display**. |
| `fullscreen` | bool | `false` | Hide the status bar. |
| `fullscreen-workaround` | bool | `false` | Keep the soft keyboard from covering the terminal in fullscreen mode. It only applies with `fullscreen: true`. |
| `toast-position` | enum: [position](#positions) | `top-center` | Where short terminal messages appear, such as the session number after a switch. |
| `session-change-toast` | bool | `true` | Show the session number and name when you switch sessions. |
| `title-change-toast` | bool | `true` | Show a toast when a background session changes its title. Only a change in its words (letters and digits) counts, so spinners of any kind do not; at most one per session every 10 s. |

## terminal

| Path | Type | Default | Description |
| --- | --- | --- | --- |
| `engine` | enum: `termux`, `libghostty` | `termux` | Terminal engine for new sessions. `libghostty` is only available on ARM64. |
| `margin.horizontal` | int 0–100 (dp) | `3` | Space to the left and right of the text. The Chat View has none. |
| `margin.vertical` | int 0–100 (dp) | `0` | Space above and below the text. The Chat View has none. |
| `cursor.style` | enum: `block`, `underline`, `bar` | `block` | Cursor shape. |
| `cursor.blink-rate` | int 0 or 100–2000 (ms) | `0` | Duration of each blink phase. `0` turns blinking off. |
| `transcript-rows` | int 100–50000 | `2000` | Scrollback lines kept per session. |
| `bell` | enum: `vibrate`, `beep`, `ignore` | `vibrate` | Response to the BEL character. |
| `desktop-notifications` | bool | `true` | Show the desktop notifications programs send with OSC 99 (kitty's protocol), OSC 9 and OSC 777 as Android notifications. See [Desktop notifications](termuxpp-differences.md#desktop-notifications). |
| `open-url-on-click` | bool | `false` | Open a link when you tap it, without the long-press menu. See [URLs and hyperlinks](terminal-settings.md#urls-and-hyperlinks). |
| `default-working-directory` | path | `~` | Start directory of new sessions. It must exist and be readable. |

## sessions

| Path | Type | Default | Description |
| --- | --- | --- | --- |
| `startup-command` | string | unset | A command for the first session of an app start, run in the interactive login shell; a login shell follows when it ends. Later sessions are plain. |
| `startup-view` | string | `terminal` | What the app shows when it starts: `terminal` or `chat` (the Chat View). |
| `bookmarks` | list | empty | Bookmarked sessions. Each entry has `name`, `command` (run in your interactive login shell, like `ssh::tmux myhost`), optionally `host` (the host whose Chat View daemon the session connects) and `icon` (a program icon name such as `ssh`, `tmux`, `claude` or `docker`, shown in the palette), `color` (`#RRGGBB`, for the icon and the session's title in the sidebar) and `autostart` (`true`: opens when the app starts; without `startup-command`, the first one is the shown session and no plain session opens). The command palette lists them all and opens a new session from one. A plain host name is short for `{host: NAME}`, a session running `chat.connect-command`. When ssh ends, the session falls back to a login shell. |
| `picker-fullscreen` | bool | `false` | Open the pickers full screen instead of as a dialog. `tpp ui ... --fullscreen` / `--no-fullscreen` overrides it. |
| `pickers.palette.fullscreen` | bool | follows `picker-fullscreen` | The command palette full screen, or not. |
| `pickers.picker.fullscreen` | bool | follows `picker-fullscreen` | `tpp ui picker` full screen, or not. |
| `pickers.session-switcher.fullscreen` | bool | follows `picker-fullscreen` | The session picker full screen, or not. |
| `pickers.tmux-switcher.fullscreen` | bool | follows `picker-fullscreen` | The tmux window picker full screen, or not. |
| `pickers.shortcuts.fullscreen` | bool | follows `picker-fullscreen` | The shortcuts picker full screen, or not. |
| `picker-position` | enum: `top`, `center`, `terminal` | `top` | Where the session picker, the tmux window picker and the command palette open. `terminal` centers them on the terminal, above the keyboard. |
| `tmux-window-fallback.{next,previous}.action` | action | `none` | What `next-tmux-window` and `previous-tmux-window` do in a terminal without tmux windows, like `next-session` and `previous-session`. Any action except those two, `send-keys` and `run-command`. |
| `create-tmux-window-on-single-window-switch` | bool | `false` | With only one tmux window, next/previous tmux window creates a new one. Needs the current tmux plugin or `tpp tmux attach` on the host. |
| `agent-notifications` | enum: `off`, `attention`, `all` | `attention` | Android notifications for coding agents in tmux windows: `attention` when one needs you or failed, `all` also when one finished. Needs [tmux-agentbar](https://github.com/pschmitt/tmux-agentbar) and the current [tmux plugin](tmux-plugin.md#agent-notifications) on the host, or a forwarded [tmux-harness](https://github.com/pschmitt/tmux-harness) socket, which also notifies hosts that no terminal is attached to. |
| `chat.engine` | enum: `native`, `web` | `native` | What the Chat View is: the native one, or the page of the connected gateway (Android 10 or later). See [The web page as the Chat View](chat-view.md#the-web-page-as-the-chat-view). |
| `chat.url` | string | `http://127.0.0.1:7502` | Base URL of a chat daemon reached over TCP, used by Chat View in addition to the forwarded `$PREFIX/tmp/tpp-chatd-*.sock` sockets. [tmux-harnessd](https://github.com/pschmitt/tmux-harness) listens on a Unix socket only, so with it this is unused. |
| `chat.token` | string | | Optional bearer token sent with `chat.url` requests; tmux-harnessd needs none. |
| `chat.agents` | JSON list | | The agents of the Chat View's new conversation sheet, as a JSON list of `{"id", "label", "kind", "command", "icon", "color", "enabled"}` objects. [tmux-harnessd](https://github.com/pschmitt/tmux-harness) lists the agents of its own config file (`GET /v1/agents`) for a connected host, and this setting overrides the fields it sets of an agent with the same `id`, removes one with `"enabled": false` and adds the others. Without a daemon list (an older daemon, a host that is not connected yet) the built-in Claude, Codex, Agy and OpenCode are the base. |
| `chat.connect-command` | string | `ssh {host}` | What the Chat View runs in a new session to connect a host that is not connected, with `{host}` for the host; a host with a bookmark uses the bookmark instead. For example `ssh::tmux {host}`. |
| `chat.last-prompt-button` | string | `top` | Where the Chat View shows the "Your prompt" pill (with its prompt rail) while scrolled up: `top`, `bottom` or `off`. |
| `chat.back-button` | enum: `conversations`, `terminal`, `leave` | `conversations` | What the back button does in the Chat View: open the conversation list (again: leave the app), close the chat, or leave the app. |
| `chat.scroll-to-bottom-button` | string | `center` | Where the Chat View shows the "Latest" pill while scrolled up, along the bottom edge: `center`, `left`, `right` or `off`. |
| `agent-live-notifications` | bool | `true` | Android 16+ Live Update chip and interactive notification card for active coding agents. See [Chat View](chat-view.md#notifications). |
| `background.pause-output-after` | int 0-86400 (s) | `30` | Seconds after the app left the screen at which the output of `ssh::tmux` sessions stops being read; 0 is off. See [Background battery saving](terminal-settings.md#background-battery-saving). |
| `background.suspend-tmux-after` | int 0-86400 (s) | `120` | Seconds after the app left the screen at which the phone's tmux clients are suspended on the hosts; 0 is off. |
| `chat.font` | string | `sans` | Font of the Chat View prose: `sans`, `serif`, `mono`, `terminal` or the path of a `.ttf`/`.otf` file. |
| `chat.font-size` | int 11-28 (sp) | `16` | Prose size of the Chat View. |
| `chat.colors.accent`, `chat.colors.user-bubble`, `chat.colors.user-text` | `#RRGGBB` | theme accent, the accent, automatic contrast | Accent colour and the colours of your message bubbles in the Chat View. |
| `chat.hosts` | JSON list | | Host names (or `{name, url}` objects) the new conversation sheet offers although they are not connected. |
| `chat.conversations-style` | enum: `bottom-sheet`, `dialog`, `sidebar`, `sidebar-left`, `sidebar-right` | `bottom-sheet` | How the conversation list opens. |
| `chat.merge-sessions` | bool | `true` | List the terminal sessions in the conversation list. |
| `chat.long-answers-from-start` | bool | `true` | Show an answer that does not fit on the screen from its first line instead of following its end. |
| `chat.uploads.strip-location` | bool | `true` | Remove the location and other EXIF data from photos sent from the Chat View. |
| `create-on-single-session-switch` | bool | `false` | With only one session open, next/previous session creates a new one. |
| `command-context` | enum: `session`, `nix`, `outer` | `session` | Where commands run: every `run-command` gesture and every extra key with a `command`. `session` follows `nix.enabled`, `nix` always uses the guest, and `outer` uses the native prefix. |
| `tmpdir-cleanup-days` | int −1–100000 | `3` | When the last session exits, delete files in `$TMPDIR` that were not used for this many days. `-1` keeps every file and `0` deletes all of them. |
| `nix.enabled` | bool | `true` | Start new sessions in the Nix guest when it is available. With `false`, they start the native shell. The failsafe session always starts the native shell. |
| `nix.user` | string | `nix` | User name in the Nix guest: a lowercase letter or `_`, then up to 31 lowercase letters, digits, `_` or `-`. It is read only when the guest is set up. |

## sidebar

Which sidebar an edge of the screen opens, for the terminal and for the Chat
View. See [Sidebars](terminal-settings.md#sidebars).

| Path | Type | Default (left / right) | Description |
| --- | --- | --- | --- |
| `terminal.left`, `terminal.right` | enum: `list`, `rail`, `classic`, `off` | `list` / `off` | The sidebar at that edge while the terminal is shown. |
| `chat.left`, `chat.right` | enum: `list`, `rail`, `classic`, `conversations`, `off` | `list` / `off` | The sidebar at that edge while the Chat View is shown. |

The other settings describe the `classic` sidebar. `style` also applies to the
pickers.

| Path | Type | Default | Description |
| --- | --- | --- | --- |
| `layout` | enum: `nested`, `drill-down`, `modes` | `nested` | Layout of a sidebar that shows both sessions and tmux windows. See [tmux sidebar layout](terminal-settings.md#tmux-sidebar-layout). |
| `style` | enum: `rounded`, `subtle` | `rounded` | How the current session and the active tmux window are marked in the sidebars and pickers. |
| `right.enabled` | bool | `false` | The former switch of the right sidebar: `true` means `terminal.right: classic`, unless `terminal.right` is set. |

Each classic sidebar has the same switches, under `left` and `right`. A sidebar
with tmux windows on and sessions off shows the windows of the current
session.

| Path | Type | Default (left / right) | Description |
| --- | --- | --- | --- |
| `left.show-sessions`, `right.show-sessions` | bool | `true` / `false` | List terminal sessions. |
| `left.show-tmux-windows`, `right.show-tmux-windows` | bool | `true` / `true` | List tmux windows. |
| `left.show-new-session`, `right.show-new-session` | bool | `true` / `false` | Show the **New session** button. |
| `left.show-keyboard-button`, `right.show-keyboard-button` | bool | `true` / `false` | Show the **Keyboard** button. |
| `left.show-chat-button`, `right.show-chat-button` | bool | `false` / `false` | Show the **Chat** button to toggle Chat View. |

## keyboard

| Path | Type | Default | Description |
| --- | --- | --- | --- |
| `back-key` | enum: `back`, `escape` | `back` | What the Back button does when the terminal has focus. |
| `hide-on-startup` | bool | `false` | Do not show the soft keyboard when the app starts. |
| `hide-on-sidebar` | bool | `true` | Hide the soft keyboard while a sidebar is open and show it again when the sidebar closes. |
| `toggle-behaviour` | enum: `show/hide`, `enable/disable` | `show/hide` | What the keyboard toggle does. `enable/disable` keeps the keyboard from popping up until you toggle it again. |
| `char-based-input` | bool | `false` | Send each character as you type. Use it when typed text only appears after Enter, which happens with some keyboards (for example on Samsung devices). |
| `voice-input` | bool | `false` | Let keyboards offer voice input, like Gboard's microphone. The terminal then presents itself as a text field instead of upstream's `TYPE_NULL`, and keyboards treat it as one for typing too: Gboard autocorrects, shows suggestions and may hold a word back until it is finished. See [Keyboard voice input](termuxpp-differences.md#keyboard-voice-input) for all side effects. `char-based-input: true` takes precedence and keeps voice input off. `tpp ime voice on` switches it on until the app restarts. For dictation without these side effects, use the `voice-input` action or `tpp voice`. |
| `image-input` | bool | `true` | Let keyboards paste images (a copied screenshot, a GIF, a sticker) into the terminal. **Paste** in the terminal menu is not affected. |
| `ctrl-space-workaround` | bool | `false` | Fix Ctrl+Space not sending NUL on some devices. |
| `hardware-shortcuts` | bool | `true` | Handle the built-in Ctrl+Alt shortcuts of a hardware keyboard (for example Ctrl+Alt+N for the next session, Ctrl+Alt+F for the command palette). Turn it off so that the keys reach the terminal. |
| `shortcuts.create-session` | `ctrl+X`, `ctrl+shift+L` or `disabled` | `ctrl+shift+t` | Shortcut for a new session. `disabled` removes it. |
| `shortcuts.next-session` | `ctrl+X`, `ctrl+shift+L` or `disabled` | unset | Shortcut for the next session, like `ctrl+2`. |
| `shortcuts.previous-session` | `ctrl+X`, `ctrl+shift+L` or `disabled` | unset | Shortcut for the previous session, like `ctrl+1`. |
| `shortcuts.rename-session` | `ctrl+X`, `ctrl+shift+L` or `disabled` | unset | Shortcut to rename the current session, like `ctrl+r`. |
| `shortcuts.palette` | `ctrl+X`, `ctrl+shift+L` or `disabled` | unset | Shortcut for the command palette. A hardware keyboard also has Ctrl+Alt+F. |
| `volume.mode` | enum: `virtual`, `volume` | `virtual` | `volume` gives both buttons back to Android and ignores `volume.up` and `volume.down`. |
| `volume.up.action` | `modifier` or action | `modifier` | Volume up. `modifier` makes it a virtual Fn key while held. `run-command` is not allowed. |
| `volume.up.keys` | keys | unset | Keys for `send-keys`. |
| `volume.down.action` | `modifier` or action | `modifier` | Volume down. `modifier` makes it a virtual Ctrl key while held. |
| `volume.down.keys` | keys | unset | Keys for `send-keys`. |

See [Volume buttons](terminal-settings.md#volume-buttons) for repeat and
modifier details.

## extra-keys

| Path | Type | Default | Description |
| --- | --- | --- | --- |
| `keys` | list of rows | two rows, see below | The buttons. See [Extra-key appearance](terminal-settings.md#extra-key-appearance). |
| `theme` | enum: `default`, `rounded` | `default` | Look of the button row. |
| `labels` | enum: `default`, `arrows-only`, `arrows-all`, `all`, `none` | `default` | How key names are drawn, for example `LEFT` as an arrow. |
| `height` | float 0.4–3 | `1` | Height of the toolbar as a factor of its normal height. |
| `compact` | `false`, `true`, `custom` | `false` | `true` makes each row three quarters of its normal height, on top of `height`; `custom` makes it `row-height` dp high. |
| `row-height` | int 16–120 (dp) | `28` | Height of each row when `compact` is `custom`. `height` does not apply then. |
| `background-color` | color | theme | Color behind the row. |
| `font` | enum: `system`, `google-sans`, `terminal`, `monospace`, `serif` | `system` | Font of the labels. `terminal` uses the terminal font; `google-sans` is Gboard's font: Google Sans on a Pixel, the bundled Google Sans Flex (OFL) elsewhere. |
| `hide-after` | int 1–300 (s) | unset | Hide the extra keys after that many seconds without a touch on them or typing; typing or the keyboard opening brings them back. |
| `restore-on-tap` | bool | `false` | Restore hidden extra keys on a single terminal tap, along with the configured tap action. |
| `font-weight` | int 100–900 | font's own | Weight of the labels: 400 regular, 500 medium (like Gboard), 700 bold. |
| `animation` | enum: `key-preview`, `key-bubble`, `press-in`, `pop`, `lift`, `off` | `key-preview` | Effect of a pressed key. |
| `all-caps` | bool | `true` | Show labels in capital letters. |
| `corner-radius` | float 0–32 (dp) | theme | Corner radius of the buttons. It overrides the theme. |
| `active.text-color` | color | theme | Label color of a latched or locked modifier. |
| `active.background-color` | color | theme | Button color while pressed. |

Swipes on the extra keys are gestures, see
[`gestures.extra-keys`](#gestures).

The default `keys`:

```yaml
extra-keys:
  keys:
    - [ESC, /, {key: '-', popup: '|'}, HOME, UP, END, PGUP]
    - [TAB, CTRL, ALT, LEFT, DOWN, RIGHT, PGDN]
```

## gestures

Every gesture binding has three keys. `action` selects what happens, `keys`
is read only for `send-keys`, and `command` only for `run-command`. Swipes are
named by the direction the finger moves.

| Path | Type | Default | Description |
| --- | --- | --- | --- |
| `animations` | bool | `true` | Visual feedback for custom taps, swipes and volume button actions. |
| `feedback.style` | enum: `soft-flash`, `touch-ripples`, `edge-glow`, `light-sweep`, `touch-bloom`, `corner-brackets` | `soft-flash` | Effect shown for a recognized gesture. |
| `feedback.position` | enum: [position](#positions) | `bottom-center` | Where the action label appears. This setting is independent of `appearance.toast-position`. |
| `tap.single.{action,keys,command}` | binding | `show-keyboard` | One tap on the terminal. |
| `tap.double.{action,keys,command}` | binding | `none` | Two quick taps. |
| `tap.triple.{action,keys,command}` | binding | `none` | Three quick taps. |
| `tap.triple.focus-title` | regular expression | unset | Before the triple-tap action runs, switch to a session whose title matches. If no session matches, the action runs. |
| `swipe.{two,three}-finger.{up,down,left,right}.{action,keys,command}` | binding | `none`, except `two-finger.down`: `open-tmux-switcher` | Multi-finger swipes on the terminal. |
| `extra-keys.swipe.right.{action,keys,command}` | binding | `none` | Swipe along the extra keys row, finger moving to the right. |
| `extra-keys.swipe.left.{action,keys,command}` | binding | `next-session` | Swipe along the row, finger moving to the left. |
| `chat.swipe.left.{action,keys,command}` | binding | `next-conversation` | Swipe over the Chat View messages, finger moving to the left, see [Chat View swipe](terminal-settings.md#chat-view-swipe). |
| `chat.swipe.right.{action,keys,command}` | binding | `previous-conversation` | Swipe over the Chat View messages, finger moving to the right. |
| `feedback.pills` | mapping | unset | Custom names and icons of the gesture pills, see [Pill names and icons](terminal-settings.md#pill-names-and-icons). |
| `extra-keys.key-weight` | int | `60` | How heavy a key feels when flung left, right or down: the higher, the less it follows the finger (at most 10 dp). `100` keeps keys still. |
| `extra-keys.row-weight` | int | `0` | How heavy the extra keys row feels when swiped: the higher, the less it follows the finger (up to 24 dp). `100` keeps the row still. |
| `extra-keys.long-swipe.distance` | int | `70` | How far a long swipe travels, in percent of the extra keys row's width (30 to 95). |
| `extra-keys.long-swipe.right.{action,keys,command}` | binding | `none` | Longer swipe to the right. |
| `extra-keys.long-swipe.left.{action,keys,command}` | binding | `none` | Longer swipe to the left. |

See [Extra keys swipe](terminal-settings.md#extra-keys-swipe) for the swipe
distances. Example:

```yaml
gestures:
  tap:
    triple:
      action: run-command
      command: htop
      focus-title: '^htop'
  extra-keys:
    swipe:
      right:
        action: previous-session
```

## integrations

| Path | Type | Default | Description |
| --- | --- | --- | --- |
| `allow-external-apps` | bool | `false` | Let other apps run commands through the `RUN_COMMAND` intent. Any app with the permission can then run commands as you. |
| `am-socket-server` | bool | `true` | Start the socket server of the fast `am` command at app start. |
| `share-target` | bool | `true` | Offer TermuxPP in the Android Share menu. |
| `open-with-target` | bool | `true` | Offer TermuxPP in **Open with**. |
| `adb-shell.allowed-ssids` | string | unset (any network) | Comma-separated exact Wi-Fi SSIDs on which the ADB shell service may run. Android must allow the app to read the SSID. |
| `sentry.enabled` | bool | `false` | Send sanitized Java crash stack traces to Sentry. Does not send terminal text, breadcrumbs, screenshots, or native crash dumps. Sentry may infer coarse location from the source IP even when IP address storage is disabled. Set in **Settings → Debugging** or here. |
| `update-notices` | bool | `true` | Ask GitHub about once a day whether a newer TermuxPP exists and show a notification. Nothing is downloaded or installed without a tap. See [self-update](self-update.md#notices). |

## power

| Path | Type | Default | Description |
| --- | --- | --- | --- |
| `start-at-boot` | bool | `true` | Start the TermuxPP service, a foreground service with a notification, when the device has booted and after the app was updated, so SSH servers and other background programs keep working without opening the app. Without it Android freezes the process of an app that was woken by a boot script and has no foreground service: its programs still listen, but connections hang. Turn it off to start the service only when the app or a boot script needs it. See [Boot, Styling, and Widget](integrations.md#boot-styling-and-widget). |
| `wake-lock.timeout` | int 0–10080 (minutes) | `0` | Release the wake lock automatically after this time. `0` keeps it until you release it. |
| `wake-lock.wifi` | bool | `false` | Also hold a high-performance Wi-Fi lock while the wake lock is held. This uses more battery. See [Wake lock](terminal-settings.md#wake-lock). |

## Gesture actions

These values work for every `action` key. Volume buttons also accept
`modifier` but not `run-command`.

`none`, `show-keyboard`, `toggle-keyboard`, `hide-keyboard`,
`show-extra-keys`, `hide-extra-keys`, `toggle-extra-keys`, `minimize-extra-keys`, `toggle-text-input`,
`next-session`, `previous-session`, `new-session`, `open-left-sidebar`
(alias `open-sidebar`), `open-right-sidebar`, `open-session-switcher`,
`open-tmux-switcher`, `next-tmux-window`, `previous-tmux-window`, `new-tmux-window`, `open-menu`, `open-palette`, `open-shortcuts`, `font-size-up`, `font-size-down`,
`voice-input`, `send-keys`, `run-command`.

[Tap and swipe actions](terminal-settings.md#tap-and-swipe-actions) describes
each action.

### Positions

`appearance.toast-position` and `gestures.feedback.position` accept the nine
values `top-left`, `top-center`, `top-right`, `center-left`, `center`,
`center-right`, `bottom-left`, `bottom-center` and `bottom-right`.

## Former names

The settings were renamed in November 2026 so that their names say what they
do. The former names are still read. When both are present, the current name
wins. When you change such a setting in the app, it is written under its
current name. A message in the log lists the former names a file still uses.

| Former path | Current path |
| --- | --- |
| `appearance.disable-session-change-toast: X` | `appearance.session-change-toast: !X` |
| `terminal.toolbar-height` | `extra-keys.height` |
| `sessions.tmpdir-max-age-days` | `sessions.tmpdir-cleanup-days` |
| `sessions.nix.session` | `sessions.nix.enabled` |
| `gestures.command-context` | `sessions.command-context` |
| `sessions.chat.sidebar.left`, `sessions.chat.sidebar.right` | `sidebar.chat.left`, `sidebar.chat.right` (`none` is now `off`) |
| `tmux.sidebar.layout` | `sidebar.layout` |
| `tmux.sidebar.style` | `sidebar.style` |
| `tmux.sidebar.right` | `sidebar.right.enabled` |
| `keyboard.disable-hardware-shortcuts: X` | `keyboard.hardware-shortcuts: !X` |
| `keyboard.volume-keys` | `keyboard.volume.mode` |
| `extra-keys.style` | `extra-keys.labels` |
| `extra-keys.swipe.left.*` | `gestures.extra-keys.swipe.right.*` |
| `extra-keys.swipe.right.*` | `gestures.extra-keys.swipe.left.*` |
| `extra-keys.swipe.long-left.*` | `gestures.extra-keys.long-swipe.right.*` |
| `extra-keys.swipe.long-right.*` | `gestures.extra-keys.long-swipe.left.*` |
| `integrations.disable-file-share-receiver: X` | `integrations.share-target: !X` |
| `integrations.disable-file-view-receiver: X` | `integrations.open-with-target: !X` |

`!X` is the opposite boolean. The former extra-keys swipe names said which
toolbar page the swipe moves to, so `left` was a swipe with the finger moving
to the right. The current names follow the finger, like the terminal swipes.

## Settings outside config.yaml

Whether the extra keys toolbar is shown is not a setting but remembered state.
The Keyboard button's long press and the `toggle-extra-keys` action change it,
and it is stored in the app's private preferences.

`colors.properties` and the `font*.ttf` files live next to `config.yaml`, see
[Configuration files](terminal-settings.md#configuration-files).

## Migration from termux.properties

If there is no `config.yaml`, the app converts the first file it finds, in this
order:

1. `~/.config/termuxpp/termuxpp.properties`
2. `~/.config/termuxpp/termux.properties`
3. `~/.config/termux/termux.properties`
4. `~/.termux/termux.properties`

It then renames that file with a `.migrated` suffix and does not read
properties files again. `use-black-ui` becomes `appearance.night-mode`. Keys
that `config.yaml` does not know are left out and logged.

Earlier versions kept the accent, color scheme and font in the app's private
preferences. The app moves them to `config.yaml` once, at start.
