//! `tpp boot`: list, run and show the logs of the boot scripts of the native `~/.config/termuxpp/boot`.
//!
//! The app finds the scripts, reads their `metadata.yaml` and runs them with their output in
//! `~/.local/state/termuxpp/boot/NAME.log` of the native home; this is its command-line face over the session
//! socket, so it works from the Nix guest as well.

use std::time::Duration;

use tpp_session::client::{
    Exchange, ExchangeError, SocketExchange, COMMAND_TIMEOUT, COMPLETION_TIMEOUT,
};
use tpp_session::json::{self, Value};

const HELP: &str = "Usage: tpp boot [list] [--json]
       tpp boot log NAME [-n LINES] [-f] [-p]
       tpp boot run NAME
       tpp boot cat NAME
The scripts that run when the phone has booted: ~/.config/termuxpp/boot of the native home
(then ~/.config/termux/boot and ~/.termux/boot).

Commands:
  list                 The boot scripts, their environment and how their last run went
  log NAME             The output of NAME's last run (~/.local/state/termuxpp/boot/NAME.log)
  run NAME             Run NAME now, in the background, as at boot (its log starts over)
  cat NAME             Print the script of NAME

Options for log:
  -n, --lines LINES    Show the last LINES lines (default all)
  -f, --follow         Keep printing what NAME writes until it exits
  -p, --previous       The run before the last one (NAME.log.1)

metadata.yaml next to the scripts sets where one runs:
  lsprivilege.sh:
    environment: android   # /system/bin first, no LD_PRELOAD or LD_LIBRARY_PATH of the prefix
";

/// How much of a log the app sends at most.
const LOG_BYTES: i64 = 512 * 1024;

pub fn run(words: &[String], mut json_output: bool) -> i32 {
    let mut args = words.iter().map(String::as_str).peekable();
    while args.peek() == Some(&"--json") {
        args.next();
        json_output = true;
    }
    let command = args.next();
    let rest: Vec<&str> = args
        .filter(|arg| {
            if *arg == "--json" {
                json_output = true;
                false
            } else {
                true
            }
        })
        .collect();
    match command {
        None | Some("list" | "ls") => {
            if let Some(arg) = rest.first() {
                err!("boot list: unexpected argument '{arg}'");
                return 2;
            }
            list(json_output)
        }
        Some("-h" | "--help" | "help") => {
            print!("{}", crate::ctx::color_help(HELP));
            0
        }
        Some(command @ ("run" | "cat" | "show")) => {
            let [name] = rest.as_slice() else {
                err!("boot {command}: give one boot script name. See: tpp boot list");
                return 2;
            };
            if command == "run" {
                run_script(name, json_output)
            } else {
                cat(name)
            }
        }
        Some("log" | "logs") => log(&rest, json_output),
        Some(other) => {
            err!("boot: unknown command '{other}'. See: tpp boot --help");
            2
        }
    }
}

fn request(request: Value, timeout: Duration) -> Result<Value, String> {
    let reply = SocketExchange::from_environment()
        .exchange(&request, timeout)
        .map_err(|error| match error {
            ExchangeError::Unreachable(error) => {
                format!("cannot reach TermuxPP; open the app first ({error})")
            }
            ExchangeError::Failed(error) => error,
        })?;
    if let Some(error) = reply.get("error") {
        return Err(error.display());
    }
    Ok(reply.get("result").cloned().unwrap_or(Value::Null))
}

fn command(words: &[&str]) -> Value {
    Value::Array(
        std::iter::once("boot")
            .chain(words.iter().copied())
            .map(Value::string)
            .collect(),
    )
}

fn scripts(timeout: Duration) -> Result<Vec<Value>, String> {
    let result = request(command(&["list"]), timeout)?;
    Ok(result.as_array().map(<[Value]>::to_vec).unwrap_or_default())
}

fn text(value: &Value, key: &str) -> String {
    match value.get(key) {
        Some(Value::String(text) | Value::Number(text)) => text.clone(),
        _ => String::new(),
    }
}

fn flag(value: &Value, key: &str) -> bool {
    value.get(key).is_some_and(Value::truthy)
}

fn print_json(value: &Value) {
    let text = value.to_pretty();
    if crate::ctx::use_color() {
        println!("{}", json::colorize(&text));
    } else {
        println!("{text}");
    }
}

/// "running", "exit 0" or "never run", from a script's or a log's reply.
fn state(value: &Value) -> String {
    if flag(value, "running") {
        "running".to_owned()
    } else {
        match text(value, "exit") {
            exit if exit.is_empty() => "never run".to_owned(),
            exit => format!("exit {exit}"),
        }
    }
}

fn list(json_output: bool) -> i32 {
    let items = match scripts(COMMAND_TIMEOUT) {
        Ok(items) => items,
        Err(error) => {
            err!("boot: {error}");
            return 1;
        }
    };
    if json_output {
        print_json(&Value::Array(items));
        return 0;
    }
    if items.is_empty() {
        eprintln!("No boot scripts. Put scripts in ~/.config/termuxpp/boot/ of the native home.");
        return 0;
    }
    let width = items
        .iter()
        .map(|item| text(item, "name").chars().count())
        .max()
        .unwrap_or(0);
    for item in &items {
        let last = text(item, "last_run_local");
        let state = state(item);
        let state = if last.is_empty() {
            state
        } else {
            format!("{state} ({last})")
        };
        println!(
            "{:width$}  {:7}  {state:31}  {}",
            text(item, "name"),
            text(item, "environment"),
            text(item, "path")
        );
    }
    0
}

fn run_script(name: &str, json_output: bool) -> i32 {
    match request(command(&["run", name]), COMMAND_TIMEOUT) {
        Ok(result) => {
            if json_output {
                print_json(&result);
            } else {
                eprintln!("{name} started; follow it with: tpp boot log -f {name}");
            }
            0
        }
        Err(error) => {
            err!("boot run: {error}");
            1
        }
    }
}

fn cat(name: &str) -> i32 {
    match request(command(&["cat", name]), COMMAND_TIMEOUT) {
        Ok(Value::String(text)) => {
            use std::io::Write as _;
            let mut out = std::io::stdout().lock();
            let _ = out.write_all(text.as_bytes());
            let _ = out.flush();
            0
        }
        Ok(other) => {
            err!(
                "boot cat: unexpected reply from TermuxPP: {}",
                other.to_compact()
            );
            1
        }
        Err(error) => {
            err!("boot cat: {error}");
            1
        }
    }
}

fn read_log(name: &str, offset: u64, previous: bool) -> Result<Value, String> {
    let options = Value::Object(vec![
        ("max".to_owned(), Value::Number(LOG_BYTES.to_string())),
        ("offset".to_owned(), Value::Number(offset.to_string())),
        ("previous".to_owned(), Value::Bool(previous)),
    ]);
    request(
        Value::Array(vec![
            Value::string("boot"),
            Value::string("log"),
            Value::string(name),
            options,
        ]),
        COMMAND_TIMEOUT,
    )
}

fn log(rest: &[&str], json_output: bool) -> i32 {
    let mut name = None;
    let mut lines: usize = 0;
    let mut follow = false;
    let mut previous = false;
    let mut words = rest.iter();
    while let Some(word) = words.next() {
        let value = match *word {
            "-f" | "--follow" => {
                follow = true;
                continue;
            }
            "-p" | "--previous" => {
                previous = true;
                continue;
            }
            "-n" | "--lines" => words.next().copied(),
            word if word.starts_with("--lines=") => Some(&word["--lines=".len()..]),
            word if word.starts_with('-') => {
                err!("boot log: unexpected option '{word}'");
                return 2;
            }
            word => {
                if name.replace(word).is_some() {
                    err!("boot log: give one boot script name");
                    return 2;
                }
                continue;
            }
        };
        match value.and_then(|value| value.parse().ok()) {
            Some(count) => lines = count,
            None => {
                err!("boot log: --lines needs a number");
                return 2;
            }
        }
    }
    let Some(name) = name else {
        err!("boot log: which boot script? See: tpp boot list");
        return 2;
    };
    let reply = match read_log(name, 0, previous) {
        Ok(reply) => reply,
        Err(error) => {
            err!("boot log: {error}");
            return 1;
        }
    };
    if json_output {
        print_json(&reply);
        return 0;
    }
    let text = text(&reply, "text");
    if text.is_empty() && !follow {
        eprintln!("No log of {name} yet ({}).", self::text(&reply, "path"));
        return 0;
    }
    let all: Vec<&str> = text.lines().collect();
    let start = if lines == 0 {
        0
    } else {
        all.len().saturating_sub(lines)
    };
    use std::io::Write as _;
    let mut out = std::io::stdout().lock();
    for line in &all[start..] {
        let _ = writeln!(out, "{line}");
    }
    let _ = out.flush();
    if follow && !previous {
        drop(out);
        return follow_log(name, &reply);
    }
    0
}

/// Print what the log gains until its script exits. A run that starts over (a new boot, `tpp boot run`)
/// shrinks the log, and the new run is printed from its start.
fn follow_log(name: &str, first: &Value) -> i32 {
    use std::io::Write as _;
    let mut reply = first.clone();
    loop {
        if !flag(&reply, "running") && !text(&reply, "exit").is_empty() {
            return 0;
        }
        std::thread::sleep(Duration::from_secs(1));
        let size: u64 = text(&reply, "size").parse().unwrap_or(0);
        let mut next = match read_log(name, size, false) {
            Ok(next) => next,
            Err(error) => {
                err!("boot log: {error}");
                return 1;
            }
        };
        if text(&next, "size").parse::<u64>().unwrap_or(0) < size {
            next = match read_log(name, 0, false) {
                Ok(next) => next,
                Err(error) => {
                    err!("boot log: {error}");
                    return 1;
                }
            };
        }
        let mut out = std::io::stdout().lock();
        let _ = out.write_all(text(&next, "text").as_bytes());
        let _ = out.flush();
        reply = next;
    }
}

pub fn complete(words: &[String]) -> Vec<String> {
    let [prior @ .., current] = words else {
        return Vec::new();
    };
    let prior: Vec<&str> = prior
        .iter()
        .map(String::as_str)
        .filter(|word| *word != "--json")
        .collect();
    let names = || {
        scripts(COMPLETION_TIMEOUT)
            .unwrap_or_default()
            .iter()
            .map(|item| text(item, "name"))
            .collect::<Vec<_>>()
    };
    let log_options = || {
        ["--follow", "--previous", "--lines"]
            .into_iter()
            .map(str::to_owned)
            .collect::<Vec<_>>()
    };
    let candidates: Vec<String> = match prior.as_slice() {
        [] => ["list", "log", "run", "cat", "--help", "--json"]
            .into_iter()
            .map(str::to_owned)
            .collect(),
        ["run" | "cat" | "show"] => names(),
        ["log" | "logs"] => {
            let mut words = names();
            words.extend(log_options());
            words
        }
        ["log" | "logs", ..] if !prior.ends_with(&["-n"]) && !prior.ends_with(&["--lines"]) => {
            let named = prior[1..].iter().any(|word| !word.starts_with('-'));
            let mut words = if named { Vec::new() } else { names() };
            words.extend(log_options());
            words
        }
        ["list" | "ls"] => vec!["--json".to_owned()],
        _ => Vec::new(),
    };
    candidates
        .into_iter()
        .filter(|word| word.starts_with(current.as_str()))
        .collect()
}
