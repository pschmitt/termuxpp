//! `tpp voice`: dictate into the current terminal session with Android's speech recognizer,
//! without the keyboard's text field and its autocorrect.
//!
//! The app listens once and pastes the transcript into the session that was current when it
//! started; nothing is submitted. The command returns at once.

use tpp_session::client::SocketExchange;
use tpp_session::json::{self, Value};

const OPERATIONS: [&str; 3] = ["start", "stop", "toggle"];

const HELP: &str = "Usage: tpp voice [start|stop|toggle] [--language TAG] [--json]
Dictate into the current terminal session with Android's speech recognizer.

TermuxPP listens until you pause, then pastes what it understood into the session, like a paste
from the clipboard. Nothing is submitted: press Enter yourself. The keyboard is not involved, so
there is no autocorrect. The first use asks for the microphone permission.

Operations:
  toggle               Start listening, or stop and paste what was heard so far (the default)
  start                Start listening
  stop                 Stop listening and paste what was heard so far

Options:
  -l, --language TAG   Recognize this language, a BCP 47 tag like en-US or de-DE
                       (default: the device language)
  --json               Print the app's reply as JSON

The voice-input action does the same from a tap, a swipe, an extra key or the command palette.
TermuxPP must be on screen.
";

pub fn run(words: &[String], mut json_output: bool) -> i32 {
    let mut operation = None;
    let mut language = None;
    let mut words = words.iter();
    while let Some(word) = words.next() {
        match word.as_str() {
            "--json" => json_output = true,
            "-h" | "--help" | "help" => {
                print!("{}", crate::ctx::color_help(HELP));
                return 0;
            }
            "-l" | "--language" => match words.next() {
                Some(tag) if !tag.is_empty() => language = Some(tag.clone()),
                _ => {
                    err!("voice: {word} needs a language tag like en-US");
                    return 2;
                }
            },
            word if word.starts_with("--language=") => {
                language = Some(word["--language=".len()..].to_owned());
            }
            word if operation.is_none() && !word.starts_with('-') => {
                match crate::cli::resolve_prefix(word, OPERATIONS.iter().copied()) {
                    Ok(Some(found)) => operation = Some(found),
                    Ok(None) => {
                        err!("voice: unknown operation '{word}' (start, stop or toggle)");
                        return 2;
                    }
                    Err(matches) => {
                        err!(
                            "voice: ambiguous operation '{word}'. Matches: {}",
                            matches.join(", ")
                        );
                        return 2;
                    }
                }
            }
            word => {
                err!("voice: unexpected argument '{word}'");
                return 2;
            }
        }
    }
    let mut request = vec![
        Value::string("voice"),
        Value::string(operation.unwrap_or("toggle")),
    ];
    if let Some(language) = language.filter(|language| !language.is_empty()) {
        request.push(Value::string(language));
    }
    let exchange = SocketExchange::from_environment();
    let reply = match tpp_session::cli::request_app(&exchange, &Value::Array(request)) {
        Ok(reply) => reply.get("result").cloned().unwrap_or(Value::Null),
        Err(message) => {
            err!("voice: {message}");
            return 1;
        }
    };
    if json_output {
        let text = reply.to_pretty();
        if crate::ctx::use_color() {
            println!("{}", json::colorize(&text));
        } else {
            println!("{text}");
        }
        return 0;
    }
    if reply.get("listening").is_some_and(Value::truthy) {
        println!("listening");
    } else {
        println!("stopped");
    }
    0
}

/// The candidates for the last of `words`, the words behind `voice`.
pub fn complete(words: &[String]) -> Vec<String> {
    let word = words.last().map_or("", String::as_str);
    let mut candidates = vec!["--language", "--json"];
    if words.len() == 1 {
        candidates.splice(0..0, ["toggle", "start", "stop", "--help"]);
    }
    candidates
        .into_iter()
        .filter(|candidate| candidate.starts_with(word))
        .map(str::to_owned)
        .collect()
}
