# Agent Instructions

## Android builds on remote workers

Run Gradle on a remote worker inside the repository's Android dev shell (`nix develop`, also available as `nix develop .#android`); do not invoke `./gradlew` outside it. The shell provides JDK 17, Gradle, Android platforms 35/36, build-tools 35.0.0/36.0.0 and NDK 29.0.14206865, sets `ANDROID_HOME`/`ANDROID_SDK_ROOT`, and points AGP at the SDK's Nix-provided `aapt2` through `GRADLE_OPTS`. Example from the repository root on the worker:

```sh
nix develop --accept-flake-config -c ./gradlew --no-daemon \
  :termux-shared:testDebugUnitTest :app:testDebugUnitTest :app:assembleDebug
```

Maven Central rate-limits (HTTP 429) the shared addresses of remote workers and GitHub's runners. The build therefore resolves from Google's Maven Central mirror (`https://maven-central.storage-download.googleapis.com/maven2/`) first, with Maven Central as the fallback: plugins (`settings.gradle`), the build script and all projects (`build.gradle`), and the Android runtimes Robolectric downloads at test time (`robolectric.dependency.repo.url`). No `~/.m2` seeding or `mavenLocal()` init script is needed; keep new repositories behind the mirror.

A full debug build in this shell compiled the native NDK targets for arm64-v8a, armeabi-v7a, x86 and x86_64 without any NDK patching. Do not treat Java-only tasks as proof the APK build works.

`just apk` (debug) and `just apk-release` (five release APKs) build the APKs with `nix build` (`.#apk`, `.#apk-release`), `just update-deps` regenerates `nix/deps.json`; pass nix flags after the recipe (`--builders ... --max-jobs 0`) and use `SIGN=0` where rbw is unavailable. See `docs/en/nix-builds.md`.

### New actions and `tpp action`

Every action a gesture can be bound to (`TerminalGestureAction`) must also run from the shell with
`tpp action NAME`. When you add an action, in the same change: add it to `ACTIONS` in
`pkgs/tpp-cli/src/action.rs` (same order as the enum; `TppActionCoverageTest` fails otherwise), handle
it in `TermuxService.actionCommand` if it needs arguments, document it in `docs/en/terminal-settings.md`
(the action table and "Running actions from the shell") and, where a group fits (like `tpp tmux next`),
add the shorter command too.

### Keeping the TermuxPP comparison current

[`docs/en/termuxpp-differences.md`](docs/en/termuxpp-differences.md) is the maintained comparison between TermuxPP and upstream Termux. When a change affects runtime behavior, Android package identity, permissions, prefix/bootstrap handling, companion or helper integration, package names, or update feeds, verify the resulting behavior against the current source and upstream, then update the comparison in the same change. Keep compatibility behavior distinct from intentional fork differences and refresh source links when implementation moves.

## Chat view and tmux-harness

The Chat View's host side is [tmux-harness](https://github.com/pschmitt/tmux-harness) (it
replaced `tpp-chatd`): `tmux-harnessd`, one daemon per tmux server on the host, finds the agent
panes, follows transcripts and states, sends input and approvals, and serves uploads, directories,
files and usage. It listens on a Unix socket only, which the phone's ssh configuration forwards to
`$PREFIX/tmp/tpp-chatd-<host>.sock`, where the app finds it. Read its
[design](https://github.com/pschmitt/tmux-harness/blob/main/docs/design.md) before changing the
chat protocol, and put host-side chat work there. Facts about an agent come from its
structured channels (hooks, transcripts, app-server or server events); reading
its pane is the last resort (tmux-harness `AGENTS.md`).

### Two Chat Views, and only one that grows

`sessions.chat.engine: web` shows the page of tmux-harness in place of the native Chat View, which will go
in the end. So the native one (`ChatOverlayController` and what only it uses) gets repairs only: a new feature goes into
the page (`crates/tmux-harness-web/web` in tmux-harness), or into its library for Android (`android/shell`
there) if it needs the phone. What both use stays maintained here: hosts and gateway, notifications, sidebars,
shortcuts, the outbox. The page never gets a way to a shell or a file
([`ChatPageController`](app/src/main/java/com/termux/app/chat/ChatPageController.java)).

### Chat View documentation

[`docs/en/chat-view.md`](docs/en/chat-view.md) is the Chat View's guide: setup
(host daemon, socket forwarding, settings), how it looks and what it does.
Every change to the Chat View's behaviour, settings, gestures or supported
agents updates it in the same commit; screenshots in it come from the
Robolectric screenshot tests with made-up data, never a real session.

### Feature parity across agents

The Chat View treats every agent the same (Claude, Claude Work, Codex,
OpenCode, agy): a feature built for one (question and approval cards, model
and mode pickers, activity, artifacts, completions, notifications, resume) is
built for all in the same change, together with its host side in
tmux-harness. Where an agent cannot support it, the UI says so instead of
silently missing it.

## Performance

The app and its helpers run all day on phones, next to the user's agents.
Nothing polls, redraws or relayouts when nothing changed: gate periodic work
on a change signal, keep work off the UI thread, and draw only what is
visible (a selectable `TextView` inside a `ScrollView` re-records the whole
text on every invalidate; see `ChatCodeView`). When you notice such waste,
fix it in the same change or right after, without waiting to be asked, and
say what you measured. Host-side chat work follows the same rule in
tmux-harness (`AGENTS.md`, "Performance" in its design).

## Rust formatting

Run `cargo fmt --all --manifest-path M` for each of `Cargo.toml` (the tpp
workspace), `pkgs/nixpp/source/Cargo.toml` and
`pkgs/zellij-termuxpp/Cargo.toml` before committing Rust changes. The
`Rust format` workflow fails on unformatted code. Formatting needs no build
and may run locally.
