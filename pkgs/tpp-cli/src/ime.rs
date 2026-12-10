//! `tpp ime`: switch what the terminal offers the on-screen keyboard (voice and image input) for
//! the running app, without editing config.yaml.
//!
//! The app keeps the override in memory: it lasts until TermuxPP is restarted or updated, and
//! `reset` returns to the configuration (`keyboard.voice-input`, `keyboard.image-input`).

use tpp_session::client::SocketExchange;
use tpp_session::json::{self, Value};

const NAMES: [&str; 2] = ["voice", "image"];
const OPERATIONS: [&str; 5] = ["on", "off", "toggle", "reset", "status"];

const HELP: &str = "Usage: tpp ime [voice|image] [on|off|toggle|reset|status] [--json]
Switch what the terminal offers the on-screen keyboard, until TermuxPP restarts.

Inputs:
  voice                The keyboard's voice input (Gboard's microphone). While it is on, the
                       terminal is a text field for the keyboard, so it also autocorrects,
                       suggests and capitalizes words, and may hold a word back until it is done.
  image                Pasting images from the keyboard (screenshots, GIFs, stickers)

Operations:
  on, off, toggle      Override the configured setting
  reset                Follow config.yaml again (keyboard.voice-input, keyboard.image-input)
  status               Show the current state (the default)

Without arguments, tpp ime shows both inputs. An override lasts until the app is restarted or
updated; to change the default, set keyboard.voice-input or keyboard.image-input in config.yaml.
";

pub fn run(words: &[String], mut json_output: bool) -> i32 {
    let mut name = None;
    let mut operation = None;
    for word in words {
        match word.as_str() {
            "--json" => json_output = true,
            "-h" | "--help" | "help" => {
                print!("{}", crate::ctx::color_help(HELP));
                return 0;
            }
            word if name.is_none() && operation.is_none() => {
                match crate::cli::resolve_prefix(word, NAMES.iter().copied()) {
                    Ok(Some(found)) => name = Some(found),
                    Ok(None) => {
                        err!("ime: unknown input '{word}' (voice or image)");
                        return 2;
                    }
                    Err(matches) => {
                        err!(
                            "ime: ambiguous input '{word}'. Matches: {}",
                            matches.join(", ")
                        );
                        return 2;
                    }
                }
            }
            word if name.is_some() && operation.is_none() => {
                match crate::cli::resolve_prefix(word, OPERATIONS.iter().copied()) {
                    Ok(Some(found)) => operation = Some(found),
                    Ok(None) => {
                        err!("ime: unknown operation '{word}' (on, off, toggle, reset or status)");
                        return 2;
                    }
                    Err(matches) => {
                        err!(
                            "ime: ambiguous operation '{word}'. Matches: {}",
                            matches.join(", ")
                        );
                        return 2;
                    }
                }
            }
            word => {
                err!("ime: unexpected argument '{word}'");
                return 2;
            }
        }
    }
    let mut request = vec![Value::string("ime")];
    if let (Some(name), Some(operation)) = (name, operation) {
        if operation != "status" {
            request.push(Value::string(name));
            request.push(Value::string(operation));
        }
    }
    let exchange = SocketExchange::from_environment();
    let reply = match tpp_session::cli::request_app(&exchange, &Value::Array(request)) {
        Ok(reply) => reply.get("result").cloned().unwrap_or(Value::Null),
        Err(message) => {
            err!("ime: {message}");
            return 1;
        }
    };
    let shown: Vec<&str> = name.map_or_else(|| NAMES.to_vec(), |name| vec![name]);
    if json_output {
        let value = match name {
            Some(name) => reply.get(name).cloned().unwrap_or(Value::Null),
            None => reply,
        };
        let text = value.to_pretty();
        if crate::ctx::use_color() {
            println!("{}", json::colorize(&text));
        } else {
            println!("{text}");
        }
        return 0;
    }
    for name in shown {
        let Some(state) = reply.get(name) else {
            err!("ime: TermuxPP did not report {name}; update the app");
            return 1;
        };
        let on_off = |key: &str| {
            if state.get(key).is_some_and(Value::truthy) {
                "on"
            } else {
                "off"
            }
        };
        let source = match state.get("override") {
            Some(Value::Bool(_)) => format!("override; config.yaml: {}", on_off("configured")),
            _ => "config.yaml".to_owned(),
        };
        println!("{name:<6} {:<4} ({source})", on_off("enabled"));
    }
    0
}

/// The candidates for the last of `words`, the words behind `ime`.
pub fn complete(words: &[String]) -> Vec<String> {
    let candidates: &[&str] = match words {
        [_] => &["voice", "image", "--help", "--json"],
        [_, _] => &["on", "off", "toggle", "reset", "status", "--json"],
        _ => &["--json"],
    };
    let word = words.last().map_or("", String::as_str);
    candidates
        .iter()
        .filter(|candidate| candidate.starts_with(word))
        .map(|candidate| (*candidate).to_owned())
        .collect()
}
