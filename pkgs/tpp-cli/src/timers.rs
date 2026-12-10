//! `tpp timers`: list, run and reload the timers of `~/.config/termuxpp/timers` and
//! `~/.config/termuxpp/cron`, and show their output.
//!
//! The app reads the `NAME.timer` files, arms the alarms and runs the commands; this is its
//! command-line face over the session socket.

use std::time::{SystemTime, UNIX_EPOCH};

use tpp_session::client::{
    Exchange, ExchangeError, SocketExchange, COMMAND_TIMEOUT, COMPLETION_TIMEOUT,
};
use tpp_session::json::{self, Value};

const HELP: &str = "Usage: tpp timers [list] [--json]
       tpp timers run NAME
       tpp timers reload [--json]
       tpp timers log NAME [-n LINES]
Timers run a command on a schedule: NAME.timer files in ~/.config/termuxpp/timers or
~/.config/termuxpp/cron (the Nix guest's first, then the native ones; timers/ wins over cron/).

Commands:
  list                 The timers, when they run next and how their last run went
  run NAME             Run NAME now, in the background (its schedule stays as it is)
  reload               Read the timer files again and rearm them (the app also notices changes
                       to the directories while it runs)
  log NAME             The output of NAME's last runs

Options for log:
  -n, --lines LINES    Show the last LINES lines (default 50, 0 for all that is kept)

A timer file:
  [Timer]
  Schedule=0 3 * * *       # cron, @daily, every 30m, or OnCalendar like Mon..Fri 08:00
  Persistent=true          # make up once for a time missed while the phone was off
  [Conditions]             # optional: Network=any|unmetered, Charging=, BatteryNotLow=, Idle=
  [Exec]
  Command=nixpp gc
  Timeout=10m
See docs/en/timers.md for everything.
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
                err!("timers list: unexpected argument '{arg}'");
                return 2;
            }
            list(json_output)
        }
        Some("-h" | "--help" | "help") => {
            print!("{}", crate::ctx::color_help(HELP));
            0
        }
        Some("run") => {
            let [name] = rest.as_slice() else {
                err!("timers run: give one timer name. See: tpp timers list");
                return 2;
            };
            simple(
                "run",
                Value::Array(vec![
                    Value::string("timers"),
                    Value::string("run"),
                    Value::string(*name),
                ]),
                json_output,
            )
        }
        Some("reload") => {
            if let Some(arg) = rest.first() {
                err!("timers reload: unexpected argument '{arg}'");
                return 2;
            }
            reload(json_output)
        }
        Some("log" | "logs") => log(&rest),
        Some(other) => {
            err!("timers: unknown command '{other}'. See: tpp timers --help");
            2
        }
    }
}

fn request(request: Value, timeout: std::time::Duration) -> Result<Value, String> {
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

fn timers(timeout: std::time::Duration) -> Result<Vec<Value>, String> {
    let result = request(
        Value::Array(vec![Value::string("timers"), Value::string("list")]),
        timeout,
    )?;
    Ok(result.as_array().map(<[Value]>::to_vec).unwrap_or_default())
}

fn text(value: &Value, key: &str) -> String {
    match value.get(key) {
        Some(Value::String(text)) => text.clone(),
        Some(Value::Number(text)) => text.clone(),
        _ => String::new(),
    }
}

fn flag(value: &Value, key: &str) -> bool {
    value.get(key).is_some_and(Value::truthy)
}

fn millis(value: &Value, key: &str) -> Option<i64> {
    match value.get(key) {
        Some(Value::Number(text)) => text.parse().ok(),
        _ => None,
    }
}

fn print_json(value: &Value) {
    let text = value.to_pretty();
    if crate::ctx::use_color() {
        println!("{}", json::colorize(&text));
    } else {
        println!("{text}");
    }
}

/// "in 3h 5m" or "12m ago" for an epoch time in milliseconds.
fn relative(when: i64) -> String {
    let now = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|duration| duration.as_millis() as i64)
        .unwrap_or(0);
    let delta = (when - now) / 1000;
    let span = human(delta.unsigned_abs());
    if delta >= 0 {
        format!("in {span}")
    } else {
        format!("{span} ago")
    }
}

fn human(seconds: u64) -> String {
    let (days, hours, minutes) = (seconds / 86400, seconds / 3600 % 24, seconds / 60 % 60);
    if days > 0 {
        format!("{days}d {hours}h")
    } else if hours > 0 {
        format!("{hours}h {minutes}m")
    } else if minutes > 0 {
        format!("{minutes}m")
    } else {
        format!("{seconds}s")
    }
}

fn list(json_output: bool) -> i32 {
    let items = match timers(COMMAND_TIMEOUT) {
        Ok(items) => items,
        Err(error) => {
            err!("timers: {error}");
            return 1;
        }
    };
    if json_output {
        print_json(&Value::Array(items));
        return 0;
    }
    if items.is_empty() {
        eprintln!("No timers. Put NAME.timer files in ~/.config/termuxpp/timers/.");
        return 0;
    }
    let rows: Vec<[String; 5]> = items.iter().map(row).collect();
    let mut widths = [0; 4];
    for row in &rows {
        for (width, cell) in widths.iter_mut().zip(row.iter()) {
            *width = (*width).max(cell.chars().count());
        }
    }
    for [name, schedule, next, last, side] in &rows {
        println!(
            "{name:w0$}  {schedule:w1$}  {next:w2$}  {last:w3$}  {side}",
            w0 = widths[0],
            w1 = widths[1],
            w2 = widths[2],
            w3 = widths[3]
        );
    }
    0
}

/// name, schedule, next run, last run, where it runs (and why it does not)
fn row(item: &Value) -> [String; 5] {
    let name = text(item, "name");
    let side = if flag(item, "guest") {
        "guest"
    } else {
        "native"
    };
    let place = format!("{side}  ~/{}", text(item, "home_path"));
    if !flag(item, "valid") {
        return [
            name,
            "invalid".to_owned(),
            "-".to_owned(),
            "-".to_owned(),
            format!("{place}: {}", text(item, "error")),
        ];
    }
    let schedule = text(item, "schedule");
    let next = if !flag(item, "enabled") {
        "disabled".to_owned()
    } else {
        match millis(item, "next") {
            Some(next) => format!("{} ({})", text(item, "next_local"), relative(next)),
            None => "-".to_owned(),
        }
    };
    let last = if flag(item, "running") {
        "running".to_owned()
    } else {
        match (millis(item, "last_start"), item.get("last_exit")) {
            (Some(start), Some(Value::Number(exit))) => {
                let status = match exit.as_str() {
                    "0" => "ok".to_owned(),
                    "124" => "timed out".to_owned(),
                    "-1" => "failed".to_owned(),
                    exit => format!("exit {exit}"),
                };
                format!("{status}, {}", relative(start))
            }
            (Some(start), _) => format!("started {}", relative(start)),
            _ => "never".to_owned(),
        }
    };
    [name, schedule, next, last, place]
}

fn simple(what: &str, request_value: Value, json_output: bool) -> i32 {
    match request(request_value, COMMAND_TIMEOUT) {
        Ok(result) => {
            if json_output {
                print_json(&result);
            }
            0
        }
        Err(error) => {
            err!("timers {what}: {error}");
            1
        }
    }
}

fn reload(json_output: bool) -> i32 {
    let result = match request(
        Value::Array(vec![Value::string("timers"), Value::string("reload")]),
        COMMAND_TIMEOUT,
    ) {
        Ok(result) => result,
        Err(error) => {
            err!("timers reload: {error}");
            return 1;
        }
    };
    if json_output {
        print_json(&result);
        return 0;
    }
    let count = |key| text(&result, key).parse::<u64>().unwrap_or(0);
    let mut line = format!("{} timers, {} armed", count("timers"), count("armed"));
    if count("ran") > 0 {
        line += &format!(", {} due now", count("ran"));
    }
    if count("invalid") > 0 {
        line += &format!(", {} invalid (see: tpp timers list)", count("invalid"));
    }
    println!("{line}");
    0
}

fn log(rest: &[&str]) -> i32 {
    let mut name = None;
    let mut lines: usize = 50;
    let mut words = rest.iter();
    while let Some(word) = words.next() {
        let value = match *word {
            "-n" | "--lines" => words.next().copied(),
            word if word.starts_with("--lines=") => Some(&word["--lines=".len()..]),
            word if word.starts_with('-') => {
                err!("timers log: unexpected option '{word}'");
                return 2;
            }
            word => {
                if name.replace(word).is_some() {
                    err!("timers log: give one timer name");
                    return 2;
                }
                continue;
            }
        };
        match value.and_then(|value| value.parse().ok()) {
            Some(count) => lines = count,
            None => {
                err!("timers log: --lines needs a number");
                return 2;
            }
        }
    }
    let Some(name) = name else {
        err!("timers log: which timer? See: tpp timers list");
        return 2;
    };
    let request_value = Value::Array(vec![
        Value::string("timers"),
        Value::string("log"),
        Value::string(name),
        Value::Number(LOG_BYTES.to_string()),
    ]);
    let text = match request(request_value, COMMAND_TIMEOUT) {
        Ok(Value::String(text)) => text,
        Ok(other) => {
            err!(
                "timers log: unexpected reply from TermuxPP: {}",
                other.to_compact()
            );
            return 1;
        }
        Err(error) => {
            err!("timers log: {error}");
            return 1;
        }
    };
    if text.is_empty() {
        eprintln!("No output of {name} yet.");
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
    0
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
        timers(COMPLETION_TIMEOUT)
            .unwrap_or_default()
            .iter()
            .map(|item| text(item, "name"))
            .collect::<Vec<_>>()
    };
    let candidates: Vec<String> = match prior.as_slice() {
        [] => ["list", "run", "reload", "log", "--help", "--json"]
            .into_iter()
            .map(str::to_owned)
            .collect(),
        ["run"] => names(),
        ["log" | "logs"] => {
            let mut words = names();
            words.extend(["--lines".to_owned()]);
            words
        }
        ["log" | "logs", ..] if !prior.ends_with(&["-n"]) && !prior.ends_with(&["--lines"]) => {
            vec!["--lines".to_owned()]
        }
        ["list" | "ls" | "reload"] => vec!["--json".to_owned()],
        _ => Vec::new(),
    };
    candidates
        .into_iter()
        .filter(|word| word.starts_with(current.as_str()))
        .collect()
}
