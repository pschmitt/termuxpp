//! `tpp action`: run one of the app's bindable actions, the ones a tap, a swipe, a key or a volume
//! button can be mapped to, from the shell.
//!
//! The app runs the action in the visible terminal screen, as if the gesture had done it.

use tpp_session::client::SocketExchange;
use tpp_session::json::{self, Value};

/// Every action of the app, which `tpp action list` also shows. The app is the source of truth, and its
/// unit test `TppActionCoverageTest` fails when this list lacks one.
pub const ACTIONS: &[&str] = &[
    "show-keyboard",
    "toggle-keyboard",
    "hide-keyboard",
    "toggle-text-input",
    "show-extra-keys",
    "hide-extra-keys",
    "toggle-extra-keys",
    "minimize-extra-keys",
    "next-session",
    "previous-session",
    "new-session",
    "open-left-sidebar",
    "open-right-sidebar",
    "open-session-switcher",
    "open-tmux-switcher",
    "next-tmux-window",
    "previous-tmux-window",
    "new-tmux-window",
    "open-menu",
    "open-palette",
    "open-shortcuts",
    "toggle-chat-view",
    "next-conversation",
    "previous-conversation",
    "font-size-up",
    "font-size-down",
    "voice-input",
    "run-command",
    "send-keys",
];

const HELP: &str = "Usage: tpp action NAME [--json]
       tpp action send-keys KEY... [--json]
       tpp action run-command [--context session|nix|outer] COMMAND [--json]
       tpp action list [--json]
Run an action of the app, like the ones a tap, a swipe or an extra key can be bound to.

  NAME         An action, like next-tmux-window, minimize-extra-keys or open-palette. A unique
               beginning is enough: tpp action minimize
  send-keys    Send keys to the terminal: names like ESC, TAB, ENTER or UP, characters like l, and
               the modifiers CTRL, ALT, SHIFT and FN that apply to the next key: tpp action send-keys CTRL l
  run-command  Run COMMAND in a new visible terminal session; --context picks where it runs
  list         Show the actions with their names

TermuxPP must be on screen.
";

pub fn run(words: &[String], mut json_output: bool) -> i32 {
    let mut name = None;
    let mut rest: Vec<&str> = Vec::new();
    let mut context = None;
    let mut iter = words.iter().map(String::as_str);
    while let Some(word) = iter.next() {
        match word {
            "--json" => json_output = true,
            "-h" | "--help" | "help" => {
                print!("{}", crate::ctx::color_help(HELP));
                return 0;
            }
            "--context" if matches!(name, Some("run-command")) => match iter.next() {
                Some(value @ ("session" | "nix" | "outer")) => context = Some(value),
                _ => {
                    err!("action: --context takes session, nix or outer");
                    return 2;
                }
            },
            word if name.is_none() && !word.starts_with('-') => name = Some(word),
            // Keys and the command are the words after the name, dashes included.
            word if matches!(name, Some("send-keys" | "run-command")) => rest.push(word),
            word => {
                err!("action: unexpected argument '{word}'");
                return 2;
            }
        }
    }
    let Some(name) = name else {
        err!("action: expected an action name, or 'list'");
        return 2;
    };
    if name == "list" {
        return list(json_output);
    }
    let action = match crate::cli::resolve_prefix(name, ACTIONS.iter().copied()) {
        Ok(Some(found)) => found,
        Ok(None) => {
            err!("action: unknown action '{name}'; see 'tpp action list'");
            return 2;
        }
        Err(matches) => {
            err!(
                "action: ambiguous action '{name}'. Matches: {}",
                matches.join(", ")
            );
            return 2;
        }
    };
    match action {
        "send-keys" | "run-command" if rest.is_empty() => {
            err!(
                "action: {action} needs {}",
                if action == "send-keys" {
                    "keys, like CTRL l"
                } else {
                    "a command"
                }
            );
            2
        }
        "send-keys" => perform_with(action, &[rest.join(" ")], json_output),
        "run-command" => {
            let mut arguments = vec![rest.join(" ")];
            arguments.extend(context.map(str::to_owned));
            perform_with(action, &arguments, json_output)
        }
        _ if !rest.is_empty() => {
            err!("action: {action} takes no arguments");
            2
        }
        _ => perform(action, json_output),
    }
}

/// Ask the app to run `action`; also what `tpp tmux next` and the like do.
pub fn perform(action: &str, json_output: bool) -> i32 {
    perform_with(action, &[], json_output)
}

/// Like [`perform`], but the JSON reply names the action `shown`: `tpp zellij new` runs the app's
/// `new-tmux-window` and reports `new-zellij-tab`.
pub fn perform_shown_as(action: &str, shown: &str, json_output: bool) -> i32 {
    match ask(&[Value::string("action"), Value::string(action)]) {
        Ok(mut reply) => {
            if let Value::Object(fields) = &mut reply {
                for (key, value) in fields.iter_mut() {
                    if key == "action" {
                        *value = Value::string(shown);
                    }
                }
            }
            if json_output {
                print_json(&reply);
            }
            0
        }
        Err(message) => {
            err!("{message}");
            1
        }
    }
}

/// Ask the app to run `action` with its arguments: the keys of send-keys, or the command of
/// run-command and the context it runs in.
fn perform_with(action: &str, arguments: &[String], json_output: bool) -> i32 {
    let mut request = vec![Value::string("action"), Value::string(action)];
    request.extend(arguments.iter().map(|argument| Value::string(argument)));
    match ask(&request) {
        Ok(reply) => {
            if json_output {
                print_json(&reply);
            }
            0
        }
        Err(message) => {
            err!("{message}");
            1
        }
    }
}

fn list(json_output: bool) -> i32 {
    let reply = match ask(&[Value::string("action"), Value::string("list")]) {
        Ok(reply) => reply,
        Err(message) => {
            err!("{message}");
            return 1;
        }
    };
    if json_output {
        print_json(&reply);
        return 0;
    }
    let Value::Array(rows) = &reply else {
        err!("action: unexpected reply from TermuxPP");
        return 1;
    };
    let width = rows
        .iter()
        .filter_map(|row| row.get("name"))
        .map(|name| name.display().len())
        .max()
        .unwrap_or(0);
    for row in rows {
        let name = row.get("name").map(Value::display).unwrap_or_default();
        let label = row.get("label").map(Value::display).unwrap_or_default();
        println!("{name:<width$}  {label}");
    }
    0
}

fn ask(request: &[Value]) -> Result<Value, String> {
    let exchange = SocketExchange::from_environment();
    tpp_session::cli::request_app(&exchange, &Value::Array(request.to_vec()))
        .map(|reply| reply.get("result").cloned().unwrap_or(Value::Null))
        .map_err(|message| format!("action: {message}"))
}

fn print_json(reply: &Value) {
    let text = reply.to_pretty();
    if crate::ctx::use_color() {
        println!("{}", json::colorize(&text));
    } else {
        println!("{text}");
    }
}

/// The candidates for the last of `words`, the words behind `action`.
pub fn complete(words: &[String]) -> Vec<String> {
    let word = words.last().map_or("", String::as_str);
    let mut candidates: Vec<&str> = vec!["--json"];
    if words.len() == 1 {
        candidates.splice(0..0, ["list", "--help"]);
        candidates.extend(ACTIONS.iter().copied());
    }
    candidates
        .into_iter()
        .filter(|candidate| candidate.starts_with(word))
        .map(str::to_owned)
        .collect()
}
