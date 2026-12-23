# tmux plugin

The TermuxPP tmux plugin shows the windows of an attached tmux session in the app's session sidebar and
window picker, and lets you switch windows from there. It works the same for a local tmux, tmux over SSH
and nested setups, because it only talks to the app through the terminal itself: tmux writes
the window list into the terminal's output, and the app types into the terminal to select a window.
Nothing else is needed on the host: no `tpp`, no shell wrapper and no SSH options.

Source: [`pkgs/tmux-termuxpp`](../../pkgs/tmux-termuxpp).

## Install

Load `termuxpp.tmux` from your tmux configuration. [TPM](https://github.com/tmux-plugins/tpm) expects a
plugin at the root of its repository, which this one is not, so load the file directly:

```tmux
run-shell /path/to/termuxpp/pkgs/tmux-termuxpp/termuxpp.tmux
```

From the repository root, run `nix build .#tmux-termuxpp`. Load
`result/share/tmux-plugins/termuxpp/termuxpp.tmux` from your tmux configuration,
using its absolute path. With Home Manager, add the package to
`programs.tmux.plugins`. The flake also exposes `lib.tmux.packagesFor pkgs`
for callers with their own Nixpkgs.

The plugin needs tmux 3.2 or newer, a POSIX shell and `base64`. Loading it again, for example when the
configuration is reloaded, replaces its hooks and keys instead of adding them twice.

## What it does

- **Reports.** Hooks on attaching, switching sessions, creating, closing, renaming and selecting windows
  report the session's windows to the terminals of every client attached to it. tmux renames windows
  after the program running in them unless `automatic-rename` is off, so the program icons follow too.
  Loading the plugin reports every session once.
- **Selection.** The plugin defines `user-keys[77]` as `ESC [ 5 ; 3 0 0 7 7 ~` and binds the key
  `User77` to the key table `termuxpp`, which collects digits and selects window `@DIGITS` on Return.
  Its hooks and keys use index 77. Each client collects digits in its own temporary user option.
  Selecting a window closes the sidebar or picker immediately and queues the switch. The active
  window highlight follows tmux reports. A request expires after three seconds without confirmation.
- **Clearing.** The app forgets the windows when the tmux client leaves the terminal's alternate
  screen: on detach, on exit, and when a connection drops and the shell takes over the terminal again.
- **Agent states and notifications.** With [tmux-agentbar](https://github.com/pschmitt/tmux-agentbar) on the host,
  each report carries the state of the coding agents (Claude Code, Codex, ...) in each window. The sidebar
  and window picker show a coloured state icon (needs you, error, working, done; nothing while idle) on the
  window row, and the app
  shows an Android notification when an agent needs you (a permission prompt or a question) or failed,
  and with `sessions.agent-notifications: all` also when it finished its turn. See below.

## Agent notifications

The state of each agent comes from one of two sources, per pane. With
[tmux-harness](https://github.com/pschmitt/tmux-harness) on the host, `tmux-harnessd` writes the pane
options `@harness_state`, `@harness_since` and `@harness_prompt` and runs the global tmux option
`@harness-on-state-change` on every state change. Without it, or for a pane it does not know,
tmux-agentbar's agent hooks record the state in `@agb_state` and `@agb_prompt` and run
`@agb-on-state-change`. The report uses the `@harness_*` options of a pane when `@harness_state` is set and the
`@agb_*` options otherwise. Of several panes in a window in the same state, the one that entered it last
(`@harness_since`) wins.

The plugin sets both change options so that every state change sends a report, unless an option already
holds a command of your own. To set the harness option by hand, use this line, with the path of the plugin's
`scripts/notify.sh`:

```tmux
set-option -g @harness-on-state-change "run-shell -b \"'/PATH/TO/scripts/notify.sh' report '#{session_id}'\""
```

The daemon runs the option as a tmux command with the agent's pane as target, after it wrote the pane's
options, so `#{session_id}` is the session of that pane. Keep tmux-agentbar's own hook in the agents' hook
configuration: its sidebar depends on it, and it keeps the notifications working on hosts without the daemon.
Wire the agent hooks as the
[tmux-agentbar documentation](https://github.com/pschmitt/tmux-agentbar/blob/main/docs/agents.md) describes.

The app notifies when a window's agent enters a state that `sessions.agent-notifications` selects:
`attention` (default) for needs you and failed, `all` for those and finished, `off` for none. It does not
notify about the window on screen, and the notification goes away when the agent moves on (you answered
it, or it started working again), when you open the window, when the window closes or when the tmux client
leaves the terminal. Tapping the notification opens the terminal and switches to the window. Attaching
does not notify about states from before. The notifications use the "Coding agents" channel, which
Android's notification settings can mute or turn off.

With [tmux-harness](https://github.com/pschmitt/tmux-harness) on the host, whose socket the phone's ssh
configuration forwards for the Chat View, the app also notifies from the daemon's event stream
(`/v1/events`), so a host that you follow only in the Chat View, with no terminal attached, notifies too.
The rules are the same: the states of the mode, nothing for a conversation on screen (the Chat View's, or
the active window of a terminal on screen), the notification goes away when the state leaves or the
conversation opens, and the first list of a host only records the states. The notification carries the
agent's prompt and the daemon's quick answers (approve and deny) as buttons, which answer through the
daemon, and tapping it opens the Chat View on the conversation. One agent never notifies twice: when the
daemon's stream knows a window (matched by the host name and the tmux window ID of the report), the
daemon's notification wins and the terminal report path neither posts nor keeps a notification for it. A
host without a daemon socket, or one whose stream is down, notifies from the terminal reports as before.
The stream is the one the Chat View uses, one connection per host; it only runs while the mode is not `off`
and a socket exists. The app notices a new or vanished socket by watching the directory, and reconnects with
backoff after an error; nothing polls.

Limits: tmux-agentbar marks a finished turn as seen, not finished, when its window is the active window of
an attached session, so `all` misses turns that end in the window tmux shows, even with the app in the
background. Windows from `tpp tmux attach` carry no agent states.

## Over mosh

mosh carries the screen and the keys, nothing else: no reports, and no forwarded socket for the Chat View. An
ssh connection next to it can bring both. The plugin prints the reports for one tmux client on another terminal
of the host:

1. Attach over mosh and give the client a token (letters and digits):
   `tmux new -A -s main \; set-option -gF @termuxpp-client-TOKEN '#{client_tty}'`
2. Over ssh with a terminal (`ssh -tt`), run `sh "$(tmux show-options -gqv @termuxpp-notify)" mirror TOKEN`. It
   prints the present windows and then every report of that client, also after it switched sessions, until the
   connection closes. It may start before or after the client, and again after a lost connection.
3. On the phone, write each report (`ESC ] 7769 ; ... BEL`) to the terminal that runs mosh, in one write, so
   that it does not end up inside a sequence of mosh's.

Selecting a window needs nothing: mosh passes the select key on. Forward the daemon's socket on the ssh
connection, and start mosh with `--ssh="ssh -o ClearAllForwardings=yes"`, or mosh's own short ssh takes the
socket over and then closes it.

## Protocol

tmux to the app, an OSC sequence the app never draws (other terminals ignore it):

```text
ESC ] 7769 ; tmux-windows ; 3 ; BASE64 BEL
```

`BASE64` encodes a line `H` and one line per window. `H` carries where the session's active pane is,
for opening files that the terminal shows (see
[Tapping a file path](terminal-settings.md#tapping-a-file-path)); its fields are tab-separated:

```text
H  HOST       PANE_ID  PANE_PATH
H  box        %12      /home/user/project
```

`HOST` is the content of `/etc/hostname` (else `hostname`), which is also what `tmux-harnessd` reports as
its host, `PANE_ID` is the session's active pane (`%` and digits) and `PANE_PATH` its
`pane_current_path`; the app resolves relative paths on the host itself, with the pane's current
directory. A report without a well formed `H` line still shows its windows. The window lines have
tab-separated fields:

```text
WINDOW_ID  INDEX  ACTIVE  COMMAND  AGENT    PROMPT         NAME
@4         1      1       claude   waiting  fix the build  code review
```

`WINDOW_ID` is `@` and digits, `ACTIVE` is `0` or `1`, `COMMAND` is the active pane's
`pane_current_command` (may be empty) and `NAME` is the window name, which may contain spaces but not tabs.
`AGENT` is the most urgent agent state (`@harness_state`, else `@agb_state`) of the window's panes, in the order
`waiting`, `error`, `done`, `working`, `idle`, and `PROMPT` that pane's last prompt (`@harness_prompt`, else `@agb_prompt`), tabs
replaced by spaces; both are empty without an agent, and the app ignores a state it does not know.
Version 2, which plugins before the file paths send and the app still reads, has the window lines only,
without `H`. Version 1, which plugins before the agent states send and the app still reads, also has no
`AGENT` and `PROMPT` fields. An empty list clears the windows. A report with another version, or a line that does not
parse, is ignored as a whole.

The app to tmux, typed into the terminal:

```text
ESC [ 5 ; 3 0 0 7 7 ~   DIGITS   CR
```

where `DIGITS` is the window ID without its `@`; without digits the plugin creates a new window. The keys may arrive in one write; tmux reads them in
order. App side: [`TmuxWindows`](../../app/src/main/java/com/termux/app/TmuxWindows.java) and
[`TerminalEmulator`](../../terminal-emulator/src/main/java/com/termux/terminal/TerminalEmulator.java)
(`OSC_TMUX_WINDOWS`).

## Limits

- mosh drops the reports: it redraws the screen itself and leaves out escape sequences it does not know
  (tested with mosh 1.4.0; titles and the clipboard, OSC 0 and 52, do pass). See [Over mosh](#over-mosh).
- The reports go to every client of the session, including terminals other than TermuxPP; they ignore
  an unknown OSC sequence. A report is written to the client's tty from a hook, outside tmux, so in rare
  cases it can land between two parts of tmux's own output; the app then ignores the garbled report and
  takes the next one.
- A window whose program changes while `automatic-rename` is off keeps its old icon until the next
  report.
- Typing the select key while tmux shows a prompt or a menu goes to that prompt instead.
