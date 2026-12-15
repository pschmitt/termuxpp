//! Command groups that are part of the tpp binary and take over the whole
//! command line behind their name, as opposed to the table commands whose output
//! the dispatcher renders.
//!
//! For example `tpp session`, the terminal session control of the app.

use std::ffi::OsString;
use std::io::Write;

use tpp_session::cli::{self, Environment};
use tpp_session::client::SocketExchange;

/// The groups: the word after `tpp` and the one-line description.
pub const GROUPS: &[(&str, &str)] = &[
    (
        "action",
        "Run a bindable action of the app, like next-tmux-window",
    ),
    ("boot", "List boot scripts, run them and show their logs"),
    (
        "ime",
        "Switch the keyboard's voice and image input until the app restarts",
    ),
    ("session", tpp_session::SUMMARY),
    ("settings", "Reload app properties and styling"),
    (
        "shortcuts",
        "List and run the scripts of ~/.config/termuxpp/shortcuts",
    ),
    (
        "timers",
        "List, run and reload the timers of ~/.config/termuxpp/timers",
    ),
    ("tmux", "Attach to remote tmux from the shell"),
    ("ui", "Show, hide or toggle the TermuxPP interface"),
    (
        "voice",
        "Dictate into the current session with the speech recognizer",
    ),
    ("zellij", "Open the window picker and control Zellij tabs"),
    ("zj", "Alias for zellij"),
];

pub fn is_native(name: &str) -> bool {
    GROUPS.iter().any(|(n, _)| *n == name)
}

fn strings(args: &[OsString]) -> Vec<String> {
    args.iter()
        .map(|a| a.to_string_lossy().into_owned())
        .collect()
}

fn expand_action(name: &str, words: &mut [String]) -> bool {
    let actions = match name {
        "settings" => &["reload"][..],
        _ => &tpp_session::complete::ACTIONS,
    };
    let Some(word) = words.iter_mut().find(|word| word.as_str() != "--json") else {
        return true;
    };
    match crate::cli::resolve_prefix(word, actions.iter().copied()) {
        Ok(Some(action)) => *word = action.to_owned(),
        Ok(None) => {}
        Err(matches) => {
            eprintln!(
                "tpp: {name}: ambiguous command '{word}'. Matches: {}",
                matches.join(", ")
            );
            return false;
        }
    }
    true
}

/// Run a group with the arguments behind its name. `lead_json` is a
/// `--json` in front of the group name; the session command takes it in
/// front of its own command, like it does after it.
pub fn run(name: &str, args: &[OsString], lead_json: bool) -> i32 {
    debug_assert!(is_native(name));
    if name == "action" {
        return crate::action::run(&strings(args), lead_json);
    }
    if matches!(name, "tmux" | "zellij" | "zj") {
        return crate::tmux::run(args, lead_json, name == "tmux");
    }
    if name == "ui" {
        return crate::ui::run(&strings(args), lead_json);
    }
    if name == "ime" {
        return crate::ime::run(&strings(args), lead_json);
    }
    if name == "voice" {
        return crate::voice::run(&strings(args), lead_json);
    }
    if name == "shortcuts" {
        return crate::shortcuts::run(&strings(args), lead_json);
    }
    if name == "boot" {
        return crate::boot::run(&strings(args), lead_json);
    }
    if name == "timers" {
        return crate::timers::run(&strings(args), lead_json);
    }
    if name == "settings" {
        let mut words = strings(args);
        if !expand_action(name, &mut words) {
            return 2;
        }
        if words.is_empty()
            || words
                .iter()
                .any(|word| matches!(word.as_str(), "-h" | "--help" | "help"))
        {
            print!(
                "{}",
                crate::ctx::color_help(
                    "Usage: tpp settings reload [--json]\nReload app properties and styling.\n"
                )
            );
            return 0;
        }
        if words[0] != "reload" {
            eprintln!("tpp: settings: unknown command '{}'", words[0]);
            return 2;
        }
        let mut session_args = vec!["reload-settings".to_string()];
        if lead_json {
            session_args.push("--json".to_string());
        }
        session_args.extend_from_slice(&words[1..]);
        return run_session(&session_args);
    }
    let mut words = Vec::with_capacity(args.len() + 1);
    if lead_json {
        words.push("--json".to_string());
    }
    words.extend(strings(args));
    if words.first().is_none_or(|word| word != "__complete") && !expand_action(name, &mut words) {
        return 2;
    }
    run_session(&words)
}

fn run_session(args: &[String]) -> i32 {
    let stdout = std::io::stdout();
    let environment = Environment {
        color: crate::ctx::use_color(),
    };
    let exchange = SocketExchange::from_environment();
    let mut out = stdout.lock();
    let mut err = std::io::stderr().lock();
    if args
        .iter()
        .any(|arg| matches!(arg.as_str(), "-h" | "--help"))
    {
        let mut help = Vec::new();
        let status = cli::run(args, &exchange, &environment, &mut help, &mut err);
        let _ = out.write_all(crate::ctx::color_help(&String::from_utf8_lossy(&help)).as_bytes());
        return i32::from(status);
    }
    let status = cli::run(args, &exchange, &environment, &mut out, &mut err);
    let _ = out.flush();
    let _ = err.flush();
    i32::from(status)
}

/// The candidates for the last of `words`, the words behind the group name.
pub fn complete(name: &str, words: &[String]) -> Vec<String> {
    debug_assert!(is_native(name));
    if name == "action" {
        return crate::action::complete(words);
    }
    if matches!(name, "tmux" | "zellij" | "zj") {
        return crate::tmux::complete(words, name == "tmux");
    }
    if name == "ui" {
        return crate::ui::complete(words);
    }
    if name == "ime" {
        return crate::ime::complete(words);
    }
    if name == "voice" {
        return crate::voice::complete(words);
    }
    if name == "shortcuts" {
        return crate::shortcuts::complete(words);
    }
    if name == "boot" {
        return crate::boot::complete(words);
    }
    if name == "timers" {
        return crate::timers::complete(words);
    }
    if name == "settings" {
        return match words {
            [word] => ["reload", "--help"]
                .into_iter()
                .filter(|s| s.starts_with(word))
                .map(str::to_owned)
                .collect(),
            [action, word] if action == "reload" => ["--help", "--json"]
                .into_iter()
                .filter(|s| s.starts_with(word))
                .map(str::to_owned)
                .collect(),
            _ => Vec::new(),
        };
    }
    tpp_session::complete::complete(words, &SocketExchange::from_environment())
}
