---
page_ref: /docs/apps/termux/terminal-settings.html
---

# Terminal settings

Open **Settings → Properties** to edit settings or search for a property from
the main Settings screen. The editor writes `~/.config/termuxpp/config.yaml`
([Settings file](#settings-file)).
In a provisioned Nix guest, the app uses the guest's home first, with native
files as fallbacks. Edit the file in the same home to manage it through dotfiles.

- [Session commands](#session-commands)
- [Opening the app interface](#opening-the-app-interface)
- [Configuration files](#configuration-files)
- [Terminal feedback position](#terminal-feedback-position)
- [Tap and swipe actions](#tap-and-swipe-actions)
- [Volume buttons](#volume-buttons)
- [Extra-key appearance](#extra-key-appearance)
- [URLs and hyperlinks](#urls-and-hyperlinks)
- [Wake lock](#wake-lock)

## Session commands

`tpp session` controls the terminal tabs owned by the running TermuxPP app. Open
TermuxPP before running it. It is native code in the `tpp` binary, which the app
installs under its native prefix together with Bash, Zsh, and Fish completions; no
Python or other package is needed. Completion suggests commands, live IDs and
positions, `--json` for every command (once), and `--help` for every command.

```text
tpp session new
tpp session new --name "Build logs" -- tail -f build.log
tpp session switcher
tpp session list --json
tpp session focus ID
tpp session rename ID "Build logs"
tpp session move ID 1
tpp session close ID
tpp session kill ID
```

`tpp session new` opens the default shell in a newly selected session. Use
`--name` to name it and `--` to pass a program and its arguments in the
default session environment. The command prints the new session ID, or
an object containing `id` with `--json`.

`tpp session switcher` opens the same picker as the session-switcher gesture
while the terminal screen is visible. The text output of `tpp session list`
uses the sidebar's naming order: the custom name, the terminal title, then
`Session N` using the tab's current position.

Every command accepts `--json`, after the command or in front of it
(`tpp --json session close ID`). `list --json` prints the sessions as a JSON array. `close`,
`focus`, `kill`, `move`, `rename`, `reload-settings` and `switcher` print nothing without
`--json`; with it they print a JSON object that echoes the request after the app
accepted it:

```json
{"ok": true, "action": "close", "id": "ID"}
{"ok": true, "action": "move", "id": "ID", "position": 1}
{"ok": true, "action": "rename", "id": "ID", "name": "Build logs"}
{"ok": true, "action": "reload-settings"}
```

For `close` this means that the hangup was requested, not that the shell has
exited. Failures behave the
same with and without `--json`: a message on standard error, no output on
standard output and a non-zero exit status. JSON is colored on a terminal
(unless `NO_COLOR` is set) and plain when piped.

Copy an ID from `tpp session list`. IDs stay the same when tabs are
renamed or moved. Positions start at 1. `focus` selects the tab without
bringing the app to the foreground. `close` requests a hangup for a running
shell and dismisses the tab when the shell exits. `kill` sends SIGKILL
to the shell. Run `close` on an exited tab to dismiss it.

The Nix guest has the same commands in its own build of the same code; both talk to the
app through the same abstract Unix socket. `TPP_SESSION_SOCKET` selects a different socket name
(for tests).

## Opening the app interface

Run these commands from the visible TermuxPP terminal. Each surface takes `show` (the default),
`hide` or `toggle`; hiding what is not open does nothing.

```text
tpp ui palette
tpp ui palette --search "font"
tpp ui palette --fullscreen
tpp ui shortcuts
tpp ui more toggle
tpp ui settings --search "font size"
tpp ui session-switcher hide
tpp ui tmux-switcher toggle
tpp ui sidebar
tpp ui sidebar toggle --right
tpp ui clear
```

`tpp ui picker` works like fzf: it shows the lines of its standard input in a picker with a search
field and prints the line you pick, so it fits in pipes and command substitutions. Closing the
picker without a choice exits with status 130. `--title` names the picker, `--query` types a search
first. It takes up to 20,000 lines; blank lines are dropped.

```sh
cd "$(ls -d */ | tpp ui picker --title Directories)"
git switch "$(git branch --format='%(refname:short)' | tpp ui picker)"
```

The pickers (the palette, `tpp ui picker`, the session picker and the tmux window picker) open as a
dialog or full screen. `sessions.picker-fullscreen: true` makes all of them full screen;
`sessions.pickers.NAME.fullscreen` (`palette`, `picker`, `session-switcher`, `shortcuts`,
`tmux-switcher`) sets
one picker either way, and `--fullscreen` (`--fs`) or `--no-fullscreen` on the command overrides
both for that one opening.

```yaml
sessions:
  picker-fullscreen: false
  pickers:
    palette:
      fullscreen: true
```

`tpp ui settings --search` opens Settings with the search results already visible.
`tpp ui session-switcher` and `tpp session switcher` open the same picker. `tpp ui clear` closes
everything at once: both sidebars, the palette, the pickers, the menu and Settings.

## Running actions from the shell

`tpp action NAME` runs any action of the table above that needs no keys or command, in the visible terminal:

```sh
tpp action next-tmux-window
tpp action minimize-extra-keys
tpp action list
```

A unique beginning of the name is enough (`tpp action minimize`). `tpp tmux next`, `tpp tmux previous` and
`tpp tmux new` run `next-tmux-window`, `previous-tmux-window` and `new-tmux-window`. `tpp action next-conversation`
and `tpp action previous-conversation` switch the Chat View to the next or previous agent conversation. TermuxPP must be on screen.

The [Chat View guide](chat-view.md) covers setup, settings and features; this section keeps the protocol details.

While TermuxPP is on screen it keeps one `/v1/events` stream open to each forwarded `tmux-harnessd` socket and
lists the agent conversations of a host from that stream, so the Chat View, the conversation switch and the
conversations list need no request. A host whose daemon has no event stream, or whose stream is down, is
asked with `GET /v1/sessions` instead. The stream also carries each conversation's title, last snippet and quick
answers (the daemon keeps them current and says so in the first frame), so the command palette needs no request
either, and the agent Live Update notification updates when they change; only a host whose daemon does not send
them is asked with `GET /v1/sessions?summary=1`.

The daemon also says how each conversation's agent looks: sessions carry the id of the agent in its config file
(`agentId`, for example `claude-work`), a `label` and a `color`, and the Chat View's header, the conversations
sheet and the palette use them instead of the bare agent name. The new conversation sheet asks a connected host for
`GET /v1/agents` and offers those agents (with their colours and the commands that start them) in place of the
built-in list; the `chat.agents` setting still overrides a field of an agent with the same id, and a host whose
daemon predates the endpoint, or that is not connected yet, shows the built-in list plus the setting. The icons stay
the app's own per agent kind: the daemon's glyph is a Nerd Font character.

### Closing conversations

Swipe a row of the conversations sheet to the left or right to close that conversation. The row follows the
finger and fades over a red layer with a trash icon and "Close" (a haptic tick and the icon's growth mark the threshold,
a fling also closes), then slides out and the list closes the gap. The swipe is horizontal only, so scrolling the
list and dragging the sheet down keep working. The app sends `POST /v1/sessions/ID/close`: the daemon kills the
agent's tmux pane (its window, when that is the only pane) and answers `{"resumable": true, "resume": TOKEN,
"label": ...}`. A snackbar "Closed NAME" with **Undo** shows for five seconds at the bottom of the window, above
the navigation bar, and can be swiped away (in every list style). Closing more conversations meanwhile keeps the
earlier ones: the snackbar says "Closed N conversations", restarts its five seconds, and Undo reopens all of
them, the last closed first. Undo sends `POST /v1/sessions/resume` with each token; the daemon opens the window
again (same tmux session, name and index when free, same directory) with the agent's resume command for that
exact conversation and its model, and the row comes back. Undo is left out when the daemon says `"resumable":
false` (it could not tell which conversation the pane held, so it does not guess), and a failed close or undo shows
the daemon's reason in a toast, the row returning on a failed close. If the sheet closes while the snackbar shows,
the snackbar moves to the bottom of the Chat View. Closing the conversation that is shown switches the Chat View to
the one that takes its place in the list, or to the empty state; undoing that close shows it again. An
older daemon without the endpoints answers 404 and the row comes back.

The Chat View's message field accepts images from the keyboard (Gboard's clipboard, stickers, GIFs) and from Paste; each becomes a staged attachment like a picked photo (thumbnail, tap to preview, × to remove, uploaded on send), and text in the same clip is pasted as usual. Other rich content such as video is not accepted.

### Reordering conversations

Press and hold a row of the conversations sheet, then drag it up or down to move it. The row lifts (a haptic tick,
a shadow and a slightly bigger card), follows the finger and the rows it passes slide aside; the list scrolls when the
finger comes near its top or bottom edge, and the sheet itself cannot be dragged down while a row is lifted. A
horizontal swipe without the long press still closes the row. The order of the list is the order of the tmux windows
on that host (the same as the tmux status line, the window picker and the sidebar), so a move reorders the real
windows: the app sends `POST /v1/sessions/ID/move` with `{"before": ID}` or `{"after": ID}` (the neighbour it was dropped
next to) and the daemon swaps the window past its neighbours, which keeps the other windows in order and creates or
kills none. The new order shows at once; when the host refuses (an older daemon answers 404, or the neighbour is in
another tmux session: 409) the rows go back and a toast gives the reason. Switching to the next or previous
conversation, and the next time the sheet opens, follow the new order.

A row only moves among the rows of its own host, and of its own tmux session: the other hosts' rows are dimmed while
a row is lifted and the dragged row stops at the edge of its host's rows. Conversations that share one tmux window
(several agent panes) move together, because the window does. With TalkBack, each row has the actions "Move up" and
"Move down" (past one window), shown where the row can move.

Tables in replies, the settings and the rest of the Chat View are described in the
[Chat View guide](chat-view.md).

### Model and background activity

Sessions also carry the `model` the agent last answered with and its `tasks`: background commands (`shell`),
monitors and subagents (`agent`), with their status (`running`, `completed`, `failed`, `killed`) and times. A
daemon that sends neither shows nothing of what follows.

- The header is one quiet row: the conversations button, the agent's avatar (a tint of its colour with its icon and
  a dot for its state), the conversation's title and under it one meta line, `host · Opus 4.7 · +12% pace`
  (parts that are not known are left out). Tapping the avatar or the text opens the conversation sheet: the title
  and host, a **Model** row, for Claude a **Permission mode** row, the agent's usage (5 h and weekly bars, the
  reset, the pace with its source) and the hooks note below. The model and mode rows open the pickers described
  below. There are no chips in the header; the old `sessions.chat.header` setting (default or compact) is gone and
  a config that still sets it is ignored.
- The model is shown as `claude-opus-4-7` as `opus 4.7`; the conversations sheet shows it
  after the agent and the project. The **Model** row opens a sheet with the models of the agent's entry in the
  host's config (`models` of `GET /v1/agents`) and a field for any other name. A choice is sent with
  `POST /v1/sessions/ID/model`; the header changes when the agent's next answer arrives. The daemon refuses while the
  agent is busy or a dialog is open (409), or for an agent it cannot switch (501), and the app shows its reason.
- Claude sessions also carry their `permissionMode` (`default`, `acceptEdits`, `plan`, `auto`,
  `bypassPermissions`) and the state of their `hooks` (`active`, `missing`, `unknown`); other agents and older
  daemons send neither, and nothing of the following shows. The conversation sheet shows the mode in
  a row with its icon ("Accept edits", "Plan mode", "Auto", "Bypass permissions"). Tapping the row opens a sheet with the five
  modes, each with a one-line description and the current one checked. A pick is sent with
  `POST /v1/sessions/ID/mode` (`{"mode": "plan"}`) while the row shows a progress spinner, and the sheet closes on
  success; the row also follows the `permissionMode` of every `session.updated`, so a change made in the terminal
  shows up. The daemon only switches while the agent is idle: it answers 409 when the agent is busy, a dialog is
  open or the mode could not be reached, and the sheet stays open and shows the reason ("Agent is busy — try
  when it's idle", or the daemon's own) and, when the daemon names it, the mode the agent ended up in (the row
  moves there). 501 means the agent has no permission modes. When `hooks` is `missing` the agent runs without its
  hook configuration and the daemon reads its status from the screen: the mode sheet says so in a line under the
  modes ("Hooks inactive — status read from the screen. Restart the agent to activate them."); restarting the
  agent (resuming the conversation) picks up the hooks.
- The header shows the **usage pace** of the conversation's agent in the meta line as `+10% pace` or `−4% pace`
  in bold. The pace is how far the agent's
  weekly usage is ahead of a linear burn, in percentage points: weekly usage minus the share of the week that has
  passed. The text is green at or under 0, amber up to +15 and red beyond; it is left out when the daemon knows no
  pace (older daemons, or no weekly numbers). Each variant counts on its own, so `claude` and `claude-work`
  (different accounts) show their own pace; the app matches the conversation's agent id (`agentId`) with the
  `agentId` of `GET /v1/usage`, which sends `weeklyPercent`, `weeklyResetAt`, `pace` and `paceSource`
  (`builtin`, the daemon's estimate, or `homeassistant`, a value from the entity its config names). The
  conversation sheet shows the agent's 5 h and weekly bars (a tick on the weekly bar marks the share of the week
  gone), the time the week resets, and the pace with its source ("estimated" or "from Home Assistant"); it opens
  with what the app knows and refreshes from the daemon. The app asks `GET /v1/usage` only while the Chat View is
  visible: when it has nothing yet, and at most once a minute while the host's event stream is not live; with a
  live stream it relies on the daemon's `usage.updated` events, which carry the same list and are sent only when
  something changed. The new conversation sheet shows the pace under each agent's usage meter ("+10% pace").
- While something runs in the background, a round button at the bottom left, above the composer, shows the count.
  Tapping it lists the running tasks and the recent finished ones, with their time. A subagent with a transcript opens it read only, with the
  same message rendering as the chat; older messages load when you scroll up
  (`GET /v1/sessions/ID/tasks/TRANSCRIPT/items`).
- The new conversation sheet shows the models of the selected agent in a row under the agents; **Default** starts
  the agent without a model flag, a model is sent as `model` of `POST /v1/sessions/new`.

## Command palette

The command palette searches everything in one place: the actions (the same ones that taps,
swipes and keys can run, plus Settings), the sessions, the tmux windows of every session and,
once you type, every setting. Every word you type must appear in an entry's name or its
description; names that start with what you typed come first. Enter or a tap runs the entry
at the top or the one you moved to with the arrow keys: it switches to the session or window,
runs the action, or opens Settings at that setting.

Open it with the `open-palette` action (bind it to a tap, a swipe, a volume key or an extra key
like any other action), with Ctrl+Alt+F on a hardware keyboard, with a Ctrl shortcut of your own
(`keyboard.shortcuts.palette: ctrl+g`; that key then no longer reaches the shell), or with
`tpp ui palette`. It opens where the other pickers do
(`sessions.picker-position`), or full screen (see above). Each entry shows an icon: the terminal
for sessions, the program running in a tmux window, the action's or the setting's own icon.

## Startup command

`sessions.startup-command` runs a command in the first terminal session: the one TermuxPP opens
when it starts without any session. It runs in your interactive login shell, so shell functions
and aliases from your shell configuration work, in the Nix guest when new sessions start there.

```yaml
sessions:
  startup-command: ssh::tmux myhost
```

Only that first session runs it. Sessions you open later (the sidebar, Ctrl+Shift+T, the palette,
`tpp session new`) and the failsafe session are plain shells. However the command ends, with an
error, an unknown command, an `exit` in it or Ctrl+C, the session goes on with a login shell, so a
broken startup command never leaves you without a terminal; fix or remove it there. When the Nix
guest is not ready yet, the first session is a plain one.

## Shortcuts

Shortcuts are scripts that you run by name. Put them in `~/.config/termuxpp/shortcuts/`
(`~/.config/termux/shortcuts/` and `~/.termux/shortcuts/` work too) and open the shortcuts picker
with the `open-shortcuts` action, with `tpp ui shortcuts` or from the command palette, which lists
them as well. Picking one runs it in a new terminal session named after it. Scripts in the Nix
guest's home run in the guest; scripts in the native Termux home run in the native shell. A name
in the guest wins over the same name in the native home. Hidden files and directories are skipped,
and a script without the executable bit gets it when it runs.
Native shortcuts can use Android commands in `/system/bin` as well as commands in the Termux prefix;
guest shortcuts use the Nix guest's normal environment. For native scripts, `#!/system/bin/sh` works
with the slim native prefix; Bash and other tools require their own installation. `--foreground` uses
the calling shell's environment instead.

A shortcut can also run in the background, without a session, like a Tasker task: put it in
`shortcuts/tasks/` (as with Termux:Widget), or say so in the script itself with a comment in its
first ten lines. The comment wins over the directory, so `# termuxpp: foreground` keeps a script of
`tasks/` in a session. A toast tells when a background shortcut starts and how it ended.

Add `metadata.yaml` in a shortcuts directory to give its scripts display names, descriptions and icons:

```yaml
deploy-blog:
  name: Deploy blog
  description: Build and publish the blog
  icon: rocket
  shell-after: true
tasks/sync:
  name: Sync notes
  icon: icons/sync.png
```

Keys are paths relative to that shortcuts directory. Built-in icons are `rocket`, `sync`, `refresh`,
`terminal`, `folder`, `download`, `web`, `git` and `settings`; alternatively use a relative PNG or
WebP path. Invalid icons use the default icon. The filename remains the identifier for `tpp shortcuts
run` and `cat`; search matches both. Each directory supplies metadata for its own scripts, so a guest
shortcut that takes precedence uses the guest's metadata. Changes appear when reopening the picker.
Invalid YAML is logged and scripts remain usable with their filenames.
Session shortcuts finish when the script exits. Set `shell-after: true` to open a shell after it
finishes; this setting has no effect on background tasks. Successful finished sessions close normally,
while failed sessions on phones retain their output.
The `tpp --json shortcuts list` response keeps `name` as the filename and adds `display_name`,
`description`, `icon` (the latter two are null when unset) and `shell_after`.

```sh
#!/usr/bin/env bash
# termuxpp: background
rsync -a ~/notes/ backup:notes/
```

```sh
mkdir -p ~/.config/termuxpp/shortcuts
printf '#!/usr/bin/env bash\ncd ~/src/blog && git pull && make deploy\n' > ~/.config/termuxpp/shortcuts/deploy-blog
tpp ui shortcuts --search blog
```

From a shell, `tpp shortcuts` lists them and runs one by name; `--foreground` runs it right in the
current terminal, so its output shows there and its exit status is the command's:

```text
tpp shortcuts                       # list: name, session or background, guest or native, path
tpp shortcuts run deploy-blog       # as the shortcut asks: a new session or the background
tpp short deploy-blog --foreground  # here, in this terminal
tpp shortcuts run sync --background -- --dry-run   # arguments after --
tpp shortcuts cat deploy-blog       # print the script
```

**Settings → Services → Shortcuts** lists them, with where each one runs, and explains the setup.
`sessions.pickers.shortcuts.fullscreen` opens the picker full screen.

## Terminal appearance

Open **Settings → Display** to preview and select a
color scheme and a font. **Use configuration files** follows the file lookup
order below, starting in the ready Nix guest's home when available. **Default**
selects the built-in appearance. Selecting a preset or **Default** overrides
the files for that setting without writing to either home directory. Font
presets use the selected face for all styles, with bold and italic derived by
the renderer. Palette changes apply to open sessions when you return to the
terminal.

## Settings file

The settings live in `~/.config/termuxpp/config.yaml`, grouped by topic. The
[config.yaml reference](config-yaml.md) lists every setting with its type,
default and accepted values, and the former names that are still read. For
example:

```yaml
appearance:
  night-mode: true
sessions:
  picker-position: terminal
sidebar:
  style: rounded
extra-keys:
  keys:
    - [ESC, {key: /, popup: BACKSLASH}, HOME, UP, END, PGUP]
    - [TAB, CTRL, ALT, LEFT, DOWN, RIGHT, PGDN]
gestures:
  tap:
    double:
      action: open-sidebar
```

The **Properties** screen groups the settings like the file, and the search
in Settings finds a setting by its title or its path. When you change a setting there, the app edits only that
setting and keeps the rest of the file, comments included. Unknown paths are
ignored, logged and listed on screen. This page names settings by their path
in `config.yaml`.

## Configuration files

Keep `config.yaml`, `colors.properties`,
and the terminal fonts under `~/.config/termuxpp`. The optional fonts are
`font.ttf`, `font-italic.ttf`, `font-bold.ttf`, and `font-bold-italic.ttf`.
The app accepts symlinked fonts. The settings file must be a regular file.

Appearance files are looked up in `~/.config/termuxpp`, `~/.config/termux`
and `~/.termux`, in that order. Lookup is per file. `XDG_CONFIG_HOME` does
not change these paths. See [Built-in integrations](integrations.md) for script locations.

Run `tpp settings reload` after editing a file. In native sessions, TermuxPP's
adapted `termux-tools` also reads `shell` and `motd.sh` in the same
directory order. A custom `motd.sh` can override the welcome message.

## Setting previews

The cursor shape and blink rate, terminal margins, feedback position, and extra-key
style, appearance and toolbar height settings show a preview while you edit.
Accent color and night mode show a sample interface. Action pickers for terminal
taps, swipes, and volume buttons show a miniature terminal that previews the
selected action. Tap the preview to replay it. The bell setting has a **Try bell**
button. Changes take effect after you save.

## Sidebars

A swipe from an edge of the screen opens a sidebar. **Settings → Properties →
Sidebar** has a setting for each edge, once for the terminal and once for the
Chat View:

```yaml
sidebar:
  terminal:
    left: list
    right: off
  chat:
    left: list
    right: off
```

These are the defaults. The values are:

- `list`: everything in one list: the agents by state, then the terminals with
  their other tmux windows (or Zellij tabs). See [Groups](#groups-of-the-list).
- `rail`: the terminals on a rail at the edge, the windows of the chosen one
  beside it. A red dot marks a terminal with an agent that waits.
- `classic`: the sidebar that the other `sidebar` settings describe, see
  [below](#tmux-sidebar-layout).
- `conversations`: the Chat View's conversations list. Chat View only.
- `off`: none.

In `list` and `rail`, agents show what they are doing under the name when the
host runs tmux-harness. The switch at the bottom goes between the Chat View and
the terminal. In the Chat View the rows are conversations, including those on
hosts without a terminal here. A host counts once however
many terminals are attached to it: while its tmux-harness is connected, only the
conversations that reports are listed, so a terminal that lost its connection
adds no old ones. Hold a row, a terminal's name or its button
on the rail for the terminal's actions (rename, move, end). **+** starts a
session (hold it to name the session) or, in the Chat View, a conversation;
**+** beside the title of the rail opens a tmux window.

### Groups of the list

The agents stand below their state, in the same order as in tmux-harness's web
UI: **Needs you**, **Failed**, **Working**, **Done**, **Idle**. Each heading has
the state's icon and colour and says how many there are; a state that nobody is
in has none. A row shows its host or terminal (when there are several), what the agent said last and
how long it has been in its state.

- Below **Needs you** are cards with what the agents ask. A plain approval can be
  allowed right there; **Open** and **Answer** go to the agent.
- Pinned conversations come first in their group, then those that were dragged into an order in
  the web UI. The rest of **Needs you** and **Working** has the longest there
  first, so a row that joins moves none above it; the other groups have the newest first.
- While a finger is on the list nothing in it moves. What changed meanwhile shows
  when the finger is lifted.
- Tap a heading to fold its group, and again to unfold it. The app remembers it.

After the agents come, in the Chat View, the [shelf](chat-view.md#shelf), **On this
device** (terminals of the app without tmux) and **Terminals** (tmux windows
without an agent, folded at first); choosing one of those goes to the terminal.
In the terminal, each terminal has a heading of its own for its windows without
an agent, and those without tmux are below **Other terminals**. The rail groups the
conversations of the chosen host the same way in the Chat View; in the terminal it has the windows in
the order of tmux.

An open keyboard is put away before a sidebar slides in, and comes back when the
sidebar closes.

`sidebar.right.enabled: true` from before still opens the classic sidebar at the
right edge of the terminal, unless `sidebar.terminal.right` is set.

## tmux sidebar layout

This section is about the `classic` sidebar. Open **Settings → Properties →
Sidebar → Classic: tmux window layout** or set `sidebar.layout` in
`config.yaml`. The layout applies when a sidebar shows both terminal sessions
and tmux windows.

- `nested` (default) shows tmux windows below their terminal. Hold the terminal
  row to collapse or expand the windows, or to open the window picker.
- `drill-down` opens a second sidebar level for one terminal's tmux windows.
- `modes` adds a switch between the terminal list and tmux windows grouped
  by terminal.

After editing the file, run `tpp settings reload`. Open the sidebar while a
tmux attachment is active to see its windows. The highlight follows the active
tmux window, including when you switch with a keyboard shortcut.

**Highlight style** marks the active tmux window and the
current terminal session with either a subtle outline (plus an accent dot
or number badge) or a filled rounded accent pill. Set
`sidebar.style: rounded` (default) or `subtle`.

Choose whether each classic sidebar shows terminal sessions,
tmux windows, the **New session** button, and the **Keyboard** button.
A sidebar with tmux windows on and terminal sessions off shows windows
for the current terminal session.

The left one defaults to all four items on, the right one to tmux windows only.

Both the layout and style dialogs show a preview before you save.

The session picker and the tmux window picker use the same rows as the
sidebar. With the `nested` layout, the session picker lists each terminal's
tmux windows below it, unless you collapsed them in the sidebar. With the
other layouts, or for collapsed windows, it shows a **tmux windows ›** row
that opens the window picker. The window picker uses the configured style.

## Picker position

**Settings → Properties → Sessions → Picker position** decides where
the session picker and the tmux window picker open:

- `top` (default) at the top of the screen,
- `center` in the middle of the screen,
- `terminal` in the middle of the terminal view, which stays above the
  keyboard while it is shown.

You can also write `sessions.picker-position: terminal` in
`config.yaml` and run `tpp settings reload`.

## Terminal feedback position

Use **Settings → Properties → Appearance → Message position** to move
short terminal messages such as the session number. The default is
`top-center`. The nine values are `top-left`, `top-center`, `top-right`,
`center-left`, `center`, `center-right`, `bottom-left`, `bottom-center`, and
`bottom-right`. You can also write `appearance.toast-position: top-right` in
`config.yaml` and run `tpp settings reload`.

## Tap and swipe actions

Bind a two- or three-finger swipe under **Settings → Properties → Gestures**.
Each finger count has separate up, down, left, and right bindings. Move the
fingers together and lift to run the assigned action. By default, swiping down
with two fingers opens the TermuxPP window picker for the current tmux
attachment. The other seven swipes are unbound. Set
`gestures.swipe.two-finger.down.action: none` to disable that binding.
Pinch-to-zoom continues to work.

For example, set these in `config.yaml`:

```yaml
gestures:
  swipe:
    two-finger:
      left:
        action: next-session
    three-finger:
      up:
        action: open-sidebar
```

Use the corresponding `keys` or `command` setting for `send-keys` or
`run-command`, just as for taps and extra-key swipes.

Custom taps, extra-key swipes, and volume-button actions show visual feedback
by default. Turn **Gesture feedback** off in **Settings → Properties →
Gestures**, or set `gestures.animations: false` in `config.yaml`.
The assigned actions still run. Choose **Feedback effect** in the same
settings group to select `soft-flash` (default), `touch-ripples`, `edge-glow`,
`light-sweep`, `touch-bloom`, or `corner-brackets`. You can also set, for
example, `gestures.feedback.style: touch-ripples` in `config.yaml`.
Ripples and bloom start at the tap location; other actions use the terminal center.
The pill shows icons before the name, such as the tmux or terminal glyph with an arrow or a plus. It names
what the gesture will do: a tmux window switch that falls back to a session switch, or creates a window,
says so. It is green when the gesture runs, and not when there is nothing to do. [Pill names and
icons](#pill-names-and-icons) can be changed.

Choose **Feedback position** to place the gesture action pill at any of
the nine terminal positions. Its default is `bottom-center`; it is independent
of `appearance.toast-position`. For example, set
`gestures.feedback.position: top-right` in `config.yaml`.
When Android animations are disabled, the action label remains visible briefly
without an animated effect.

| Setting (under `gestures`) | Gesture | Default |
| --- | --- | --- |
| `tap.single.action` | One finger tap on the terminal | `show-keyboard` |
| `tap.double.action` | Two quick taps in a row | `none` |
| `tap.triple.action` | Three quick taps in a row | `none` |
| `tap.triple.focus-title` | Regular expression for a running session to focus before trying the triple-tap action | unset |
| `extra-keys.swipe.right.action` | Swipe on the normal extra keys row, finger moving to the right (see below) | `none` |
| `extra-keys.swipe.left.action` | Swipe on the normal extra keys row, finger moving to the left (see below) | `next-session` |
| `chat.swipe.left.action` | Swipe over the messages of the Chat View, finger moving to the left (see below) | `next-conversation` |
| `chat.swipe.right.action` | Swipe over the messages of the Chat View, finger moving to the right (see below) | `previous-conversation` |
| `extra-keys.long-swipe.right.action` | Longer swipe to the right | `none` |
| `extra-keys.long-swipe.left.action` | Longer swipe to the left | `none` |

`sessions.command-context` selects the shell environment of command actions
(default `session`, see [Running commands](#running-commands)).

The gesture keys are independent and active at the same time. Valid values, case-insensitive:

| Value | Action |
| --- | --- |
| `none` | Do nothing. |
| `show-keyboard` | Show the soft keyboard. If it is already visible nothing changes. |
| `toggle-keyboard` | Hide the soft keyboard if it is visible, otherwise show it. Before Android 6 the visibility cannot be read and this only shows it. |
| `hide-keyboard` | Hide the soft keyboard. If it is already hidden nothing changes. |
| `next-session` | Switch to the next session, wrapping around. With one session, creates a new one if `sessions.create-on-single-session-switch: true`. |
| `previous-session` | Switch to the previous session, wrapping around. With one session, creates a new one if `sessions.create-on-single-session-switch: true`. |
| `new-session` | Open a new terminal session and switch to it, like the **New** button. |
| `toggle-text-input` | Switch the extra keys toolbar to its text input, or back to the extra keys. Does nothing while the toolbar is hidden. |
| `show-extra-keys` | Show the extra keys toolbar. If it is already visible nothing changes. |
| `hide-extra-keys` | Hide the extra keys toolbar. If it is already hidden nothing changes. |
| `toggle-extra-keys` | Hide the extra keys toolbar if it is visible, otherwise show it. The choice is remembered like the Keyboard button's long press. |
| `open-left-sidebar` | Open the left sidebar. The existing `open-sidebar` binding also opens this side. |
| `open-right-sidebar` | Open the right sidebar when there is one. |
| `open-session-switcher` | Open a compact picker with the current session selected, plus New session, Keyboard and Settings actions. |
| `open-tmux-switcher` | Open the TermuxPP window picker for the current terminal’s local or remote tmux attachment. |
| `next-tmux-window` | Switch the current terminal’s tmux attachment to the next window, wrapping around. Needs the [tmux plugin](tmux-plugin.md) or `tpp tmux attach`; without tmux windows it runs `sessions.tmux-window-fallback.next.action` (default `none`), for example `next-session`. With a single window it creates a new one if `sessions.create-tmux-window-on-single-window-switch: true`. |
| `previous-tmux-window` | Switch the current terminal’s tmux attachment to the previous window, wrapping around, like `next-tmux-window`, with `sessions.tmux-window-fallback.previous.action` without tmux windows. |
| `new-tmux-window` | Create a window in the current terminal’s tmux attachment. Needs the current [tmux plugin](tmux-plugin.md) or `tpp tmux attach` on the host. |
| `open-palette` | Open the command palette: search actions, sessions, tmux windows and settings. |
| `open-shortcuts` | Open the shortcuts picker: run a script of `~/.config/termuxpp/shortcuts/`. |
| `toggle-chat-view` | Toggle the native Chat View overlay for the active coding agent (served by [tmux-harnessd](https://github.com/pschmitt/tmux-harness)). |
| `next-conversation` | Switch the Chat View to the next agent conversation of all connected hosts, in the order of its conversations list (by host, then tmux window), wrapping around. A closed Chat View opens on the conversation after the one it would have opened on. |
| `previous-conversation` | Switch the Chat View to the previous agent conversation, like `next-conversation`. |
| `open-menu` | Open the terminal menu, the bottom sheet that a long press on the terminal and then "More..." opens (Extract URL, Share transcript, Autofill, Reset, Kill process, Style, Settings and so on). It never touches the soft keyboard. |
| `minimize-extra-keys` | Minimize the extra keys into a floating bubble at the bottom right of the terminal. Drag the bubble to move it; it settles on the nearer side edge and keeps its place. A tap brings the extra keys back, together with the soft keyboard when `extra-keys.auto-hide` shows them only with it. |
| `font-size-up` | Increase the terminal font size by one step, like pinching out. It never touches the soft keyboard. |
| `font-size-down` | Decrease the terminal font size by one step, like pinching in. It never touches the soft keyboard. |
| `voice-input` | Dictate with Android's speech recognizer and paste the transcript into the current session, without submitting it. Running it again while it listens stops listening. See [Voice input without the keyboard](termuxpp-differences.md#voice-input-without-the-keyboard). |
| `send-keys` | Send keys to the terminal, like Escape or Ctrl+L, given by the matching `*-keys` key (see below). |
| `run-command` | Run the matching `*-command` text in a new visible terminal session. See [Running commands](#running-commands). |

A missing or empty key uses its default. A value that is not listed is logged and the default is
used. The soft keyboard flags that disable the keyboard always win: `show-keyboard`,
`toggle-keyboard` and `hide-keyboard` do nothing while it is disabled, the other actions still work.

When a triple-tap action is configured, `gestures.tap.triple.focus-title` can
match the title reported by a program such as tmux. A match focuses that
session. If the current session matches, it stays selected. If no active
session matches, the configured action runs. For example, combine a title
pattern with `send-keys` and a shell shortcut that starts the desired program.

A recognized custom tap, volume-button action, or extra-keys swipe briefly
shows the action in a pill above the keys. The ordinary single tap to show
the keyboard skips confirmation. Motion follows Android's animator duration
scale.

### Pill names and icons

**Pill names and icons** in the gesture settings, or `gestures.feedback.pills` in `config.yaml`, changes what
a pill shows. Pills are named after an action, or after an outcome: `new-tmux-window`, `not-in-tmux`,
`only-one-tmux-window`, `only-one-session` and `focus-session`. Each takes a `label` and an `icon`:

```yaml
gestures:
  feedback:
    pills:
      next-tmux-window:
        label: Next
        icon: tmux next
      new-tmux-window:
        icon: "★"
      next-session:
        icon: none
```

`icon` is a space-separated list of the names `tmux`, `terminal`, `next`, `previous`, `add`, `switch`,
`keyboard`, `sidebar`, `menu`, `search`, `zoom-in`, `zoom-out`, `mic` and `bolt`. Any other text is drawn as a
glyph in the terminal font, so Nerd Font glyphs work with a Nerd Font. `none` shows no icon. What is left out
keeps its default.

## Sending keys

The action `send-keys` sends keys to the current terminal session, as if they were typed. Every
gesture binding has a `keys` setting next to its `action` that says which keys to send, for example
`gestures.tap.double.keys` or `gestures.extra-keys.swipe.left.keys`.

## Running commands

Select `run-command` for a tap or swipe, then set the `command` next to its `action`, for example
`gestures.tap.triple.command` or `gestures.extra-keys.swipe.right.command`.

Commands open a new visible terminal session and leave the current program alone. The command is
interpreted by the selected shell, then the session stays open at a shell prompt so you can inspect
output and continue working. Arguments are passed as separate process arguments up to the shell;
the command text itself is one shell `-c` argument, so quoted spaces and shell syntax are kept
intact.

`sessions.command-context` selects the shell environment:

* `session` follows `sessions.nix.enabled`, the setting used by ordinary new terminal sessions.
* `nix` always enters the managed Nix guest. If it is not provisioned, the app reports that and
  does not silently run the command in the outer shell.
* `outer` runs in the native Termux prefix.

An unset or blank command makes its `run-command` action do nothing. Commands are trusted shell
code stored in `config.yaml`; do not put credentials or other secrets in command text. The
app redacts command values from its property and execution logs. Use a script that reads runtime
secrets when a command needs them.

Extra-key buttons can run commands too. Use a command object instead of `key` or `macro` in the
`extra-keys` JSON, with an optional label:

```yaml
extra-keys:
  keys: [["ESC", {"command": "nix develop", "display": "DEV"}]]
```

The same `sessions.command-context` applies. A command button cannot also send a key or macro; it
can be used as a popup button in the same way as a regular key.

In the extra-keys editor, **Long-press key** assigns an alternate key to a hold.
For example, `{key: CTRL, hold: SHIFT}` keeps Ctrl on tap, locks Ctrl on
double-tap, and arms Shift for the next key on hold. The key label changes to
Shift while it is armed. Tap the displayed Shift once to return to Ctrl, or
double-tap it to lock Shift. A tap releases locked Shift. A `popup` entry
still handles the swipe up separately.

The keys are written exactly like the `macro` of an extra keys button in `extra-keys`, so what works
there works here:

* Keys are separated by whitespace and sent in order.
* The names of the extra keys row: `ESC`, `TAB`, `ENTER`, `SPACE`, `UP`, `DOWN`, `LEFT`, `RIGHT`,
  `HOME`, `END`, `PGUP`, `PGDN`, `INS`, `DEL`, `BKSP` and `F1` to `F12`, and the aliases of the row
  such as `ESCAPE`, `RETURN`, `PAGEUP`, `DELETE`, `BACKSPACE`. Names are upper case, as in the extra
  keys.
* `CTRL`, `ALT`, `SHIFT` and `FN` apply to the next key only and have to be followed by one. `CTRL l`
  is Ctrl+L, `CTRL ALT x` is Ctrl+Alt+X. `CONTROL` and `SHFT` are accepted too.
* Any other word is typed as text, a character at a time. `ESC :wq ENTER` sends Escape, the
  characters `:wq` and Enter. A space has to be written `SPACE`, since spaces separate the keys.
* The words of the row that are not terminal input (`KEYBOARD`, `DRAWER`, `PASTE`, `SCROLL`) are not
  accepted. Nothing is ever run as a command, only terminal key input is sent.

If the keys key is missing, blank or invalid (for example a `CTRL` with no key after it), the problem
is logged and the gesture does nothing, as if its action were `none`. That also means that nothing is
animated or consumed for the swipe, and that taps do not wait for it. The keys keys are ignored for
every other action.

Each key is sent with its own modifiers, so no modifier stays pressed after the gesture. The `CTRL`
or `ALT` button of the extra keys row is different: when it is latched at the time of the gesture it
applies to the first key that is sent and is released, as it would for any key typed.

A tap that only sends keys does not show the soft keyboard. Combine it with another gesture if you
want both.

## How taps are told apart

A double tap must not also run the single tap action, and a triple tap must not also run the double
tap action. TermuxPP therefore acts on a tap count only when no further tap can follow:

* A tap that reaches the highest count that has an action acts at once. With a triple tap action
  configured, the third tap acts immediately.
* A lower count waits until the time for the next tap has run out (the system double tap timeout,
  about 300 ms after the press), and then acts. With a double tap action configured, the single
  tap acts after that wait.
* While no double or triple tap action is configured, the single tap acts exactly as before, with
  the latency of the system's confirmed single tap, and nothing else changes.

Taps have to follow each other within the system double tap timeout and close to one another. A
press that moves (scrolling, text selection), a long press, a second finger and taps from an
external mouse are never counted, and drop a tap that was waiting. With a terminal application that
uses the mouse (for example tmux with `mouse on`), every tap is still forwarded to it as a click
at once, as before, in addition to the configured action.

## Chat View swipe

A clearly horizontal swipe over the messages of the Chat View runs an action, by default the switch to the
next conversation (finger moving to the left) or the previous one (finger moving to the right), over the
conversations of all connected hosts and wrapping around. Like the other gestures, the settings take
any action, with `gestures.chat.swipe.left.keys` and `gestures.chat.swipe.left.command` (and `right`) for
`send-keys` and `run-command`; `none` turns a direction off.

The action runs when the finger is lifted after moving at least 40 dp sideways, at least twice as far as up or
down. Vertical scrolling, taps on links and file paths and text selection keep working: a swipe that starts
on a code block that can still scroll that way scrolls the block, and a gesture held longer than a long
press is never a swipe.

## Chat View composer completions

The Chat View composer completes while you type, for every agent (Claude,
Claude Work, Codex, OpenCode, Antigravity). A compact list of at most six rows
opens above the field; it scrolls, does not take the keyboard from the field,
and a tap on a row completes. Back, a space or moving the caret away closes it.
The daemon (`tmux-harness`, `GET /v1/sessions/ID/complete`) fills it; with an
older daemon no list opens.

- **`@`** at the start of a word lists the files and directories of the
  conversation's working directory (`.gitignore` is respected), narrowing as
  you type. A file is inserted as `@path `; a directory as `@dir/` and the list
  stays open for its content. `me@host` does not complete.
- **`/`** at the very start of the prompt lists the agent's commands and
  skills with a one-line description and a badge (*skill*, *command* for your
  own files, *built-in*). After a blank only skills are listed.

What a choice inserts is the agent's own syntax: `/name` for Claude,
OpenCode commands and Antigravity. Codex runs skills as `$name`, which the app
shows as `/name`; the prompt goes to the pane as `$name`, and a `$name` that
comes back from the pane (a draft typed at the desktop) is shown as `/name`
again (unless a Codex command has the same name, then `$name` stays). OpenCode
has no slash command for skills; choosing one inserts "Use the skill `name`: ".

The lists are read from the agent's own directories (skills, commands,
prompts, plugins) on the host, see the daemon's design document.

## Extra keys swipe

Deliberate swipes over the normal extra keys row run actions in both directions. They are named by
the direction the finger moves, like the terminal swipes.

| Setting | Finger moves | Default |
| --- | --- | --- |
| `gestures.extra-keys.swipe.right.action` | left to right | `none` |
| `gestures.extra-keys.swipe.left.action` | right to left | `next-session` |

Once a horizontal swipe is detected, the row follows it slightly and a pill above the keys names
the pending action, with its icon. The pill turns green when the swipe reaches the activation distance (a fifth
of the row's width, at least 64 dp). Release to run the highlighted action, or move back below
the threshold to cancel. The keys under the finger are released without being pressed. Tapping, holding
and repeating keys, the swipe-up popup and vertical scrolling of the row keep working.

`gestures.extra-keys.key-weight` (0 to 100, default 60) sets how heavy a key feels when you fling it: the higher,
the less it follows the finger. `gestures.extra-keys.row-weight` (0 to 100, default 0) does the same for the
row when you swipe it. 100 keeps them still.

Keys move for their gestures, unless `extra-keys.animation` is `off`: a key with a bound fling follows the
finger a little and springs back, the swipe-up popup and the long-press menu pop out of the key, and a long
press that takes effect gives the key a short swell.

A key does not show its press effect at once while the row has a swipe bound: it waits for the tap
timeout, so that a swipe does not look like a key press. A shorter tap shows the effect on release.

### Long swipes

`gestures.extra-keys.long-swipe.right.action` and `gestures.extra-keys.long-swipe.left.action` add a second action to
a direction, run by a swipe further than the long swipe distance:
`gestures.extra-keys.long-swipe.distance` percent of the row's width (30 to 95, default 70), and at
least twice the swipe distance. Both are unset by default. The pill changes to the long-swipe
action and gives a tick when it reaches that threshold.

The preview is available with `gestures.animations` off. The row stays still and successful
gestures skip confirmation in that mode. Example:

```yaml
gestures:
  extra-keys:
    long-swipe:
      right:
        action: new-session
```

## Volume buttons

The two volume buttons can run the same actions. They are configured under `keyboard.volume` in
the same file:

| Setting | Button | Default |
| --- | --- | --- |
| `keyboard.volume.up.action` | Volume up | `modifier` |
| `keyboard.volume.down.action` | Volume down | `modifier` |
| `keyboard.volume.up.keys` | The keys that volume up sends with `send-keys` | none |
| `keyboard.volume.down.keys` | The keys that volume down sends with `send-keys` | none |

The two buttons are independent. Valid values of the action keys, case-insensitive, are `modifier`
and every action of the table above except `run-command` (`none`, `show-keyboard`, `toggle-keyboard`,
`hide-keyboard`, `show-extra-keys`, `hide-extra-keys`, `toggle-extra-keys`, `minimize-extra-keys`,
`next-session`, `previous-session`, `open-left-sidebar`, `open-right-sidebar`, `open-session-switcher`, `open-tmux-switcher`, `next-tmux-window`, `previous-tmux-window`, `new-tmux-window`, `open-menu`, `open-palette`, `open-shortcuts`, `toggle-chat-view`, `next-conversation`, `previous-conversation`, `font-size-up`, `font-size-down`,
`voice-input`, `send-keys`).
The `*-keys` keys are written as described in "Sending keys".

* `modifier` is the default and the behaviour without any configuration: while the button is held,
  volume down is a virtual Ctrl key and volume up is a virtual Fn key (Fn plus a letter or digit
  gives arrows, Page Up and so on), and the system volume does not change. Note that a plain press
  of a volume button does not change the font size by default, the font size is changed by
  pinching or by the `font-size-up` and `font-size-down` actions.
* `none` gives the button back to Android: it changes the system volume as in any other app.
* Any other action replaces the modifier role of that button and runs when the button is pressed.
  The button is consumed, so the system volume does not change either, also when the button is
  released.
* The action runs once for each press and never on release. A held button auto repeats, and only
  `font-size-up` and `font-size-down` repeat with it, so that holding the button keeps growing or
  shrinking the text. Every other action (a session switch, the sidebar, the menu, the keyboard,
  keys) runs once however long the button is held.
* The soft keyboard flags that disable the keyboard win as for every other gesture: `show-keyboard`,
  `toggle-keyboard` and `hide-keyboard` do nothing while it is disabled, the other actions still work.
* `send-keys` without a usable `keyboard.volume.up.keys` or `keyboard.volume.down.keys` is logged and does nothing,
  as if the action were `none`, which gives the button back to the system volume.
* A value that is not listed is logged and `modifier` is used.
* `keyboard.volume.mode: volume` still wins over everything: both buttons then always
  change the system volume and these keys are ignored.
* Volume buttons of a full external (alphabetic) keyboard are never taken over, they stay with
  the system.
* A change takes effect after `tpp settings reload`. A button that is held at that moment is not
  left stuck as a modifier.

## Locking a modifier

The modifier keys of the extra keys row (`CTRL`, `ALT`, `SHIFT`, `FN`) have three ways to be used:

| Gesture on the modifier | Result |
|-------------------------|--------|
| Tap | Applies to the next key only, then it is released (unchanged) |
| Double tap | Locked: it applies to every key until you tap it again |
| Long press | Locked, the same as a double tap (unchanged). Long press again to release |

The second tap of a double tap has to follow within the system double tap timeout, otherwise
it releases the modifier like before. For example, double tap `CTRL` and type `d` twice to send
`Ctrl+D` twice. A locked modifier keeps the active colors of a latched one. This is not
configurable and has no effect on other keys like `ESC`.

## Example

```yaml
gestures:
  tap:
    # Optional: keep the default single tap (show-keyboard) or turn it off with none
    single:
      action: show-keyboard
    # Double tap hides the keyboard when it is visible and shows it otherwise.
    # Alternatively toggle-text-input opens the text input of the extra keys toolbar.
    double:
      action: toggle-keyboard
    # Triple tap opens the sidebar; open-menu would open the terminal menu instead,
    # the one that a long press opens.
    triple:
      action: open-sidebar
  extra-keys:
    swipe:
      # Optional: swipe the extra keys row to the right to go to the previous session
      right:
        action: previous-session
```

Sending keys:

```yaml
gestures:
  tap:
    double:
      action: send-keys
      keys: ESC
    triple:
      action: send-keys
      keys: CTRL l
  extra-keys:
    swipe:
      right:
        action: send-keys
        keys: ESC :q ENTER
```

Volume buttons:

```yaml
keyboard:
  volume:
    # Volume up grows the text, volume down shrinks it (hold to keep going)
    up:
      action: font-size-up
    down:
      action: font-size-down
    # Alternatively: volume up switches to the next session (next-session) and
    # volume down sends Escape (action: send-keys, keys: ESC); none keeps the
    # system volume.
```

Run `tpp settings reload` after editing the file. Stock Termux reads
`termux.properties` and does not understand `config.yaml`.

## Extra-key appearance

**Font** under **Settings → Properties → Extra keys** sets the font used
for the toolbar and its key previews. In YAML, set `extra-keys.font` to `system`
(default), `google-sans` (Gboard's font: the system's Google Sans on a Pixel, the bundled
Google Sans Flex elsewhere), `terminal` (match the terminal font), `monospace`, or `serif`.
`extra-keys.font-weight` sets how heavy the labels are, from 100 to 900: 400 is regular,
500 medium (like Gboard), 700 bold; unset keeps the font's own weight. Long-press menus draw
their items at least at medium weight, like Gboard's. The bundled Google Sans Flex has a real
cut for every weight.

In **Extra keys → Layout**, tap a key to edit its optional display label. Custom
labels preserve their case. In YAML, use `display` for the main key,
`hold-display` for a long-press key, or `popup.display` for a swipe-up key.
Each key also accepts `text-color` and `background-color` in hexadecimal.
Leave these blank in the editor to use the theme. Pressed and latched keys
still follow the active key colors.

```yaml
extra-keys:
  font: terminal
  keys: [[{key: CTRL, display: Ctrl, hold: SHIFT, hold-display: "⇧"}, TAB]]
```

`extra-keys.height` scales the height of every extra keys row, from 0.4 to 3 times the
normal height. `extra-keys.compact: true` lowers the rows further to three quarters of that, for a
denser toolbar. It is off by default.

```yaml
extra-keys:
  compact: true
```

`extra-keys.compact: custom` sets every row to exactly `extra-keys.row-height` dp, a whole number
from 16 to 120 (default 28); `extra-keys.height` does not apply then. A normal row is 37.5 dp high.

```yaml
extra-keys:
  compact: custom
  row-height: 32
```

`extra-keys.auto-hide: true` shows the extra keys only while the soft keyboard is visible: when the
keyboard hides (the Back key, a gesture, a hardware keyboard), the extra keys hide with it, and they
come back with the keyboard. Hiding the extra keys with the toolbar toggle still hides them until
you show them again. It is off by default.

`extra-keys.hide-after` hides the extra keys after that many seconds (1 to 300) without activity:
no touch on them and no typing. They come back as soon as you type, the keyboard opens, the app
returns to the screen, or the `show-extra-keys` or `toggle-extra-keys` action runs; then the timer
starts over. This hiding is not remembered, unlike the toolbar toggle, and it works together with
`extra-keys.auto-hide`.

`extra-keys.restore-on-tap: true` restores hidden extra keys on a single terminal tap,
in addition to the configured tap action. It is off by default. With `auto-hide`,
the row still appears only while the soft keyboard is visible. Taps on links and
mouse clicks keep their usual behavior; double and triple taps keep their actions.

```yaml
extra-keys:
  hide-after: 10
```

```yaml
extra-keys:
  auto-hide: true
```

Choose **Press animation** in **Settings → Properties → Extra keys** and
tap a preview key to try it. In YAML, set `extra-keys.animation` to
`key-preview` (default), `key-bubble`, `press-in`, `pop`, `lift`, or `off`. Key preview shows
an enlarged label above the pressed key. Key bubble uses a compact round preview close to the key.
Off keeps the pressed-key color.

| Setting | Applies to | Theme default |
| --- | --- | --- |
| `extra-keys.active.text-color` | Text of an active (tapped, or locked by a long press) special button: `CTRL`, `ALT`, `SHIFT`, `FN` | `#FF0000` (red) |
| `extra-keys.active.background-color` | Background of any extra key while it is pressed, of the swipe-up popup key and, when this key is set, of an active (latched or locked) special button | `#9E9E9E` (grey) while pressed; no fill for latched keys |
| `extra-keys.corner-radius` | Corner radius in dp of the backgrounds of all extra keys (pressed, latched and popup) | `0` / theme (square) |

The value is `#RGB`, `#RRGGBB` or `#AARRGGBB` (alpha first, like Android), case-insensitive. A
value that is present but invalid is logged and ignored.
Inactive buttons follow the theme unless the key defines its own text or background color.

Without `extra-keys.active.background-color` a latched `CTRL`/`ALT` only changes its text
color, as before. With it, the latched key also gets that background, which stays filled until the
key is unlatched (it is not reset when the finger is lifted).

`extra-keys.corner-radius` is a plain decimal number of dp from `0` to `32`, for example
`8` or `6.5`. Signs, units, exponents, `NaN` and values above `32` are invalid, logged and ignored
(the theme shape is used). Only the drawn background is rounded: the touch area of every key stays
the full grid cell. A radius above half the key height makes a pill.

```yaml
extra-keys:
  active:
    text-color: '#D8B4FE'
    background-color: '#3B1D6A'
  corner-radius: 8
```

**Extra keys theme** selects the default toolbar appearance or **Rounded (Gboard-inspired)**,
which gives unstyled keys rounded, spaced caps and picks a light or dark palette with the app.
On Android 14 and later its colors come from the system's Material You palette, the tokens Gboard's
default theme uses: keys in `surface_bright` on `surface_container`, and Escape and the four arrow
keys in `secondary_container` like Gboard's function keys. Pressed and latched keys and the chosen
long-press menu item use the `primary` accent. Earlier versions use Gboard's static palette.
**Extra keys row background color** sets the color behind the keys. A custom background,
corner radius, active color, or per-key color takes precedence over the theme.

```yaml
extra-keys:
  theme: rounded
  background-color: "#191920" # optional; the theme follows the system palette
```

In **Extra keys → Edit layout**, open a row’s menu and choose **Columns in this row**.
New slots appear as faint spacers (␣) in the editor and stay blank in the terminal until assigned a key.
In YAML, each list under `extra-keys.keys` is a row, and each entry is one column.
An empty string reserves a blank slot.

**Fling left key**, **Fling right key**, and **Fling down key** assign a key to a movement
that starts on that keycap. The direction follows the finger. The fling runs when the finger goes
up at least about 18dp away in that direction, at any speed; moving back toward the start calls it
off. A configured horizontal fling takes priority over the row swipe when the gesture starts there.
Tap, hold, and swipe up keep their respective bindings.

```yaml
extra-keys:
  keys:
    - [{key: LEFT, fling-left: HOME}, {key: DOWN, fling-down: PGDN}, {key: RIGHT, fling-right: END}]
```

A key, or any of its gestures, can run an app **action** instead of sending input: `action` takes
the same names as the gesture settings (`open-left-sidebar`, `open-right-sidebar`, `new-session`,
`next-session`, `previous-session`, `open-session-switcher`, `open-tmux-switcher`, `next-tmux-window`, `previous-tmux-window`, `new-tmux-window`, `open-menu`, `open-palette`,
`show-keyboard`, `toggle-keyboard`, `hide-keyboard`, `toggle-text-input`, `show-extra-keys`,
`hide-extra-keys`, `toggle-extra-keys`, `minimize-extra-keys`, `font-size-up`, `font-size-down`).
Use `macro` to send keys and `command` to run a command. An action key shows a symbol unless
`display` sets a label. **Double tap** (`double-tap`) binds a second tap within the double-tap
timeout, and **Triple tap** (`triple-tap`) a third; only keys that have one wait for more taps, so
other keys stay instant. On a key with only a triple tap, two taps send the key twice.

A **long-press menu** (`menu`) lists up to 12 alternates, each a key name or a key object with
`key`, `macro`, `command` or `action`. Long-press the key, slide to an item and lift the finger to
choose it; the item nearest to the finger is highlighted, starting with the one above the key.
Mark one item `default: true` to make it the one above the key: the menu opens with it
highlighted, and lifting the finger without sliding picks it.
A key has either a long-press menu or a `hold`, not both. `hold` is a key name like `SHIFT`, or an object with a
`key`, `macro`, `command` or `action` that runs when the long press takes effect, without a menu:
`{key: HOME, hold: {action: open-palette}}`. In the layout editor, use
**Long-press menu → Add menu item**.

```yaml
extra-keys:
  keys:
    - - {key: "|", popup: "-", menu: ["~", "/", "\\", {key: "-", default: true}]}
      - {action: open-left-sidebar, double-tap: {action: open-right-sidebar}, triple-tap: {action: open-palette}}
      - {key: ESC, fling-left: {action: previous-session}, fling-right: {action: next-session}}
```

A key object can set `inset` from 0 to 8 dp to leave space on each side of its keycap.
Set **Corner label** to **Auto**, **Custom text**, or **Off** in the key editor.
Auto uses the first available alternate label in this order: swipe up, fling down, fling left,
fling right, then hold. Set `hint-mode` to `auto`, `custom`, or `off` in YAML,
and set `hint` for custom text. Existing `hint` values keep their text when no mode is set.
The label changes only the appearance of the key.

```yaml
extra-keys:
  corner-radius: 12
  keys:
    - [{key: UP, popup: PGUP, hint: PgUp, inset: 2, background-color: "#1D2A34"}]
    - [{key: DOWN, popup: PGDN, hint: PgDn, inset: 2, background-color: "#1D2A34"}]
```

## URLs and hyperlinks

TermuxPP finds URLs in the terminal text (tap on a URL, and the long press menu entry *Extract URL*)
and supports terminal hyperlinks (`OSC 8`). Both are shown and opened by the same actions.

Opening a link is always something you do: nothing is ever opened when a program prints a link.

## Tapping a link

The tap opens links only when `terminal-onclick-url-open` is set to `true` in `config.yaml`
(the setting that already existed for URLs in the text; it is off by default). A tap on

- a hyperlink opens its address. If the text that is shown for the link is not its address, a
  dialog shows both and asks first (*Open*, *Copy address* or *Cancel*);
- a URL in the text opens that URL, also when an application has broken it over several rows (see
  below);
- a file path in a tmux session on a host that runs the [TermuxPP tmux plugin](tmux-plugin.md) and
  `tmux-harnessd` previews that file, see [Tapping a file path](#tapping-a-file-path);
- anything else is a normal tap.

## Tapping a file path

With the same setting, a tap on a file path that no URL covers opens the file in the preview of the
Chat View (a line number gutter that is not part of the selection, a tint on the line or range of `:LINE`, `:LINE-LINE` and `#L10-L20`, syntax highlighting in the Chat View's light or dark theme with the language shown next to the file name when the host's daemon provides it, a *Wrap* toggle, *Copy* and *Download*). It is meant for
agent TUIs in tmux over SSH: the file is on the remote host, so the app fetches it from that host's
[tmux-harness](https://github.com/pschmitt/tmux-harness) daemon (`GET /v1/panes/{pane}/file`).

What is a path: an absolute path (`/var/log/syslog`), one in the home directory (`~/.config/a.yaml`) or a
relative one with a slash and an extension (`src/main.rs`, `./run.sh`), optionally with `:LINE`,
`:LINE:COL`, `:LINE-LINE` or `#L10-L20`, also inside quotes, backticks, brackets or a box border. Words
such as `and/or`, `1/2`, `10.0.0.1/24` and an agent's `/clear` are not paths, and neither is anything
that is a URL. Relative paths are resolved against the current directory of the pane that tmux shows as
active, so a path printed by another pane of a split window can be wrong.

It works when all of this is true, otherwise the tap is a normal tap or shows why it failed:

- the terminal is a tmux client and the host's tmux plugin is version 3 or newer (it reports the host
  name and the active pane, see [the protocol](tmux-plugin.md#protocol)). Terminals without a tmux
  report, including local sessions, never open paths;
- the host runs `tmux-harnessd` for that tmux server and your SSH configuration forwards its socket to
  `$PREFIX/tmp/tpp-chatd-<alias>.sock`, as it does for the Chat View. The alias may differ from the host
  name: the app asks each forwarded socket for its host name (`GET /v1/health`) and remembers the
  answers. If no socket matches, a message says so.

A path that does not exist on the host shows the dialog with the error, like a tap in the Chat View.

## Extract URL

*Extract URL* lists the hyperlinks and URLs of the transcript and screen, latest first, the
hyperlinks before the URLs found in the text. A hyperlink whose text is not its address is listed as
`text → address`. A click copies the address, a long press opens it.

## OSC 8 hyperlinks

```
ESC ] 8 ; params ; URI ST     starts a link, the text after it is the link
ESC ] 8 ; ; ST                ends it
```

`ST` is `ESC \` or `BEL`. Supported:

- the label (displayed text) is independent from the URI, and is not changed in any way;
- the `id=` parameter; other parameters are ignored. Links are identified by URI and `id`;
- a link that continues over rows, whether by auto wrap or because the application wrote it on
  several rows (a link is the cells that carry it, so it ends at each row end and starts again on the
  next row);
- links in the scrollback, which scroll and reflow on a resize together with their text.

A link is dropped together with the text of the cells: when they are erased (`EL`, `ED`, `ECH`,
`DCH`, ...), overwritten (also by half of a wide character, or by another link), scrolled out of the
transcript or cleared with `clear` (`CSI 3 J`). The main and the alternate screen do not share an
open link, and a reset (`RIS`, `reset`) ends it. A link never changes how text is displayed.

### What is accepted and the limits

A link that is not accepted is ignored: its text is shown as usual, without a link.

| | |
|---|---|
| Schemes | `http`, `https`, `mailto`, `ftp`, `ftps`, `sftp`. Others (`javascript:`, `intent:`, `file:`, `content:`, `data:`, `tel:`, ...) are ignored |
| Characters | Control characters (also C1), whitespace, bidi and other format characters, private use and unassigned code points are rejected. Other Unicode is kept as it is, as are percent encoding, query, fragment and parentheses |
| Length | URI at most 2083 characters, `id` at most 250 (a longer `id` is dropped, the link stays) |
| Sequence size | An escape sequence longer than 16384 characters is not executed |
| Distinct links | At most 8192 at the same time, and 1 MiB of characters in all. When this is exceeded further links are shown without a link (never with another link); space is freed when the text that carries them is erased or scrolled out. After a bulk erase it can take some more links until the space is available again |
| Extract URL | At most 2000 hyperlinks are listed |

A hyperlink whose label is the address (with or without scheme, with or without a trailing `/`,
ignoring whitespace the application inserted) is opened without asking. Anything else, including a
label that only shows the beginning of the address, is shown in a dialog.

## URLs in the text and multi-line URLs

URLs are found with a pattern for the schemes TermuxPP knows (`http`, `https`, `ftp`, `sftp`,
`git`, `ws`, ...). Percent encoding, query, fragment, parentheses and Unicode letters are kept.
`. , ; : ! ? ' "` at the end are not part of the URL, and neither is a `)` that has no `(` in the URL.

A terminal application that wraps its own output (for example a CLI printing a long login URL, indented
by two spaces, a tab, or inside a box) ends each row with a newline instead of letting the terminal
wrap. As URLs have no whitespace the rows are joined **only if all of this is true**:

1. the URL is the last thing on its row (a right border `│ ┃ ║ |` of a box and spaces may follow);
2. it reaches the right edge of the terminal, or of the box, to within 2 columns: a URL that ends
   earlier had no reason to be broken;
3. the next row is exactly one word of URL characters, after any amount of spaces and tabs and an
   optional left border, and does not start with a scheme (that is another URL). A row with a
   second word, an empty row, or a row of only punctuation is never a continuation;
4. the result is at most 8192 characters long and 65 rows. For URLs of more rows the first 65 rows are
   the URL.

The indentation, the border and the newline are removed from the URL only; the text is not changed.
Each row of a long URL must again reach the edge to continue it.

Not handled, by design: text that is cut by the application without a recognizable edge (for
example a URL that was shortened with `…`, or wrapped at a width that is not the terminal width), URLs
whose rows are separated by an empty row, and a continuation that is a word and also valid text (the
rule above joins a row such as `report` after a URL that ends at the edge).

## Wake lock

The wake lock keeps the CPU running while the screen is off, so programs and SSH sessions keep
working. Acquire and release it with the notification's button, with **Wake lock** in the terminal
menu (under **More** while it is off), or with `termux-wake-lock` and `termux-wake-unlock`. While it
is held, the notification shows for how long.

| Key | Meaning | Default |
| --- | --- | --- |
| `wake-lock-timeout` | Release the wake lock by itself after this many minutes (0 to 10080), so a forgotten one does not keep the phone awake | `0` (keep it until released) |
| `wake-lock-wifi` | Also hold a high-performance Wi-Fi lock, which keeps the Wi-Fi radio out of power save | `false` |

```yaml
power:
  wake-lock:
    timeout: 120
```

## Background battery saving

A terminal session that runs tmux over ssh receives every tmux redraw, such as the spinners of coding
agents, all day, although nobody looks at it. TermuxPP therefore saves work while the app is not on screen
(its activity is stopped), in two steps. Each has a delay in seconds after the app left the screen, `0`
turns it off, and showing the app again undoes both.

| Key | Meaning | Default |
| --- | --- | --- |
| `sessions.background.pause-output-after` | Stop reading the output of the sessions that run `ssh::tmux`. The pty fills up and ssh stops reading that channel, so the host holds the output back instead of sending it; nothing is lost and tmux redraws when reading resumes. Other channels of the same ssh connection, such as the Chat View's forwarded socket, keep working. (0 to 86400) | `30` |
| `sessions.background.suspend-tmux-after` | Suspend the phone's tmux clients on the host (`POST /v1/clients/suspend` of [tmux-harnessd](https://github.com/pschmitt/tmux-harness), only the clients on the phone's own ssh connection). A daemon without that route (404) is skipped; the pause above still applies. (0 to 86400) | `120` |

```yaml
sessions:
  background:
    pause-output-after: 30
    suspend-tmux-after: 120
```

Only sessions that the app started with a command running `ssh::tmux` (a bookmark, `sessions.startup-command`
or `sessions.chat.connect-command`) are paused. Local sessions and other ssh sessions are never paused, so a
remote build does not stall on a blocked terminal. When the app is shown again, the clients are resumed first
(`POST /v1/clients/resume`) and reading the output resumes right after, so the redraw arrives. The hosts that
were suspended are remembered across a restart of the app and resumed when it starts.

After a pause of five seconds or more the terminal leaves questions about itself (device attributes, version,
modes, window size) unanswered for a second. tmux asks them when a client attaches and waits five seconds; an
answer that comes later it hands to the program in its pane, as typed text (`?64;1;2;…c>41;320;0c`).

### Dead connections

ssh's keepalive notices a dead connection only after minutes (`ServerAliveInterval=120` twice), and a phone
changes networks all the time. For the same sessions, the app therefore probes each host through its
forwarded daemon socket when the app becomes visible and when the default network changes (Wi-Fi to mobile
and back, debounced by two seconds): with the resume call while the host is suspended, else with a cheap
`GET /v1/sessions?summary=1`, with a 4 second timeout and never more than one probe per host at a time. When the
probe gets no connection at all (a connection error or the timeout, not an HTTP error such as 404), the
ssh connection is dead: the app ends the `ssh` of that host's session with SIGTERM, and the
retry loop of `ssh::tmux` reconnects at once, also with the app in the background: the session's output is read
for the next 30 seconds even while it is paused, because the loop could not go on with a full terminal. A host
that answers is left alone, and so is every other host. Without a network nothing is ended, since the loop would
only use up its attempts; the next network runs the check again. What it does is in the app's log.

`ssh::tmux` gives up after ten failed attempts, about half a minute without a network, and leaves a login shell.
The app then connects the host again in a new session once a network is back, also in the background; the old
session stays open as a plain shell. It does so only after a command that failed: one you ended yourself (detached
or with Ctrl+C) is not started again. The shell after a failed command has `TPP_STARTUP_COMMAND_FAILED=1` in its
environment.

An `ssh` is recognised by its command line, since in the Nix guest every process is called `launcher`. It has to
be in the host's session (below its shell or on its terminal), and to connect to a destination named in the
session's command or to hold the host's forwarded socket. An `ssh` to another host in the same terminal, `sshd`,
detached tunnels and other sessions are left alone.

## Where it is implemented

| | |
|---|---|
| `terminal-emulator` `TerminalHyperlink`, `TerminalHyperlinkRegistry` | validation, interning and the limits |
| `TerminalRow`, `TerminalBuffer`, `TerminalEmulator` | the hyperlink of each cell, its lifetime, `OSC 8` parsing |
| `termux-shared` `TermuxUrlUtils` | URLs in the text, joining rows |
| `TermuxTerminalViewClient` | tap, the confirmation and *Extract URL* |

Tests: `HyperlinkTest` (emulator) and `TermuxUrlUtilsTest` (`termux-shared`).
