//! `tpp shortcuts`: list and run the scripts of `~/.config/termuxpp/shortcuts`.
//!
//! The app knows where the shortcuts are (the guest's and the native config directories) and runs them in a
//! session or in the background; `--foreground` runs one right here instead, in the calling terminal.

use std::path::Path;
use std::process::Command;

use tpp_session::client::{
    Exchange, ExchangeError, SocketExchange, COMMAND_TIMEOUT, COMPLETION_TIMEOUT,
};
use tpp_session::json::{self, Value};

const HELP: &str = "Usage: tpp shortcuts [list] [--json]
       tpp shortcuts [run] NAME [--foreground|--background|--session] [-- ARGS...]
List or run the scripts of ~/.config/termuxpp/shortcuts (the Nix guest's first, then the native ones).

Commands:
  list                 The shortcuts, where they run and how
  cat NAME             Print the script of NAME
  run NAME             Run NAME as it is set up: in a new session, or in the background for
                       shortcuts/tasks/ and scripts with a \"# termuxpp: background\" line

Options for run:
  -f, --foreground     Run it here, in this terminal, and show its output (exit status is NAME's)
  -b, --background     Run it in the background, without a session
  -s, --session        Run it in a new terminal session
  -- ARGS...           Arguments for the script

`tpp shortcuts NAME` is short for `tpp shortcuts run NAME`.
";

/// How to run a shortcut; `None` is the way the shortcut asks for.
#[derive(Clone, Copy, PartialEq, Debug)]
enum Mode {
    Foreground,
    Background,
    Session,
}

pub fn run(words: &[String], mut json_output: bool) -> i32 {
    let mut args = words.iter().map(String::as_str).peekable();
    while args.peek() == Some(&"--json") {
        args.next();
        json_output = true;
    }
    match args.peek().copied() {
        None => list(json_output),
        Some("-h" | "--help" | "help") => {
            print!("{}", crate::ctx::color_help(HELP));
            0
        }
        Some("list" | "ls") => {
            args.next();
            for arg in args {
                match arg {
                    "--json" => json_output = true,
                    _ => {
                        err!("shortcuts list: unexpected argument '{arg}'");
                        return 2;
                    }
                }
            }
            list(json_output)
        }
        Some("cat" | "show") => {
            args.next();
            let rest: Vec<&str> = args.filter(|arg| *arg != "--json").collect();
            let [name] = rest.as_slice() else {
                err!("shortcuts cat: give one shortcut name");
                return 2;
            };
            cat(name)
        }
        Some(_) => {
            if args.peek() == Some(&"run") {
                args.next();
            }
            run_shortcut(args.collect(), json_output)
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

fn shortcuts(timeout: std::time::Duration) -> Result<Vec<Value>, String> {
    let result = request(
        Value::Array(vec![Value::string("shortcuts"), Value::string("list")]),
        timeout,
    )?;
    Ok(result.as_array().map(<[Value]>::to_vec).unwrap_or_default())
}

fn text(value: &Value, key: &str) -> String {
    match value.get(key) {
        Some(Value::String(text)) => text.clone(),
        _ => String::new(),
    }
}

fn flag(value: &Value, key: &str) -> bool {
    value.get(key).is_some_and(Value::truthy)
}

fn list(json_output: bool) -> i32 {
    let items = match shortcuts(COMMAND_TIMEOUT) {
        Ok(items) => items,
        Err(error) => {
            err!("shortcuts: {error}");
            return 1;
        }
    };
    if json_output {
        let text = Value::Array(items).to_pretty();
        if crate::ctx::use_color() {
            println!("{}", json::colorize(&text));
        } else {
            println!("{text}");
        }
        return 0;
    }
    if items.is_empty() {
        eprintln!("No shortcuts. Put scripts in ~/.config/termuxpp/shortcuts/.");
        return 0;
    }
    let width = items
        .iter()
        .map(|item| text(item, "name").chars().count())
        .max()
        .unwrap_or(0);
    for item in &items {
        let mode = if flag(item, "background") {
            "background"
        } else {
            "session"
        };
        let side = if flag(item, "guest") {
            "guest"
        } else {
            "native"
        };
        println!(
            "{:width$}  {mode:10}  {side:6}  ~/{}",
            text(item, "name"),
            text(item, "home_path")
        );
    }
    0
}

fn cat(name: &str) -> i32 {
    let request = Value::Array(vec![
        Value::string("shortcuts"),
        Value::string("cat"),
        Value::string(name),
    ]);
    match request_text(request) {
        Ok(text) => {
            use std::io::Write as _;
            let mut out = std::io::stdout().lock();
            let _ = out.write_all(text.as_bytes());
            let _ = out.flush();
            0
        }
        Err(error) => {
            err!("shortcuts cat: {error}");
            1
        }
    }
}

fn request_text(request_value: Value) -> Result<String, String> {
    match request(request_value, COMMAND_TIMEOUT)? {
        Value::String(text) => Ok(text),
        other => Err(format!(
            "unexpected reply from TermuxPP: {}",
            other.to_compact()
        )),
    }
}

fn run_shortcut(words: Vec<&str>, json_output: bool) -> i32 {
    let mut name = None;
    let mut mode = None;
    let mut script_args: Vec<String> = Vec::new();
    let mut words = words.into_iter();
    while let Some(word) = words.next() {
        let wanted = match word {
            "--" => {
                script_args.extend(words.by_ref().map(str::to_owned));
                break;
            }
            "-f" | "--foreground" | "--here" => Mode::Foreground,
            "-b" | "--background" => Mode::Background,
            "-s" | "--session" => Mode::Session,
            "--json" => {
                continue;
            }
            _ if word.starts_with('-') || name.is_some() => {
                err!("shortcuts run: unexpected argument '{word}'");
                return 2;
            }
            _ => {
                name = Some(word);
                continue;
            }
        };
        if mode.is_some_and(|mode| mode != wanted) {
            err!("shortcuts run: choose one of --foreground, --background and --session");
            return 2;
        }
        mode = Some(wanted);
    }
    let Some(name) = name else {
        err!("shortcuts run: which shortcut? See: tpp shortcuts list");
        return 2;
    };

    if mode == Some(Mode::Foreground) {
        return foreground(name, &script_args);
    }
    let mut options = vec![("name".to_owned(), Value::string(name))];
    if let Some(mode) = mode {
        options.push((
            "background".to_owned(),
            Value::Bool(mode == Mode::Background),
        ));
    }
    options.push((
        "args".to_owned(),
        Value::Array(script_args.iter().map(Value::string).collect()),
    ));
    let result = match request(
        Value::Array(vec![
            Value::string("shortcuts"),
            Value::string("run"),
            Value::Object(options),
        ]),
        COMMAND_TIMEOUT,
    ) {
        Ok(result) => result,
        Err(error) => {
            err!("shortcuts run: {error}");
            return 1;
        }
    };
    if json_output {
        println!("{}", result.to_pretty());
    }
    0
}

/// Whether this tpp runs in the Nix guest (as opposed to the native TermuxPP prefix).
fn in_guest() -> bool {
    Path::new("/run/current-system").exists()
}

/// Run the shortcut in this terminal, on its own side: a guest script in the guest, a native one natively.
fn foreground(name: &str, args: &[String]) -> i32 {
    let items = match shortcuts(COMMAND_TIMEOUT) {
        Ok(items) => items,
        Err(error) => {
            err!("shortcuts run: {error}");
            return 1;
        }
    };
    let Some(item) = items.iter().find(|item| text(item, "name") == name) else {
        err!("shortcuts run: no shortcut named '{name}'. See: tpp shortcuts list");
        return 1;
    };
    let guest_script = flag(item, "guest");
    let home_path = text(item, "home_path");
    let native_path = text(item, "path");
    let mut command = match (in_guest(), guest_script) {
        // Same side: run the script directly, with this shell's environment.
        (true, true) => {
            let home = std::env::var("HOME").unwrap_or_default();
            let script = Path::new(&home).join(&home_path);
            make_executable(&script);
            let mut command = Command::new(&script);
            command.args(args);
            command
        }
        (false, false) => {
            make_executable(Path::new(&native_path));
            let mut command = Command::new(&native_path);
            command.args(args);
            command
        }
        // A native script from the guest: through the native side.
        (true, false) => {
            let mut command = Command::new("nixpp");
            command
                .args(["login", "--outer", "--", &native_path])
                .args(args);
            command
        }
        // A guest script from the native side: in a guest login shell.
        (false, true) => {
            let mut command = Command::new("nixpp");
            command
                .args(["login", "--", "bash", "-lc", "exec \"$HOME/$0\" \"$@\""])
                .arg(&home_path)
                .args(args);
            command
        }
    };
    match command.status() {
        Ok(status) => status.code().unwrap_or(1),
        Err(error) => {
            err!("shortcuts run: cannot run {name}: {error}");
            127
        }
    }
}

/// Give a script written without the executable bit that bit, as the app does; a Nix store link already has it.
fn make_executable(script: &Path) {
    use std::os::unix::fs::PermissionsExt;
    if let Ok(metadata) = std::fs::metadata(script) {
        let mode = metadata.permissions().mode();
        if mode & 0o100 == 0 {
            let _ = std::fs::set_permissions(script, std::fs::Permissions::from_mode(mode | 0o700));
        }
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
    if prior.contains(&"--") {
        return Vec::new();
    }
    let names = || {
        shortcuts(COMPLETION_TIMEOUT)
            .unwrap_or_default()
            .iter()
            .map(|item| text(item, "name"))
            .collect::<Vec<_>>()
    };
    let candidates: Vec<String> = match prior.as_slice() {
        [] => ["cat", "list", "run", "--help", "--json"]
            .into_iter()
            .map(str::to_owned)
            .chain(if current.starts_with('-') {
                Vec::new()
            } else {
                names()
            })
            .collect(),
        ["run" | "cat" | "show"] => names(),
        ["cat" | "show", _] => Vec::new(),
        ["list" | "ls"] => vec!["--json".to_owned()],
        _ => {
            let chosen = prior.iter().any(|word| {
                matches!(
                    *word,
                    "-f" | "--foreground" | "--here" | "-b" | "--background" | "-s" | "--session"
                )
            });
            let mut options = vec!["--"];
            if !chosen {
                options.extend(["--foreground", "--background", "--session"]);
            }
            options.into_iter().map(str::to_owned).collect()
        }
    };
    candidates
        .into_iter()
        .filter(|word| word.starts_with(current.as_str()))
        .collect()
}
