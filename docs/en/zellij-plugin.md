# Zellij plugin

TermuxPP can list, switch and create Zellij tabs from the same sidebar and window
picker used for tmux. The plugin works through the terminal stream, including
over SSH. Start or attach to Zellij as usual.

Tested with Zellij 0.46.0 and the default Termux terminal engine. Keep Zellij
mouse mode on. When Zellij's `mirror_session` is enabled, switching tabs also
switches the other clients, as it does when you use Zellij's own controls.

## Install

From the repository root, run `nix build .#zellij-termuxpp`. The plugin is at
`result/share/zellij/plugins/zellij-termuxpp.wasm`. The flake also exposes
`lib.zellij.packagesFor pkgs` for callers with their own Nixpkgs.

For a Cargo build, use a Rust toolchain with the `wasm32-wasip1` target installed.

```sh
cargo build --manifest-path pkgs/zellij-termuxpp/Cargo.toml --release --locked --target wasm32-wasip1
```

Cargo writes the plugin to
`pkgs/zellij-termuxpp/target/wasm32-wasip1/release/zellij-termuxpp.wasm`.
Use the absolute path to the WASM on the host that runs Zellij. Add it as a
borderless pane in the default tab template of your layout, for example in
`~/.config/zellij/layouts/default.kdl`:

```kdl
layout {
    default_tab_template {
        children
        pane size=1 borderless=true {
            plugin location="file:/absolute/path/to/zellij-termuxpp.wasm"
        }
    }
}
```

If you already use a default tab template, add the plugin pane to it. Allow the
plugin to read and change Zellij state. If the prompt is in the one-line bar,
click the bar to focus it, then press `y`. Tabs created with another layout
also need the plugin pane.

The plugin displays a **+** and one marker per tab. An asterisk marks the active
tab. Each control needs one rendered cell. If you have more tabs than fit in the
plugin pane, increase the height of the pane. Hiding the pane or turning off
mouse mode removes the tab controls from TermuxPP.

## Shell commands

Use `tpp zellij switcher` to open the picker and `tpp zellij next`,
`tpp zellij previous`, or `tpp zellij new` to control tabs in the visible
TermuxPP terminal. `tpp zj` is an alias. These commands use the same
multiplexer actions as `tpp tmux`. With `--json`, the reply names the action
`next-zellij-tab`, `previous-zellij-tab` or `new-zellij-tab`; the app runs the
shared `next-tmux-window`, `previous-tmux-window` and `new-tmux-window` actions.

## Protocol

The plugin attaches an OSC 8 hyperlink to each control cell using a private
`termuxpp://zellij/v2/` URL (version 1 `termuxpp://zellij/v1/` without agent fields is still accepted).
The URL ends in `new` for the create control, or
an unpadded URL-safe base64 record with tab-separated fields for each tab:

```text
z<TAB_ID>    DISPLAY_POSITION    ACTIVE    COMMAND    AGENT    PROMPT    TITLE
```

The position starts at one, and the active flag is either 0 or 1. `AGENT` is the most urgent OSC 7501
program status (`waiting`, `error`, `done`, `working`, `idle`) across the tab's panes, and `PROMPT` is
that record's message (both empty without one); the app shows non-idle states as icons in the sidebar and
window picker and raises agent notifications for them. TermuxPP reads
these records from the current screen and excludes the private URLs from its
link picker. Choosing a tab sends a mouse click to its control cell in that
terminal. The plugin finds the current position of the requested tab by its ID and switches the attached client.
