# Chat View

The Chat View is a chat interface for coding agents (Claude Code, Codex,
OpenCode and Antigravity, called `agy` here) that run as ordinary terminal
programs in tmux on your hosts. It shows the conversation as messages, tool
calls and cards, and lets you answer questions and approvals, switch models
and send prompts from the phone.

The terminal stays the source of truth. The agent keeps running in its tmux
pane, you can attach to it from any terminal, and whatever you do in the Chat
View shows up there and the other way round. The Chat View never starts an
agent without a terminal.

## How it works

The host side is [tmux-harness](https://github.com/pschmitt/tmux-harness):

- `tmux-harnessd` is a daemon, one per tmux server. It finds the agent panes,
  follows their transcripts and states, sends input and serves uploads,
  directories, files and usage. It listens on a Unix socket only, never on a
  TCP port.
- `tmux-harness hook` is called by the agents' hook configuration and reports
  each event to the daemon. With `--wait` it also lets the phone answer
  Claude's permission requests.

The phone reaches the socket through SSH, which forwards it to
`$PREFIX/tmp/tpp-chatd-<host>.sock`. The app finds every socket of that name,
opens one event stream per host and draws the conversations from it. The
protocol is described in the tmux-harness
[design](https://github.com/pschmitt/tmux-harness/blob/main/docs/design.md).

## Set up

### On the host

1. Install `tmux-harness` and run `tmux-harnessd` for your tmux server. One
   daemon serves one tmux server; a server started with `-L` or `-S` needs its
   own daemon. The usual way is a systemd user unit; see the tmux-harness
   [README](https://github.com/pschmitt/tmux-harness#readme).
2. Add `tmux-harness hook` to the hook configuration of each agent that has
   hooks. For Claude Code, call `tmux-harness hook` for `SessionStart`,
   `UserPromptSubmit`, `PreToolUse`, `PostToolUse`, `Notification`, `Stop`,
   `StopFailure` and `SessionEnd`, and `tmux-harness hook --wait` for
   `PermissionRequest`. See
   [Claude hooks](https://github.com/pschmitt/tmux-harness/blob/main/docs/claude-hooks.md)
   for the settings entries. OpenCode needs no hook; Codex reports through its
   app-server where there is one.
3. Restart running agents after you add the hooks. An agent reads its hook
   configuration when it starts.

Without the hooks the Chat View still lists the sessions and follows their
transcripts, but states and approvals come from the screen and are less
reliable.

### In the SSH configuration

Forward the daemon's socket to a file named `tpp-chatd-<host>.sock` in
`$PREFIX/tmp`. The part after `tpp-chatd-` is the host's name in the Chat View.
With OpenSSH:

```sshconfig
Host host-a
    HostName host-a.example.org
    StreamLocalBindUnlink yes
    LocalForward ${PREFIX}/tmp/tpp-chatd-host-a.sock /run/user/1000/tmux-harness/default.sock
```

The remote path is `$XDG_RUNTIME_DIR/tmux-harness/<name>.sock` on the host,
where `<name>` is `default` unless the tmux server uses `-L` or `-S`.
`StreamLocalBindUnlink` removes a socket file left by an earlier connection,
which would otherwise block the forward. Keep the connection open (a normal
`ssh host-a` session, or `ControlMaster`); the forward lives as long as it.

The same sockets serve the
[tap on a file path](terminal-settings.md#tapping-a-file-path) and the
[agent notifications](tmux-plugin.md#agent-notifications).

A host that is not connected can be connected from the Chat View: the
**Reconnect** button and the new conversation sheet run
`sessions.chat.connect-command` (default `ssh {host}`) or the host's bookmark
in a new session.

### Without SSH: through the web page

[tmux-harness-web](https://github.com/pschmitt/tmux-harness/blob/main/docs/web.md)
shows the agents of several hosts in the browser. The Chat View can use it as
another way to them, beside SSH:

1. Open the page in the browser on the phone and sign in.
2. Choose *Settings* > *Connect TermuxPP* and confirm in the app. The link works
   once, for five minutes.

*Settings* > *Chat View over the web page* shows how the connection is and ends it;
the page can end it too. It is off until you connect.

- A host that SSH reaches stays on SSH, and the page sends nothing of it. When its
  SSH connection has been gone for five seconds, the page takes over, and
  notifications go along.
- All hosts share one compressed connection, which also carries the open
  conversation and panels. After an interruption only what is new comes. With the
  app in the background, news are gathered for up to a minute, except that an
  agent needs you, is done or has gone.
- Two hosts can serve the page under one address, so that one takes over when the
  other is down. The app follows by itself: the open conversation goes on, prompts
  for a host that is away wait, and it stays paired.
- The gateway tells the [icons of the computers](#icons-of-the-computers).
- Terminals still need SSH.
- The app has a token of its own, which is worth as much as a shell on those hosts.
  It also lets the app [move conversations](#moving-to-another-host) between them.
  It is kept in the app's private storage, outside backups; like all files of the
  app, programs in its terminal can read it. It is sent over HTTPS only, to a host
  whose certificate matches.

The protocol is described in
[app-api.md](https://github.com/pschmitt/tmux-harness/blob/main/docs/app-api.md);
[`ChatGateway`](../../app/src/main/java/com/termux/app/chat/ChatGateway.java) holds
the connection.

### In the app

The Chat View reaches the edges of the screen: the status and navigation bars have its background, and the
terminal's margins do not count for it. Both are the terminal's again when you go back to it.
[The web page](#the-web-page-as-the-chat-view) and the sidebars over it go on under the bars, with a WebView from
version 144 on.

Open the Chat View with the `toggle-chat-view` action, with the **Chat** and
**Terminal** switch at the bottom of the sidebar (the classic sidebar has a
**Chat** button instead, `sidebar.left.show-chat-button`), or start the app in it with
`sessions.startup-view: chat`. The sidebar lists the conversations of all
hosts by state, see [Sidebars](terminal-settings.md#sidebars). The settings below are keys of
[config.yaml](config-yaml.md) (or Settings in the app). Paths are relative to
the section named in the first column.

| Key | Default | Meaning |
| --- | --- | --- |
| `sessions.startup-view` | `terminal` | `terminal` or `chat`: what the app shows when it starts. |
| `sessions.bookmarks` | empty | Bookmarked sessions. An entry with a `host` connects that host for the Chat View; `autostart: true` opens it when the app starts. |
| `sessions.chat.connect-command` | `ssh {host}` | What a new session runs to connect a host that is not connected. |
| `sessions.chat.engine` | `native` | `native`: the Chat View that this guide describes. `web`: the page of tmux-harness in its place, see [The web page as the Chat View](#the-web-page-as-the-chat-view). |
| `sessions.chat.font` | `sans` | Font of the prose: `sans`, `serif`, `mono`, `terminal` (the terminal font) or the path of a `.ttf` or `.otf` file. |
| `sessions.chat.font-size` | `16` | Prose size in sp, 11 to 28. Code, tables and the composer follow it. |
| `sessions.chat.composer.layout` | `traditional` | How the [message field](#composer) is laid out: `traditional` (the field over the whole width, the buttons in a row below it) or `compact` (one row, the buttons beside the field). |
| `sessions.chat.panels.layout` | `sheet` | Where an open [panel](#panels) sits: `sheet`, `tabs`, `floating`, `reading` or `top`. See [Layouts](#panel-layouts). |
| `sessions.chat.panels.font` | `terminal` | Font of the log, diff and file [panels](#panels): `terminal` (the font the terminal uses), `mono`, `sans`, `serif` or the path of a `.ttf` or `.otf` file. |
| `sessions.chat.panels.font-size` | `12` | Text size of those panels in sp, 6 to 28. A log is made smaller where its lines would not fit. |
| `sessions.background.pause-output-after`, `sessions.background.suspend-tmux-after` | `30`, `120` | Seconds in the background before the `ssh::tmux` sessions stop reading output and before the phone's tmux clients are suspended on the hosts; 0 is off. See [Battery](#battery). |
| `sessions.chat.colors.accent` | theme accent | Accent colour (`#RRGGBB`): send button, active conversation, conversation list, the sidebar in the Chat View, default user bubble. |
| `sessions.chat.colors.user-bubble` | the accent | Background of your messages. |
| `sessions.chat.colors.user-text` | automatic contrast | Text colour of your messages. |
| `sessions.chat.conversations-style` | `bottom-sheet` | How the conversation list opens: `bottom-sheet`, `dialog`, `sidebar`, `sidebar-left` or `sidebar-right`. |
| `sidebar.chat.left`, `sidebar.chat.right` | `list`, `off` | The [sidebar](terminal-settings.md#sidebars) at each edge while the Chat View is shown: `list`, `rail`, `classic`, `conversations` (the conversation list) or `off`. |
| `sessions.chat.merge-sessions` | `true` | List the terminal sessions in the conversation list instead of a separate Sessions button. |
| `sessions.chat.long-answers-from-start` | `true` | Show an answer that does not fit on the screen from its first line instead of its last. See [Long answers](#long-answers). |
| `sessions.chat.uploads.strip-location` | `true` | Remove the location and other EXIF data from photos you send. Large photos are shrunk either way (see [Composer](#composer)); with this off they keep their EXIF data. |
| `sessions.chat.last-prompt-button` | `top` | Place of the "Your prompt" pill (and its rail) while scrolled up: `top`, `bottom` (stacked above the "Latest" pill) or `off`. |
| `sessions.chat.back-button` | `conversations` | What the back button or gesture does once the keyboard and open lists are closed: `conversations` opens the conversation list, and back in that list leaves the app; `terminal` closes the chat and shows the terminal; `leave` leaves the app. Leaving keeps the chat open. |
| `sessions.chat.scroll-to-bottom-button` | `center` | Place of the "Latest" pill along the bottom edge: `center`, `left`, `right` or `off`. |
| `sessions.chat.agents` | empty | JSON list that overrides, removes (`"enabled": false`) or adds agents of the new conversation sheet. The host's own list wins as the base. |
| `sessions.chat.hosts` | empty | Hosts the new conversation sheet offers although they are not connected yet. |
| `sessions.chat.url`, `sessions.chat.token` | `http://127.0.0.1:7502`, empty | A daemon reached over TCP. `tmux-harnessd` listens on a socket only, so these are unused with it. |
| `gestures.chat.swipe.left.action`, `gestures.chat.swipe.right.action` | `next-conversation`, `previous-conversation` | Horizontal swipe over the messages. See [Chat View swipe](terminal-settings.md#chat-view-swipe). |
| `sessions.agent-notifications` | `attention` | `off`, `attention` (needs you or failed) or `all` (also finished). See [Notifications](#notifications). |
| `sessions.agent-live-notifications` | `true` | Android 16 Live Update chip and interactive notification card for active agents. |

`sessions.agent-live-notifications` only has an effect on Android 16 and newer.

### The web page as the Chat View

With `sessions.chat.engine: web` the Chat View is the
[page of tmux-harness](https://github.com/pschmitt/tmux-harness/blob/main/docs/web.md) that a browser shows too. The rest of
this guide is about the native one, which stays the default and gets repairs only from now on: what is new comes to
the page.

It needs Android 10, a current WebView, and [the connection to the page](#without-ssh-through-the-web-page) over HTTPS,
whose server has to allow apps to sign in
([`--app-sign-in`](https://github.com/pschmitt/tmux-harness/blob/main/docs/android.md#setting-up-the-server)). If one of these is
missing, the app says so once and shows the native Chat View. The first time, *Sign in* opens the browser: the page has
a session of its own, for 30 days unless the server says otherwise, beside the token of the connection.

What makes it more than a browser:

- The **terminal button** brings up the phone's own terminal, if one is attached to the tmux window of the conversation.
  Otherwise it is the page's.
- **Notifications**, the conversations in the sidebar, shortcuts, *Agent chat* in the share menu and `tpp action` work as
  with the native one, and open the conversation in the page.
- **Quote** is in Android's menu for selected text, and **attaching** opens a sheet with the latest photos and the camera.
- **Voice typing** listens through pauses, on the phone itself where Android can. See [below](#voice-typing-in-the-page).
- **Back** closes what is open in the page, then does what `sessions.chat.back-button` says. The left edge is the
  sidebar's; with `sidebar.chat.left: off` a pull from its middle opens the page's own list.

**While the page loads** you see the logo of tmux-harness, and after 3 seconds what it waits for. Coming back to a page that is
still there shows it at once. When the setting is on, the app starts the WebView 3 seconds after its own start (not on phones
with little memory), so that the first time is shorter; the page itself is only loaded when you open the Chat View.

**Switching** loses nothing: a draft of the native Chat View goes to the agent's own input line, where the page finds it, and
one of the page is there again when you come back. Prompts that wait for their host go out from where they were
written; for those of the page the app keeps it in the background until they are sent. If the page does not come up, *Use native Chat View*
below the message shows the native one until the app is opened anew.

Only the page of the connected server is shown, over HTTPS. It cannot read files or run anything: what it can ask the app
for is on a short list, and of a terminal only that it comes to the front.

| Setting | With the page |
| --- | --- |
| `sessions.chat.font-size`, `sessions.chat.composer.layout`, `sessions.chat.colors.*`, `sessions.chat.uploads.strip-location`, `sessions.chat.long-answers-from-start`, `sessions.chat.last-prompt-button`, `sessions.chat.scroll-to-bottom-button` | count for the page as well |
| `sessions.chat.font`, `sessions.chat.panels.font` | the same. The page asks the app for the file of a font that is one (`.ttf` or `.otf`, up to 24 MB), also for that of the terminal |
| `sessions.chat.panels.font-size` | the same; at 12 the page has a size of its own, which goes with its text |
| `sessions.chat.panels.layout` | `sheet`, `tabs` and `top`. `floating` is `tabs` and `reading` is `sheet` there: they have the same place with other controls. On a wide screen a panel is always beside the conversation |
| `gestures.chat.swipe.*.action` | all actions. The page does the next and previous conversation, the app the others |
| `sessions.chat.agents` | the agents of new conversations: which are offered, in this order, with these names, colours and icons. The page shows usage limits itself and has no use for `usage-command` |
| `sessions.chat.back-button`, `sidebar.chat.*`, `sessions.startup-view`, `sessions.bookmarks`, `sessions.chat.connect-command`, `sessions.chat.hosts`, `sessions.background.*`, `sessions.agent-notifications`, `sessions.agent-live-notifications` | as before |
| `sessions.chat.conversations-style`, `sessions.chat.merge-sessions` | only for the native Chat View. The page has its own list, and terminals are in the sidebar |

What you change in the page's own settings counts until you change it here again. The page needs a tmux-harness of the
same age for all of this; an older one ignores what it does not know. It also makes large photos smaller before it sends
them (its *Settings* > *Prompt box*).

The WebView and what is around it are a library of tmux-harness, which its own Android app is built of too
([docs](https://github.com/pschmitt/tmux-harness/blob/main/docs/android.md#in-other-apps)); its version and commit are pinned in
`gradle.properties`. [`ChatPageController`](../../app/src/main/java/com/termux/app/chat/ChatPageController.java) makes it a
part of the app.

#### Voice typing in the page

A tap on the microphone in the prompt starts it, holding it is push to talk. A bar shows that it listens, with *Cancel*, *Done* and
*Send*. How it works, and what Google's recognizers can do, is in
[tmux-harness's guide](https://github.com/pschmitt/tmux-harness/blob/main/docs/android.md#voice-typing); its settings are in
those of the page (*Voice typing*).

- Android asks for the microphone the first time you use it, not before.
- **On-device recognition** is on where the phone has it. While it is on, nothing goes to an online recognizer unless you press for that.
  Google's Gemini Nano, which tmux-harness's own app has as well, is not in TermuxPP.
- It ends after 20 seconds of silence, and when the page is not shown any more: another app, or the phone's terminal. What was
  said stays in the prompt.
- With a server whose page is older, the microphone uses Android's default recognizer, as before.

It has nothing to do with [`tpp voice`](termuxpp-differences.md#voice-input-without-the-keyboard), which writes into a terminal.

## A tour

### Header

The header is one quiet row, laid out like the one of tmux-harness's web UI on a
phone. From left to right:

- The button that opens the conversation list, with the number of *other* agents
  that wait for you in a red badge.
- The agent's logo in its colour with the state as a small badge at its lower
  right corner: a yellow hourglass while the agent works (it turns over every
  five seconds), a red bell while it waits for you (it rings every four), a
  green check when it is done, a red mark after an error, and none while idle.
  Next to it the conversation's name, with the word `Compacting` after it while
  the agent compacts. Nothing moves while the header is not on screen
  or when Android's animations are off.
- Under the name the computer, with [its icon](#icons-of-the-computers), and the window number (`host-a  7`), with the tmux
  session's name only when it is not `main` (`work:7`), then the usage pace. With
  the compact [composer](#composer) the model and the reasoning effort are here
  too, as far as they fit whole (the pace goes last); the traditional one has
  them itself. They are written out: `Opus 5.6 (1M)`, `GPT-6.3 Astra`,
  `Extra high`. A connection or error text takes the place of this line. A tap
  on the logo or the text opens the info sheet.
- The button for [panels and background tasks](#panels-and-background-tasks),
  only when there are any.
- The button to the terminal, the other view of the same window.

### Icons of the computers

Before a computer's name stands its icon in its colour, as in the web UI: in the
header, the rows and headings of the list and the sidebar, the details of a
conversation, the new conversation sheet and when a conversation moves. Only the
icon is coloured, lighter or darker where the theme needs that.

The icons come from the page the app is
[connected to](#without-ssh-through-the-web-page), where `--host-looks` sets them
(see tmux-harness's
[web.md](https://github.com/pschmitt/tmux-harness/blob/main/docs/web.md#other-hosts)).
They hold for hosts that SSH reaches, too. The app asks for them when it connects,
at most once an hour, and keeps them for when there is no connection. A computer
without one, or an app without the page, shows a server in the colour of the text.
A character of a Nerd Font needs a terminal font that has it.

### Conversation list

A conversation is called by its topic when the daemon sends one (`title`), since several agents can work in one
tmux window; otherwise by the window's name. The header, the sidebar and the notifications use the same name, and
the conversation's details also show the window's.

The list opens at once with the conversations the app knows, without waiting for the hosts. Hosts without a
live connection are asked meanwhile and their answers change the open list; a host that does not answer keeps
the rows known last. With nothing known yet it says `Looking for conversations…`.

The list shows the agent conversations of all connected hosts, by host and in
the order of their tmux windows. The rows look like those of the sidebar: what
the agent said last (or asks), and how long it has been in its state. The list
follows the daemon's event stream, so rows change while it is open. The agent,
project and model are in the conversation's details.

- Tap a row to switch to the conversation.
- Swipe a row sideways to close the conversation. A snackbar offers **Undo**
  for five seconds and reopens the agent with its resume command. Several
  closes in a row share one snackbar.
- Press and hold a row and let go for its menu: **Shelve** (see [Shelf](#shelf))
  and **Close**.
- Press and hold a row, then drag it to reorder. The order is the order of the
  tmux windows on that host, so the real windows move.
- Pinned conversations stand first, under **Pinned**, each with a pin; they are
  reordered among themselves. Pin one in its [info sheet](#info-sheet).
- The magnifier opens a search field: the list keeps the conversations that have
  every word in their title, host, agent, tmux window, folder or last message.
  Rows cannot be reordered meanwhile. To search the messages of recorded
  conversations, use [Resume a conversation](#new-conversation-or-terminal).
- **+** opens the [new conversation sheet](#new-conversation-or-terminal), and
  **Terminal** beside it returns to the terminal.
- With `sessions.chat.merge-sessions`, the terminal sessions are there too,
  folded into one line at the end. Without it, a button switches the terminal.
- Tap a heading (a host, **Pinned**, **Others**, the shelf, the terminals) to
  fold what is below it, and again to unfold it. A folded heading shows how many
  there are, and a search looks into it all the same. The app remembers what you
  folded. The headings of the [sidebars](terminal-settings.md#sidebars) fold the
  same way.

#### Shelf

**Shelve**, in the menu of a held row and in the [info sheet](#info-sheet),
closes the tmux window of a conversation and keeps the conversation at hand.
The app asks first when the agent is working, waits for an answer or has
background tasks running, since those end; otherwise it happens at once. The
snackbar's **Undo** opens the conversation again.

What is on the shelf stands below the conversations, in the list and in the
[sidebars](terminal-settings.md#sidebars), under **Shelf** with its count. The
section is folded at first, and the app remembers whether you opened it. A row
shows the folder and how long the conversation has been there, and the host when
there are several.

- Tap a row to unshelve: the agent resumes the conversation in a new tmux window,
  and the Chat View shows it.
- Press and hold a row for **Unshelve** and **Remove from the shelf**. A removed
  conversation is not deleted: it is still among the recorded ones, see
  [Resume a conversation](#new-conversation-or-terminal).

Every host keeps its own shelf, so all devices and the web page show the same; a
host that is not connected shows none. Nothing is closed when the host cannot say
for certain which conversation a window shows. Shelves need a current
`tmux-harnessd`; with an older one there is no **Shelve**.

#### Moving to another host

A conversation can move to another computer that runs `tmux-harnessd`, with its
history and the folders that belong to it. The web gateway of tmux-harness moves
it, so this needs the app to be
[connected to the web page](#without-ssh-through-the-web-page), also when SSH reaches the hosts.
**Move to another computer** is in the menu of a held row, in the
[info sheet](#info-sheet), in the menu of a conversation on the
[shelf](#shelf), and as a button at the top of a recorded conversation under
[Resume a conversation](#new-conversation-or-terminal).

1. Choose the computer. One that is not connected cannot be chosen. A recorded
   conversation stays closed there unless you tick **Open it there**; one from
   the shelf goes to the shelf there.
2. Read what the move means: background tasks that stop, a project at another
   commit, folders that go along and their size. The agent finishes its turn
   first. When there is nothing to say, the move starts at once.
3. **Take the project's changes along** is ticked when the other computer lacks
   commits, or files here are not committed: they go with the conversation, and
   the sheet lists them. Untick it to leave them here. It is missing when there is
   nothing to take, when the project over there has work of its own (the sheet
   says so), and with an older tmux-harness.

What you typed in the agent's own terminal and have not sent does not go along;
the sheet says so before you choose.

While it moves, the app shows how far that is, whoever started it:

- **Its row**, in the list and in the sidebars, says the step ("Moving to build,
  25%") over a progress line. A conversation that moves from the shelf shows also
  while the shelf is folded, and cannot be opened meanwhile.
- **A banner over its messages** has the step, how much is copied of how much,
  the speed and about how long the rest takes.
- **Cancel** in the banner calls it off, until the old one closes. For a
  conversation that is not open, **Show how the move goes** in its menu has the
  same banner.
- **When it fails**, the row says **Not moved to build** and the banner why, with
  the last lines of an agent that ended there. **Try again** starts it once more,
  **OK** puts the message away on all devices. The conversation is as before.

| Step | In the Chat View |
|---|---|
| Waiting for the agent to finish its turn | no new prompts; you can still answer what it asks, and stop it |
| Copying, cloning the project, starting, closing the old one | read-only |
| Waiting for your answer on the other host | read-only; **Answer there** opens the conversation on that host when the app shows it, else the banner says where to answer |

What you have written in the composer stays. Once the conversation runs on the
other host and the app shows that host, the Chat View goes on there and takes
the text along.

Prompts that still wait in the app follow the conversation and are sent there,
each one once. One that may have been typed already is first looked for on the old
host. If the app does not find the other host within a minute, the prompt stays
as not sent, and shows in the conversation once the app has that host.

Without the web gateway, or with an older one, the app shows the progress that the
hosts tell, but cannot start, cancel or repeat a move or say why one failed.
With an older daemon nothing of this shows.

The protocol details of closing and reordering are in
[Terminal settings](terminal-settings.md#closing-conversations).

#### New conversation or terminal

The sheet looks like the sidebars. The switch at its top chooses what to start:

- **Conversation**: the host, the agent, its model and the folder. Every agent
  is a row of the same height with its name, one line and a meter. The line
  shows the usage of the 5 hour and the weekly window, and the
  [pace](#header) when the host knows it; the meter follows the fuller window.
  An agent without a quota lists its models there instead. **Default** starts
  the agent without choosing a model; behind it stands which one that is, as in
  `Default (Opus 5.6)`, when the host says so. The models come from the agent's own CLI
  or from the host's configuration.
- **Terminal**: a shell in the folder. When a terminal of the app shows tmux on
  that host, it gets a new tmux window; otherwise a new session connects with
  `ssh`. That needs a current `tmux-harnessd`; with an older one it is always a
  new session. **This phone** opens a session on the phone, in its configured
  working directory.

Below the folder are the folders of the open conversations. **Change** opens
the folder list of the host over the sheet; the back button or gesture leaves
it without a change. **Up one folder** stays above the list while it scrolls. A host
that is not connected is connected as soon as it is
chosen, and the button waits for it.

**Resume a conversation**, on the Conversation side, opens the recorded
conversations of the host over the sheet: of every agent, also the ones that
were closed or were started in a terminal, the latest at the top. The search
looks at titles and folders at once and then into the messages; the chips limit
the list to an agent or a folder. A tap shows the end of the conversation, and
the button opens it in a new tmux window. One that is **Open** already is shown
instead of started again. When it is open in a terminal outside tmux, the sheet
says so and asks before it opens it a second time. A conversation whose folder
is gone can be read but not resumed. Needs a current `tmux-harnessd`.

### Info sheet

The info sheet of a conversation shows the title and host, a **Search** row
(see [Search](#search)), a **Name** row to call the conversation what you like
(**Agent's title** gives it back its own), a **Pin** row, a **Model** row, a
**Reasoning effort** row, for Claude a **Permission mode** row, a read-only **Context** row (the share of the
context window in use and what the session cost, for the agents that report
them; agy reports no window size, so its row shows the tokens in context, such as
`102k tokens`), the Claude artifacts the conversation created, and the agent's usage: the 5 hour and weekly bars, the reset time and
the pace, which is how far the weekly usage is ahead of a linear burn. The
pace is green at or below 0, amber up to +15 and red above. Both resets are
shown in local time: the time only when the window resets today (`Resets
18:00`), else with the day (`Resets Fri 25 Dec, 14:00`). When the agent runs
without its hooks, the sheet says so.

At the bottom, **Shelve** puts the conversation on its host's [shelf](#shelf),
and a red **Close conversation** button does what swiping the
conversation away in the list does, for every agent: it closes the tmux window
on the host, the Chat View moves on to another conversation, and the same
**Undo** snackbar appears at the bottom to reopen the agent with its resume
command.

Names and pins are kept by the daemon on the conversation's host, so every
device and the web page show the same. They work for every agent, once the
daemon knows which conversation it is (after the first message), and need a
current `tmux-harnessd`. The agent itself does not see the name.

### An empty conversation

A conversation without messages offers prompts to begin with. A tap puts one
into the composer, where you can change it before you send it. Your own come
first: long-press a prompt you sent and choose **Save as a prompt**. Long-press
an offered prompt to remove it. They are saved on the phone.

### Conversation

Messages are drawn as Markdown: code blocks, tables (which scroll sideways),
links and file paths that open a preview; links and file paths in your own
prompts are tappable too. A `!` command you ran in the agent's terminal appears as a terminal-style card
with its output. Images show as thumbnails that open a zoomable viewer.
When a background command or subagent of Claude's finishes, its notice
(`Background command "…" completed (exit code 0)`) shows as a quiet line
with a dot in its outcome's colour: green when it succeeded, red when it
failed, grey when it was stopped. The dot stands on the notice's first line,
however many it wraps to.

What the agent did between two messages is one plain line, as in tmux-harness's
web page: `Ran 5 commands, edited 2 files (1 failed) +37 −4`. While it works, the
line names the step that runs, in yellow. Tap it for a row per step: what it was
for in the agent's own words (`Check how the retries went`, `Edited login.rs`),
and below it, smaller, the command, the folder or the tool. A brain stands for
thinking, a terminal for commands, a pencil for edits, a magnifier for searches
and a wrench for other tools. A step that failed says so in red, with the first
line of its error under it (`⎿  Couldn't write file`). Tap a row for the whole of
it: the command with its other arguments, the output, the diff or the thought,
all selectable. A single step is its own line. The line counts of edits need a
tmux-harness that sends them.

Images that the agent looked at, made (a browser's screenshot) or sent to you
stand below that line without opening anything, each once, those it sent under
their caption. Images that a command, a search or a question only names are in
the opened step instead, so that a listing of files does not fill the
conversation. An image whose file is gone is left out.

An API or provider error of the agent (a 500 from a gateway, a rate or usage
limit, a failed login) stands in the conversation where it happened, as a red
card with a warning icon, a title such as "Server error · 500" or "Rate limit"
and the message under it (tappable links, selectable, six lines until you tap
it open). A provider error the agent retries (Codex's stream reconnects) is an
amber "Retrying" card that the final error replaces in place. The host reads
these from each agent's structured record (see "Errors" in the
[tmux-harness design](https://github.com/pschmitt/tmux-harness/blob/main/docs/design.md#errors)),
so the card is there also when you were not looking, and the same error is not
shown a second time above the composer. With an older host that does not send
them, the message shows as a plain notice line.

A menu open in the terminal, a prompt that may not have
arrived and an error only the terminal screen shows show as a card above the composer, with a title, the details and
buttons; × closes it. A provider error the agent retries by itself (`Retry
due · attempt 8 · …` in OpenCode, `Retrying in 12s · attempt 3/10` in Claude,
`Reconnecting... 2/5` in Codex) shows as an amber "Retrying" card.

While the agent works, a row at the end of the conversation shows three typing
dots in the working colour, hopping one after the other, and `Working for 55 s`
(then `1 min 5 s`, `1 h 12 min`), counted from when the turn started, as in
tmux-harness's web page; queued prompts follow as `· 2 queued`, then the
[running command](#running-command). The text follows the chat font size. With
Android's animations off the dots stand still. They move, and the time counts,
only while the row is on screen. The row goes away
while the connection to the host is lost (after the first failed retry): what
the agent does is not known then. A connection without a sign of life for 50
seconds counts as lost.

When the agent compacts the conversation, the working row reads `Compacting for
1 min 5 s`, counted from when it began, and the header shows working. When
it is done, a divider line with thin rules left and right and a muted text, for
example `Conversation compacted · auto · 168k tokens`, marks the break in the
conversation (the trigger and the token count before the compaction are there
where the agent records them). Claude's live state comes from its `PreCompact`
hook; a session without hooks falls back to the spinner line on the screen.

#### Long answers

The conversation follows its end. An answer that does not fit on the screen is shown
from its first line instead, when it arrives and when you open the conversation. It
stays there while you read, also when the agent writes more or goes on working: the
**Latest** pill counts what came after, and names a question that waits for you
(`Latest · question`). The conversation follows its end again once you are there: by
scrolling, with "Latest", or by sending a message. An answer you have read to its end
is not shown from its start again. Scrolling up in an answer holds your place in the
same way. This is the same for every agent; `sessions.chat.long-answers-from-start:
false` turns it off, and the conversation then always follows its end.

#### Earlier messages

A conversation opens with its newest messages: at least 60 entries (each tool call is
one) and at least your last three prompts. Scroll up and the earlier ones load a page
at a time, without moving what you are reading; "Start of the conversation" marks the
first one. When loading fails the line at the top says so, and scrolling up again
retries. What you loaded stays there after a reconnect and when you switch to another
conversation and back (at most the newest 500 entries of a conversation you left).
This is the same for every agent. A `tmux-harnessd` older than 2026-12-23 does not
know about prompts and sends 60 entries.

Two pills help you move in a long conversation while you are scrolled up. They fade
in and out (without animation when the system's animations are off) and are 44dp
buttons around a 36dp pill:

* **Your prompt · 5 of 7** sits at the top. A tap scrolls to your previous
  message, so it lands near the top, and the counter names it among your messages
  in the loaded part of the conversation. Tap again to walk back one prompt at a time; the
  pill goes when the first prompt is at the top. Where the next tap goes comes from
  the scroll position, so scrolling by hand in between works: it is always the
  last prompt above the first visible message.
* **Latest** sits at the bottom, with an accent badge
  for the messages that arrived since you scrolled up (no badge at 0). It scrolls to
  the end.

After a tap on "Your prompt" a slim **prompt rail** appears on the right edge: one
short tick per message of yours, placed by its place in the conversation, the
current one longer and in the accent colour with a small `5 / 7` label. Tap a tick to
jump to that prompt; drag along the rail to scrub through them. The rail goes
when you are back at the bottom or tap "Latest", when you send a message or switch
conversation, and 4 seconds after the last touch of the rail or the pill. It is one
view; its ticks are placed again only when the messages change.

A conversation switch by horizontal swipe (see the settings) wraps around over
all hosts.

#### Copy, quote and share

- **Under an answer** that ends a turn are three quiet buttons: copy it (as its
  Markdown source), quote it in your reply, and share it with another app. They
  are away while the agent still writes.
- **Quote a part:** select text in a message and choose **Quote** in the
  selection toolbar. The quote goes into the composer after what is there, with
  `> ` in front of every line, and you type below it. A quote longer than 1200
  characters is cut and ends with `…`. A long press on the text of an answer or of
  one of your prompts selects; **Message menu** in the same toolbar opens the menu
  below.
- **Long press** beside the text of a prompt or an answer for a menu: **Copy**, **Quote in reply** and **Share**. For your
  prompts it also has **Select text** (opens the text on its own, where you
  can select a part),
  [**Edit in a new chat**](#edit-an-earlier-prompt) and
  [**Save as a prompt**](#an-empty-conversation).
- **Code blocks** have their language and a copy button on top; the button
  copies the code without the fences. Long lines scroll sideways. A block inside
  a quote or deep in a nested list is drawn as before, without a button.

#### Edit an earlier prompt

**Edit in a new chat** in the menu of one of your prompts opens a second
conversation that has everything said before that prompt, in a new tmux window,
with the prompt's text in the composer. Change it and send it. The first
conversation stays as it is, also when its agent is still working. Files are not
changed back to how they were, and images of the prompt have to be attached
again.

It works with Claude, Codex and OpenCode. Codex can only go back to a prompt
that started a turn, not to one sent while it worked. Antigravity has no way to
do it, and the app says so. Needs a current `tmux-harnessd`.

#### Search

**Search** in the [info sheet](#info-sheet) opens a row under the header. It
finds text in your prompts and the agent's messages, whatever the case, not in
what tools printed. It starts at the newest match; the arrows (and the
keyboard's search key) go to the older and the newer one, and `2 of 5` says
which message with a match is shown. A `+` after the count means that earlier
messages are not loaded yet: going on to an older match loads them, page by page,
until one matches or the conversation begins. The back button closes the search.

### Question and approval card

When the agent asks a question or needs an approval, a card at the end of the
conversation shows it, with the command or diff it is about. All questions of
one `AskUserQuestion` are on one card. A long command is folded; tap it to read
all of it. For Claude the card also names the subagent that asks and ends the
command with its description. Claude's own warnings about a command (that it
could not be read safely) stand under it with a warning icon, and in the
notification. The daemon reads them from the prompt in the terminal, since the
hook does not report them, so for a request of the main agent they appear only
once Claude shows its own prompt. A subagent's request is shown in the terminal
and on the card at the same time. Approvals have **Allow** and **Deny**
buttons; question options are buttons, and the composer answers with free text
("Or type another answer…"). The same buttons are in the notification. If you
answer in the terminal first, the card goes away.

When the agent waits but its question could not be read, a card above the
composer shows the agent's message with **Deny**, **Allow** and **Esc**.

### Composer

The composer sits at the bottom, over the messages: the conversation shows
around it and scrolls behind it, and the last message stops above it.
Its hint names the agent
(`Message Claude…`) or the question it answers.

`sessions.chat.composer.layout` chooses between two layouts:

- `traditional` (the default): the field has the whole width, and below it, on
  the same rounded surface, is a row with **+**, the model (a tap switches it),
  the reasoning effort (a tap [switches it](#reasoning-effort)), the microphone
  and the send button. What the agent does not report is left out. With little room the model's name is cut off, and the effort goes
  before that gets unreadable.
- `compact`: one row, **+** before the field, the microphone and the send button
  after it. The model and the effort are in the header.

In both, the permission mode is shown and switched in the
[info sheet](#info-sheet).

Buttons:

- **+** (a round button) opens a small menu with Camera, Photos and Files.
  Press and hold it for the [new conversation sheet](#new-conversation-or-terminal).
  Camera asks for the camera permission the first time. Chosen images
  appear as thumbnails above the field and are uploaded with the message.
  Images pasted from the keyboard's clipboard or with long-press Paste are
  attached the same way; tap a thumbnail to preview it, × removes it.
  A photo larger than 1.5 MB or 2048 px is shrunk on the phone before it
  is sent (longest side 2048 px, JPEG), upright, and without its location
  and other EXIF data unless `sessions.chat.uploads.strip-location` is off.
  Screenshots and other small images are sent as they are (a small photo
  that carries location data is saved again without it).
  While attachments of 512 KB or more in all go to the host, a row above
  the input shows the upload ("Uploading 2 images · 4.1 MB of 12 MB")
  with a progress bar; it goes once they are sent. When the connection breaks
  off in between, the next try goes on with the file it stopped at.
  A sent prompt shows its images at once from the phone's own copies;
  a prompt of only images shows them large instead of as chips.
- The microphone starts voice input and puts the text into the field.
- Typing `@` completes files of the conversation's working directory, `/` the
  agent's commands and skills ([details](terminal-settings.md#chat-view-composer-completions)).
- The send button turns into a red stop square, with a short animation, while
  the agent works and the field is empty. Tap it, then tap **Stop** within a
  moment to interrupt the agent.

Send a prompt that starts with `!` to run a shell command in the agent, where
the agent supports it.

The composer is a rounded rectangle in both layouts. Only the upload row may come
and go in it, above the input, while large attachments upload.

#### Sharing from other apps

**Agent chat** in Android's share sheet takes text, links, images and files of
other apps. Choose the conversation in the list that opens, or start a new one;
the text goes into its composer, after a draft that is there, and the files are
attached. Nothing is sent before you send it. The conversations you opened last
are offered in the share sheet directly (Android 10 and newer). The app only
takes files that another app hands over, never paths into its own storage, and
at most 20 at once.

#### Shortcuts of the app icon

Press and hold the app's icon for **New chat**, which opens the
[new conversation sheet](#new-conversation-or-terminal), and for the
conversations you opened last (up to four; how many show is up to the
launcher). They carry the conversation's title, so the launcher and the share
sheet can show it. A closed conversation goes away.

### Running command

While a command runs in the foreground, the working row at the end of the
conversation names it: its title (the agent's description, such as `Commit, bump,
deploy, verify`), or the command line when there is no title. The name is cut off
when there is little room, and left out when there is hardly any. Tapping it
scrolls the conversation to that command's entry and opens it (and the group it
sits in), so you see the full command and its output.

When the agent offers to move the command to the background (Claude's `ctrl+b
to run in background` hint is on its screen), a **Background** button is at the
end of the row; without room for it beside the status it goes to the next line,
with the command's name before it. The time, the queued prompts and the button
are never cut; with a large font the queued prompts go to the next line, too.
Tapping it makes the host press Ctrl+B for you (twice when the agent asks to
press again); the button goes when the hint is gone, and a toast says why when
the command stays in the foreground. It exists only for agents that report it
(Claude today, see the table below). The row is part of the conversation:
scrolled up, it is out of view.

### Panels and background tasks

One button in the header leads to everything that runs beside the agent: its
panels and its background commands, monitors and subagents. It shows how many of
them run (yellow while any does), a red dot when a panel failed and a thin bar of
the steps while a progress panel runs. It is gone when there is nothing; finished
tasks alone keep it for ten minutes.

A tap opens one bottom sheet, **Panels and tasks**: failed and running panels
first, then the running tasks, the other panels, and the finished tasks folded
behind **Show N finished**. Each row has its kind's icon in the colour of its
state, its name and a line such as `Running · 1 of 3 · Copy`, `Failed · Log` or
`Done · 41s`. A tap on a panel opens it; a subagent that has a transcript opens
it read-only, with the same rendering; both have a back button to the list when
there is more than one thing. A long press on a panel offers **Stop** (a log
whose command runs) or **Remove** in its row (screen readers have the same as an
action); a long press on a command copies it. With exactly one panel and no
tasks the button opens that panel directly. While a panel is open, the button
closes it.

### Panels

A panel is a pane an agent opened next to its own to show something, usually a
log it follows (a build, a deploy, `journalctl -f`), but also a diff, an image, a
file or the progress of a task. Only panes the agent tagged for it (`@follow_owner`)
are panels; a pane you split yourself is not. Any agent can open one, the chat
treats them all alike. An agent has at most one panel per kind: opening a diff
again replaces the diff in the same panel. The agent opens them with
`tmux-harness panel open|diff|image|file|progress` (see the tmux-harness
design, "Panels"); on the laptop they are ordinary tmux panes showing the same.

A panel is reached through the header's button (see above); it opens as a
drawer, by default a bottom sheet (see [Layouts](#panel-layouts)). Where the
layout has tabs, the other panels are tabs beside the open one: a 32 dp rounded
pill (its touch area is 44 dp square or more) with only the kind's icon and, for
a log, a status dot: amber and pulsing while the command runs, green after exit 0,
red after any other exit status. A progress tab shows `3/4`.

| Kind | Icon | Drawer |
| --- | --- | --- |
| log | terminal icon, status dot | the pane's live lines, `exit N` once ended |
| diff | diff icon | the colored unified diff, a header per file with its `+N -M`; the bar shows the totals |
| image | image icon | the image with pinch-to-zoom, double tap and pan (the viewer of the chat's images) |
| file | file icon | the file, highlighted like a file preview, the line the agent named tinted and scrolled to; the bar shows `line N` |
| progress | `3/4` in the accent colour instead of an icon | a bar of the finished steps, "Step 3 of 4 · label", the time left, and the steps with a mark (`✓` done, `●` running, `○` pending) and their durations; `3/4` in the bar |

Progress is step based: there is no percentage anywhere. The time left is the
average duration of the finished steps times the steps still to go (less what the
running step has already used), and it is only shown once a step has finished. It
is calculated when the state changes, not on a timer, so it does not tick while the
view is open. (It uses the phone's clock against the host's timestamps for the
running step; a clock that is far off shows a too short estimate, never a wrong
step.)

* **Buttons.** Beside maximize an open panel (but a `sheet`, which has only the second) has the same two buttons as in tmux-harness's web UI.
  **X** hides the panel and ends nothing. The other one is **Stop** while a log's command runs: a
  second tap within 3 s confirms, it sends Ctrl-C and the output stays. Otherwise it is **Remove**, which
  closes the panel's pane in tmux with one tap. When Stop turns into Remove, it ignores taps for a second.
* **Remove panel.** Dragging up past the end of an open drawer's content (a log at its
  tail, a diff, file, image or progress view scrolled to its end, or content that does
  not scroll at all) pulls a full-width `Remove panel` button (red, 48 dp) up from the
  bottom edge, the content moving up with the finger. Released past the button's
  height it stays about 4 s and then slides away again; released earlier it slides
  back at once. Tapping it closes the panel in tmux like a confirmed Close, with
  no second tap: revealing it was deliberate. The button is not part of the log, so
  following the tail is unchanged; nothing is drawn or measured while it is hidden.
  For screen readers the drawer has a `Remove panel` action, since the drag alone is
  not accessible.
* **Tabs.** The open panel's tab has its name; screen readers hear the others as
  `Panel gradle tests, running`, `Panel deploy, exit 0` or, for progress, `Progress Deploy, step 3
  of 4`. The "3/4" text and the drawer's bar follow the chat font size; the
  text of a log, diff or file has its own font and size (`sessions.chat.panels.font`,
  `sessions.chat.panels.font-size`).
* **Width of a log.** A log's lines are as wide as its pane, which is mostly wider than a phone. The text is made
  smaller until the widest line so far fits, down to 9 sp. Lines that would not fit even then wrap at the full
  size, unless the log has something drawn with lines (a table, a tree): then it stays at 9 sp, keeps its rows and
  scrolls sideways, all rows together. Turning the phone fits it again.
* <a id="panel-layouts"></a>**Layouts.** `sessions.chat.panels.layout` says where the open panel sits. A change
  applies at once, also to an open panel.

  | Layout | Where | Its controls |
  | --- | --- | --- |
  | `sheet` (default) | a bottom sheet over the chat, which is dimmed | a grip and one row on top: a tab per panel, the exit status or counts, Stop or Remove. No maximize and no X: see below |
  | `tabs` | edge to edge above the input | one row above the content: a tab per panel (the open one with its name), the exit status or counts, maximize, Stop or Remove, X |
  | `floating` | edge to edge above the input | a small pill over the content's top right corner; it fades while you scroll. Swipe it sideways for the next or previous panel |
  | `reading` | edge to edge down to the bottom | the row of tabs is below the content and the input is folded away. The message button in the row shows it and folds it again; a draft or a staged file keeps it shown, sending folds it. A grip at the top edge resizes |
  | `top` | under the chat's header, the messages and the composer stay below | the header shows the panel's name and status in place of its meta line, and the three buttons; a grip at the panel's bottom edge resizes. The header's panels button is away while the panel is open, its buttons take that place |

  The **sheet** opens at a bit more than half the chat's height. Pull its grip or row up for all of it, down to
  go back to half or to hide it; a quick swipe does the same with less way. A tap beside it and Back hide it, too.
  It lies over the message field, so hide it to write (the other layouts keep the field in reach, or a button for it). When
  the agent asks something the sheet hides by itself. It has the same shape and swipes in tmux-harness's web UI.

  In every layout the way in is the header's button. With more than one thing beside the agent, the open
  panel has a **back** button, first in its row (with `top`, first of the header's buttons), that goes to the
  list; after **Remove** the list comes up again when something is left.
* **Drawer.** The body sits on the code background, 250 dp high by default. With `top`, a **swipe down** on the
  chat's header brings out the panel that was open last (else the one with a running step, else the newest): the
  drawer follows the finger and goes on by itself when it lifts; a short, slow pull goes back. **Swipe** its row, pill or grip
  quickly towards the edge it hangs from (down; up for `top`) to close it, or tap the open panel's tab
  (not with `sheet`). Drag the row, pill or grip slowly to resize it (120 dp up to what the header, the input and
  a few lines of the chat leave; dragged well below the smallest height it closes, too); the app remembers the
  height. Swipes on the content itself only scroll it. Maximize puts the drawer over the messages and
  restores it; dragging or closing it ends that, too. Screen readers have `Hide the panel` and `Next panel`
  actions. A log is shown in the terminal font (or the one you set) with its colours (16, 256 and truecolor
  foregrounds and bold; nothing else); it follows the newest line until you scroll up.
  The long lines of a diff, a file or a log with a table do not wrap: drag them sideways to read on, all lines move
  together. A drag keeps to the direction it starts in, and new output does not move the
  view back to the left. Only one panel is open at a time: another tab swaps
  the body.
* **Keyboard.** The soft keyboard shrinks the chat, and the drawer shrinks with it so that
  the input stays on screen: it is capped at what is left once the header and
  the input have their space. When the keyboard leaves it less than 72 dp it is hidden
  (the panel stays open) and comes back when the keyboard goes.
* **Long press** on a tab arms Remove: it turns red and shows a trash icon (`Remove panel gradle tests, tap again
  to confirm` for screen readers); a second tap within a moment closes the panel's pane in tmux too, running or not
  (`POST /v1/panels/PANE/close`, what the agent's `tmux-harness panel close` does), otherwise it disarms. The tab
  pops and folds away while the others slide in, and an open drawer of it drops with it; a close the daemon
  refuses brings the panel back. There is nothing to type into a panel; use the terminal for that.
* **Content.** Only an open log drawer holds its stream open (`GET /v1/panels/PANE/stream`),
  and only while the chat is shown: closing the drawer, opening another panel or
  conversation or leaving the chat closes it, and nothing is read for a panel that is not open. A dropped
  connection is retried every few seconds while the drawer stays open. An open diff,
  image or file is fetched once (`GET /v1/panels/PANE/content`) and again when the panel's
  source changes (the agent shows another diff, image or file); a progress panel needs no
  call, its steps arrive with the session's `panels`. Only visible rows exist (the diff is
  a recycling list, the file view draws the lines in its window).
* **Gone and finished.** A panel disappears when it leaves the session's `panels`
  (the host closes its pane); an open drawer of it closes. Opening another conversation
  rebinds the panels and closes the drawer. A finished log stays in the list until then. There is no setting to bring back the old floating buttons or the view under the header.
* **Older daemons.** One that sends no `kind` shows every panel as a log.

## Features

- **Structured questions.** The options of an agent's question are buttons on
  one card, and a typed answer is possible too.
- **Approvals.** Permission requests are answered from the card or the
  notification, without leaving the app.
- **Model switching.** The info sheet lists the host's models for the agent and
  accepts any other name; the daemon refuses while the agent is busy.
- <a id="reasoning-effort"></a>**Reasoning effort.** A tap on the effort in the
  composer, or on its row in the info sheet, opens a slider with the levels the
  host lists for the model, and a button that switches to the one it stands at.
  Claude and agy take it at any time, also while they work; Claude keeps it as
  the default for new sessions, with agy a running turn goes on with the old one.
  Claude may ask first, which appears as a question card. While one of them waits
  for an answer, the sheet says so and waits. When the host refuses, the
  sheet stays open with the reason. Without levels (a model that has none, or an
  older daemon) the effort is only shown.
- **Permission modes.** Claude's five modes (default, accept edits, plan, auto,
  bypass permissions) switch from the info sheet and follow changes made in the
  terminal. For Codex the row shows the mode its approval policy and sandbox
  amount to (read-only: default, workspace-write: accept edits, no sandbox and
  never asking: bypass, plan collaboration mode: plan), and for OpenCode the
  `plan` agent shows as plan; these are read-only, the daemon switches only
  Claude.
- **Images.** Attach photos and files from the **+** menu; images in replies
  open in a viewer that zooms and saves to Downloads. Pinch to zoom, or double
  tap a place to go there at 2.5 times the fitted size (at real size, when that
  is larger); another double tap shows the whole image again. A tap hides the
  controls, a swipe goes to the next image. A file preview and an image panel
  zoom the same way.
- **Image chips.** Claude shows an image in its composer as `[Image #N]`;
  the app draws it as a chip with a thumbnail and keeps the text unchanged.
- **File preview.** A file path in a message opens a preview with syntax
  highlighting from the host. `path:LINE`, `path:LINE-LINE` and `#L10-L20`
  jump to the line and mark the range. The preview copies the text and saves
  the file.
- **Tables and Markdown.** Tables are drawn as grids with column alignment;
  long-pressing one outside its text copies its Markdown.
- **Math.** LaTeX in `$…$`, `$$…$$`, `\(…\)`, `\[…\]` and ```` ```math ````
  blocks is drawn as formulas, also in tables. A single dollar sign counts only
  where the text reads like a formula, so prices and shell variables stay as
  they are. What cannot be drawn stays LaTeX, and copying gives the LaTeX. The
  library is [JLaTeXMath for Android](https://github.com/noties/jlatexmath-android).
- **Diagrams.** A ```` ```mermaid ```` block is drawn once it is complete. Tap the
  diagram to zoom, or the terminal icon to see its code. The app has
  [Mermaid](https://mermaid.js.org) (MIT licence) on board and draws in a web view
  without network access. A diagram with an error stays code and says why.
- **Touch feedback.** A tick when you send, answer or allow, another when you
  deny. It follows the system's touch feedback setting.
- **Screen readers.** With TalkBack on, a finished answer and a new question or
  approval (with its warning) are announced while the Chat View is open.
- **Shell cards.** A `!` command appears as a card with the command and its
  output, folded when it is long.
- **Activity.** Background commands, monitors and subagents are counted on the
  header's [panels and tasks button](#panels-and-background-tasks) and listed in
  its sheet.
- **Artifacts.** The Claude artifacts a conversation created or updated are
  listed in the info sheet, newest first; a tap opens one.
- **Conversation switching.** Swipe over the messages, use the list, or use the
  [sidebar](terminal-settings.md#sidebars) (`sidebar.chat.left`): it lists the
  agents of all connected hosts, the ones that wait for you first, and a plain
  approval can be allowed there without opening the conversation.
- **Notifications.** One notification per conversation; see below.
- **Resume after close.** Undoing a close reopens the agent in a new window with
  the same conversation and model.
- **Queued prompts.** A prompt sent while the agent works stays at the end of
  the conversation with a `Queued` mark until the agent takes it up; what the
  agent does meanwhile goes above it. With a daemon that says what is queued
  (the state frame's `queue`) that goes for every
  queued prompt, also for one typed in the terminal, sent from another device
  or before the app was restarted. One that leaves the queue and is not
  recorded within 10 seconds (taken back, or a command such as `/compact`)
  goes away. Without it (an older daemon) only prompts sent from this
  phone are marked. The working row says how many
  wait (`· 2 queued`, the daemon's `queueSize`). Claude's count comes from its
  transcript, Codex's from the app-server's queue and OpenCode's from its inbox,
  so none of them depends on the screen; agy's from its log, with a current
  daemon.
- **Files in a prompt.** A file you attach is shown in the prompt by its name, an
  image as a picture. The agent gets the path of the uploaded file, which the
  conversation leaves out.
- **Edit a queued prompt.** The *Edit* button under a queued prompt takes it out of the
  agent's queue and puts it into the composer, below what is written there and
  without sending it. Codex and OpenCode give prompts back one by one; Claude and
  agy only all together, so with several waiting the last one has *Edit all*, and
  they arrive as one text. A prompt sent from this phone comes back as it was
  written, with its attachments as long as the app still has them (not after a
  restart, and at most 64 MB of them); of others the words come back, and the app
  says when an image did not. If the agent was faster, or the terminal's composer
  holds other text, the app says so and nothing changes. When the connection
  breaks off meanwhile, the app asks for the same prompts again for up to 10
  minutes. *Edit* is missing where the agent cannot give a prompt back, and with
  a daemon that has no `takeBack` in its state frame.
- **Usage limit.** While an agent's usage limit holds, an amber card above the
  composer says `Usage limit reached · resets 14:30` (with the weekday when the
  reset is not today). While the conversation ends with the agent's own notice of
  the limit (a red card, also titled `Usage limit reached`), that one is enough
  and the amber card stays away, unless the agent will not resume by itself. It
  goes away when the limit ends, and the close button hides it for that limit
  only. When the account has a [saved reset](#saved-resets), the card offers it,
  and for Claude it leads to the terminal; it then also shows below the agent's
  own notice. Claude reports the limit from its hooks and
  status line; Codex when a rate-limit window reaches 100 %; OpenCode and agy
  have no live channel for it (the usage bars still show the meters).
- **Newer harness.** When the daemon on a host speaks a newer version of its
  interface than the app knows (`protocol` in `GET /v1/health`), a card above the
  composer says `Update TermuxPP`. The chat stays usable. Closing the card hides
  it for that host until the app starts again. A daemon that only gained features
  does not cause it.
- **Usage and pace.** Usage bars and the weekly pace per agent account.
- <a id="saved-resets"></a>**Saved resets.** Codex and Antigravity accounts can
  have resets of their usage limits saved up. The app then says how many and
  until when (`2 saved resets, the first until 5 Jan`) below the usage in the
  conversation's sheet and below the agents of a new conversation, and the usage
  limit card has **Use a saved reset**. It always asks first: what is refilled
  and what is not, as far as the agent tells, until when it can be used, how many
  are left after it, and that it is early while no limit is reached.

  One press never uses two. The app notes the use down before the request leaves
  it. If the answer gets lost it asks for the same one again, for about 20
  seconds. After that, or when the app was restarted meanwhile, it says that the
  outcome is not known. **Find out** asks again for the same use, and no other
  one can start before that is answered. If the number of saved resets has
  changed since it was shown, none is used and the app shows the new number.

  Claude tells of its saved resets only in its terminal: at a limit the card has
  **Open terminal**, where `/limit-reset` shows them. OpenCode has none. With a
  daemon that does not tell of resets, nothing is shown.

### Notifications

The app notifies when an agent needs you or has failed
(`sessions.agent-notifications`; `all` adds finished). It stays quiet for a
conversation that is on screen and for states from before the app attached.
There is one notification per conversation: it changes with the state, goes
away when the agent moves on or you open the conversation, and on Android 16
and newer it has a Live Update chip
(`sessions.agent-live-notifications`). It alerts once for each event, whether a
terminal is attached or not.

You can answer without opening the app:

- **A question with up to three answers** has a button for each. A long answer is
  cut on its button and shown in full in the text. With one or two answers there
  is also **Other…** to type your own.
- **A question with more answers** lists them with numbers and has an **Answer**
  field: pick one of the offered answers, or type its number, its words or an
  answer of your own.
- **An approval** has **Approve** and **Deny** (or the agent's own choices).
  On the lock screen, everything but a refusal asks to unlock the phone first
  (Android 12 and later).
- **A finished or failed turn** has **Reply**, which sends a prompt.
- **Several questions at once, or one with several answers to tick,** have an
  **Answer** button that opens the card in the Chat View.

When an answer does not reach the agent (the connection is down, somebody
answered in the terminal first, the agent takes no text of your own), a
notification says so. A tap opens
the Chat View on the conversation. Hosts that you follow only in the Chat View,
with no terminal attached, notify too. Details are in the
[tmux plugin](tmux-plugin.md#agent-notifications) guide.

An agent's own terminal notification (Claude Code's "Claude is waiting for your
input", OSC 9, 777 or 99) would be a second one for the same event, so the app
drops it in a tmux session whose host's daemon is connected and notifies about
its agents. The terminal notification does not say which pane it comes from, so
the match is the host and the wording: a title that starts with an agent name
(Claude, Codex, OpenCode, Antigravity, agy) or a text with "waiting for your
input", "needs your permission" or "needs your attention". Other terminal
notifications (a finished build, `notify-send`) are shown as usual, and with
`sessions.agent-notifications` set to `off` nothing is dropped.

The agent list of the new-conversation sheet and the model picker come from the
host's daemon. When that request fails (a timeout right after the daemon
restarted) the app does not remember an empty list: the sheet asks once more
after three seconds, and the model picker asks again the next time it opens.
Only a 404 (an older daemon) is remembered.

## Support per agent

The daemon declares what each agent supports. "Partial" says why.

| Feature | Claude | Codex | OpenCode | agy |
| --- | --- | --- | --- | --- |
| Conversation | yes | yes | yes | yes |
| Status | hooks | app-server and hooks | server events | hooks |
| Approvals | yes, through the hook | yes, through the app-server | yes, through the server | partial: read from the screen, answered with keys |
| Questions | yes | partial: read as a dialog | partial: as permission requests | partial: read from the screen |
| Model switch | yes, when idle | partial: needs the app-server, applies from the next prompt | partial: needs the server | yes, applies from the next prompt |
| Effort switch | yes, also at work | needs the app-server | needs the server (the model's variant) | yes |
| Permission modes | yes, switchable | shown, read-only | `plan` agent shown, read-only | no |
| Usage and pace | yes | yes, from the app-server | yes, with an OpenCode Go allowance | where the host config has numbers |
| Activity (tasks) | yes | background terminals | background shells | no |
| Panels (followed logs) | yes | yes | yes | yes |
| Queue count (`N queued`) and every queued prompt | yes, from the transcript | yes, from the app-server | yes, from the inbox | yes, from its log |
| Edit queued prompts | all together | one by one, not those with an image that is no file | one by one, not those with files, agents or skills | all together |
| Usage limit card | yes | yes, a window at 100 % | no live channel | yes, from its log |
| Saved resets | in its terminal (`/limit-reset`) | yes | has none | yes, while a window of it is open |
| Effort and context share | yes, from the status line (needs `tmux-harness statusline`) | effort, and the context share from token usage | effort (model variant); cost, no context share | effort (model id suffix); tokens in context, no share, no cost |
| Artifacts | yes | no | no | no |
| Image chips | yes | no | no | no |
| `!` shell cards | yes | not verified | not verified | not verified |
| Resume after close | yes | yes | partial: only when the session id is certain | yes |
| [Shelf](#shelf) | yes | yes | only when the session id is certain | yes |
| [Edit an earlier prompt](#edit-an-earlier-prompt) in a new chat | yes | yes, a prompt that started a turn | yes, through the server | no |
| [Name and pin](#info-sheet) | yes | yes | yes | yes |
| Warning on the approval card | yes, from the prompt in the terminal | none reported | none reported | none reported |
| Interrupt | Escape | app-server | server | Escape |
| Compaction | live row (`PreCompact` hook, screen fallback without hooks) and divider with trigger and tokens | divider only (the `compacted` record; no trigger) | divider only, with the trigger (`auto` or `manual`) | divider only, from the summary message; no live row |
| Agent errors | yes, from the transcript | yes, from the rollout (retries too); not verified against a rollout that holds one | yes, from the database | no structured error: the card above the composer, read from the screen |
| Send to background | yes, Ctrl+B | no: Codex has no key that moves a running command to the background | no: Ctrl+B pages the diff viewer, commands move to the background by themselves after their timeout | yes, Ctrl+B (read from agy's hint "Press ctrl+b to send a long task to the background."; not verified against a running agy) |

Other agents (for example Gemini) appear with hooks or screen rules, no
transcript at first and keys for input.

## Window size

The terminal behind the Chat View stays attached to tmux. While the chat is
shown it does not size the tmux windows: the app keeps the terminal's size when
the keyboard opens, and asks `tmux-harnessd` to set tmux's `ignore-size` flag on
the phone's clients (`POST /v1/clients/ignore-size`), also after a reconnect.
Showing the terminal clears the flag, and the window gets the phone's size. When
the phone is the only client, tmux uses its size anyway. After a reconnect the
window can have the phone's size for a moment, until the flag is set. An older
daemon does not know the request, and a terminal over mosh is not found; there,
the window can still change size.

A program that asked for focus reports (DECSET 1004) is told that it lost the
focus while the chat covers its terminal.

## Data use

Made for a phone on a poor connection:

- An answer the app already has is not sent again: the app names the version it holds (`If-None-Match`), and an
  unchanged conversation, conversation list, agent list or file costs a few hundred bytes. The answers are kept in
  memory only.
- Long tool input and output, diffs and the output of `!` commands arrive as previews of 256 characters. Opening
  one fetches the rest; until it is there the preview shows with "Loading the rest…", and "Could not load the rest.
  Tap to try again" when that fails.
- While an agent writes, only the added text is sent (`deltas=1`), and the conversation list gets only the fields that
  changed.
- Answers are compressed (gzip).

This needs a `tmux-harnessd` with the `etag`, `compact-items`, `item-deltas` and `session-deltas` capabilities
(`/v1/health`). An older one ignores the request and sends everything, as before. Compressing the SSH
connection (`Compression yes`) helps with what is left.

## Battery

While the app is not on screen, tmux over ssh would keep sending redraws (agent spinners) to the phone.
After `sessions.background.pause-output-after` seconds (30) the terminal sessions that run `ssh::tmux`
stop reading them, and after `sessions.background.suspend-tmux-after` seconds (120) the phone's tmux
clients are suspended on each host through `tmux-harnessd`; both undo themselves when the app is shown.
The Chat View's socket keeps working meanwhile, so notifications still arrive. An older daemon without
`/v1/clients/suspend` is skipped. Details: [Background battery saving](terminal-settings.md#background-battery-saving).

The same sessions are also checked for a dead connection when the app comes back and when the network
changes: if a host's daemon does not answer at all within 4 seconds, its `ssh` is ended so that `ssh::tmux`
reconnects at once instead of after ssh's keepalive ([details](terminal-settings.md#dead-connections)).

## Troubleshooting

**The Chat View shows "Reconnect" and no conversations.** No daemon answered.
Tap **Reconnect**: every bookmarked host whose socket does not answer gets a
new session that runs `sessions.chat.connect-command`. If it keeps failing,
check that the SSH session of the host is open and that the host runs
`tmux-harnessd`.

**The socket is missing.** Look for `$PREFIX/tmp/tpp-chatd-<host>.sock`. A
missing file means the forward is not up: the SSH configuration has no
`LocalForward` for that host, `PREFIX` is not set in the `ssh` environment, or
the connection ended. A stale file blocks a new forward unless the host has
`StreamLocalBindUnlink yes`. On the host, the daemon's socket is
`$XDG_RUNTIME_DIR/tmux-harness/<name>.sock`.

**Some features are missing.** An old daemon does not offer every endpoint, and
the app hides what it does not send: the model and mode rows, the activity
button, artifacts, usage and pace, closing and reordering (the row comes back
with the daemon's reason). Update `tmux-harnessd` on the host.

**"Hooks inactive — status read from the screen".** The agent started before
the hooks were installed, or its hook configuration does not call
`tmux-harness hook`. The state then comes from the screen and may lag. Add the
hooks and restart the agent; resuming the conversation is enough.

**A prompt may not have been received.** The daemon reports on every send
whether the agent took the prompt (its transcript, a hook or its API shows it,
or it queued the prompt while working). The app says so only when it did not,
in a small line under the prompt's bubble:

- **Could not be sent** (red "!"): the daemon refused the send, or the
  connection was away for too long.
- **Waiting for the connection** (amber "…"): the prompt never left the phone.
  It goes out by itself, in the order written, when the connection is back
  within 10 minutes, also when another conversation, the terminal or another
  app is on screen; after that it could not be sent. **Send now** tries at
  once.
- **May not have arrived** (amber "?"): nothing confirmed the prompt, 15
  seconds after a send the composer took, or 30 seconds after sending when the
  daemon sends no report (never while the agent is working). It may still
  arrive; the line then goes away.

When the connection breaks off during a send, the app asks the daemon what became
of the prompt as soon as it is back. A prompt that never came is sent then, one that
was typed is not typed again. A daemon from before this feature cannot tell; the
line then stays until the conversation shows the prompt.
It does not matter whether the host is reached over SSH or through the web page by
then: a prompt belongs to its host, and goes the way that is there. An error of the
page's server or of a proxy before it counts as a broken connection, not as a refusal.

Prompts that have not arrived are kept on the phone with their attachments, in
the app's private storage and outside of backups. When the app was closed or
stopped by Android in between, they are in their conversation again and follow
the same rules: one that never left the phone goes out, for one that did the
daemon is asked first. The daemon remembers a prompt for an hour; when it is
asked later than 50 minutes after the send, the prompt is not sent again by
itself but marked "May not have arrived". A prompt that could not be sent is
kept for 30 days unless it is sent again or deleted. Text and attachments still
in the composer are not kept.

**Send again** stands next to "Could not be sent", and a trash button ends each
of these lines: it deletes the prompt from the phone, and one still waiting is
then not sent. One that may have arrived can still show up. A tap on the line shows why
(for example that there is no connection to the host), and offers **Send
again** (with its attachments), **Edit** (the text and attachments back in the
composer, below what is written there), **Delete** and **Open terminal**. Sending again replaces text that
meanwhile stands in the terminal's composer; that text stays in the Chat View's
composer. The images of a prompt that is not delivered open from the phone's
own copies. A menu open in the terminal still gets a card, which offers to
close it.

**A host is missing in the new conversation sheet.** It is not connected and
not listed. Add it to `sessions.chat.hosts` or connect it first.
