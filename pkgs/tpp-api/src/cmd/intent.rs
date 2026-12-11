//! `intent`: `tpp intent start|broadcast|service [options]`.
//!
//! A TermuxPP command without a script ancestor. The options follow `am`
//! (`-a`, `-d`, `-t`, `-c`, `-n`, `-p`, `-f`, `--es KEY VALUE`, ...); the
//! request goes to the app as a JSON object on standard input (the app builds
//! the intent and starts it from its own process) and the app answers with a
//! JSON object, or with `{"API_ERROR": ...}` when it failed.
use crate::{Call, Io};

pub const USAGE: &str = include_str!("../help/intent.txt");
const NAME: &str = "tpp intent";

/// The request for the app, as JSON text.
#[derive(Debug, Default, PartialEq, Eq)]
struct Request {
    kind: String,
    action: Option<String>,
    data: Option<String>,
    mime: Option<String>,
    categories: Vec<String>,
    component: Option<String>,
    package: Option<String>,
    flags: Vec<String>,
    /// (type, key, value)
    extras: Vec<(&'static str, String, String)>,
    ordered: bool,
    foreground: bool,
}

fn quote(s: &str) -> String {
    let mut out = String::with_capacity(s.len() + 2);
    out.push('"');
    for c in s.chars() {
        match c {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if (c as u32) < 0x20 => out.push_str(&format!("\\u{:04x}", c as u32)),
            c => out.push(c),
        }
    }
    out.push('"');
    out
}

impl Request {
    fn to_json(&self) -> String {
        let mut fields = vec![format!("\"kind\":{}", quote(&self.kind))];
        let mut optional = |key: &str, value: &Option<String>| {
            if let Some(v) = value {
                fields.push(format!("\"{key}\":{}", quote(v)));
            }
        };
        optional("action", &self.action);
        optional("data", &self.data);
        optional("type", &self.mime);
        optional("component", &self.component);
        optional("package", &self.package);
        let list = |items: &[String]| {
            let quoted: Vec<String> = items.iter().map(|i| quote(i)).collect();
            format!("[{}]", quoted.join(","))
        };
        if !self.categories.is_empty() {
            fields.push(format!("\"categories\":{}", list(&self.categories)));
        }
        if !self.flags.is_empty() {
            fields.push(format!("\"flags\":{}", list(&self.flags)));
        }
        if !self.extras.is_empty() {
            let extras: Vec<String> = self
                .extras
                .iter()
                .map(|(t, k, v)| format!("{{\"t\":\"{t}\",\"k\":{},\"v\":{}}}", quote(k), quote(v)))
                .collect();
            fields.push(format!("\"extras\":[{}]", extras.join(",")));
        }
        if self.ordered {
            fields.push("\"ordered\":true".to_string());
        }
        if self.foreground {
            fields.push("\"foreground\":true".to_string());
        }
        format!("{{{}}}", fields.join(","))
    }
}

enum Parsed {
    Help,
    Request(Box<Request>),
    Error(String),
}

fn parse(args: &[String]) -> Parsed {
    let Some(kind) = args.first() else {
        return Parsed::Help;
    };
    if matches!(kind.as_str(), "help" | "-h" | "--help") {
        return Parsed::Help;
    }
    if !matches!(kind.as_str(), "start" | "broadcast" | "service") {
        return Parsed::Error(format!(
            "{NAME}: unknown command '{kind}' (expected start, broadcast or service)"
        ));
    }
    let mut req = Request {
        kind: kind.clone(),
        ..Request::default()
    };
    let mut i = 1;
    while i < args.len() {
        let arg = args[i].as_str();
        i += 1;
        // --long=value and -xVALUE
        let (name, mut inline) = match arg.split_once('=') {
            Some((n, v)) if n.starts_with("--") => (n.to_string(), Some(v.to_string())),
            _ if arg.starts_with('-') && !arg.starts_with("--") && arg.len() > 2 => {
                (arg[..2].to_string(), Some(arg[2..].to_string()))
            }
            _ => (arg.to_string(), None),
        };
        macro_rules! value {
            () => {
                match inline.take() {
                    Some(v) => v,
                    None => match args.get(i) {
                        Some(v) => {
                            i += 1;
                            v.clone()
                        }
                        None => {
                            return Parsed::Error(format!("{NAME}: option {name} needs a value"))
                        }
                    },
                }
            };
        }
        match name.as_str() {
            "-h" | "--help" => return Parsed::Help,
            "-a" | "--action" => req.action = Some(value!()),
            "-d" | "--data" => req.data = Some(value!()),
            "-t" | "--type" => req.mime = Some(value!()),
            "-c" | "--category" => req.categories.push(value!()),
            "-n" | "--component" => req.component = Some(value!()),
            "-p" | "--package" => req.package = Some(value!()),
            "-f" | "--flags" => {
                let v = value!();
                req.flags.extend(
                    v.split([',', '|'])
                        .map(str::trim)
                        .filter(|f| !f.is_empty())
                        .map(String::from),
                );
            }
            "--ordered" if inline.is_none() && kind == "broadcast" => req.ordered = true,
            "--foreground" if inline.is_none() && kind == "service" => req.foreground = true,
            "--es" | "--ez" | "--ei" | "--el" | "--ef" | "--eu" | "--esa" => {
                let t: &'static str = match name.as_str() {
                    "--es" => "s",
                    "--ez" => "z",
                    "--ei" => "i",
                    "--el" => "l",
                    "--ef" => "f",
                    "--eu" => "u",
                    _ => "sa",
                };
                if inline.is_some() {
                    return Parsed::Error(format!(
                        "{NAME}: {name} takes KEY and VALUE as separate arguments"
                    ));
                }
                let (Some(key), Some(val)) = (args.get(i), args.get(i + 1)) else {
                    return Parsed::Error(format!("{NAME}: option {name} needs KEY and VALUE"));
                };
                if let Err(e) = check_extra(t, key, val) {
                    return Parsed::Error(format!("{NAME}: {name} {key}: {e}"));
                }
                req.extras.push((t, key.clone(), val.clone()));
                i += 2;
            }
            other if other.starts_with('-') => {
                return Parsed::Error(format!("{NAME}: unknown option {other}"))
            }
            other => {
                return Parsed::Error(format!("{NAME}: unexpected argument '{other}'"));
            }
        }
    }
    Parsed::Request(Box::new(req))
}

fn check_extra(t: &str, key: &str, value: &str) -> Result<(), String> {
    if key.is_empty() {
        return Err("the key is empty".to_string());
    }
    let int = |v: &str| {
        let (neg, digits) = match v.strip_prefix('-') {
            Some(d) => (true, d),
            None => (false, v.strip_prefix('+').unwrap_or(v)),
        };
        let parsed = match digits
            .strip_prefix("0x")
            .or_else(|| digits.strip_prefix("0X"))
        {
            Some(h) => i128::from_str_radix(h, 16),
            None => digits.parse::<i128>(),
        };
        parsed
            .map(|n| if neg { -n } else { n })
            .map_err(|_| format!("'{v}' is not a number"))
    };
    match t {
        "z" if !matches!(value.to_ascii_lowercase().as_str(), "true" | "false") => {
            Err(format!("'{value}' is not true or false"))
        }
        "i" => {
            let n = int(value)?;
            if i32::try_from(n).is_ok() {
                Ok(())
            } else {
                Err(format!("'{value}' does not fit an integer"))
            }
        }
        "l" => {
            let n = int(value)?;
            if i64::try_from(n).is_ok() {
                Ok(())
            } else {
                Err(format!("'{value}' does not fit a long"))
            }
        }
        "f" if value.parse::<f32>().is_err() => Err(format!("'{value}' is not a number")),
        _ => Ok(()),
    }
}

pub fn run(args: &[String], io: &mut Io) -> i32 {
    match parse(args) {
        Parsed::Help => super::show_usage(io, USAGE),
        Parsed::Error(message) => super::invalid_argument(io, &message),
        Parsed::Request(req) => io.run_call(Call::new("Intent").stdin_bytes(req.to_json())),
    }
}

#[cfg(test)]
mod tests {
    use crate::testing::{run_fake, run_with, FakeTransport};

    fn json(args: &[&str]) -> String {
        let (outcome, calls) = run_fake("intent", args, b"", "{}");
        assert_eq!(
            outcome.status,
            0,
            "{}",
            String::from_utf8_lossy(&outcome.stdout)
        );
        assert_eq!(calls.len(), 1);
        assert_eq!(calls[0].method, "Intent");
        assert!(calls[0].args.is_empty());
        String::from_utf8(calls[0].stdin.clone()).unwrap()
    }

    fn fails(args: &[&str]) -> String {
        let t = FakeTransport::replying("{}");
        let outcome = run_with("intent", args, b"", &t, &[]);
        assert_eq!(outcome.status, 1);
        assert!(t.calls().is_empty(), "{args:?} reached the app");
        String::from_utf8_lossy(&outcome.stdout).into_owned()
    }

    #[test]
    fn a_view_intent() {
        assert_eq!(
            json(&[
                "start",
                "-a",
                "android.intent.action.VIEW",
                "-d",
                "https://example.org"
            ]),
            r#"{"kind":"start","action":"android.intent.action.VIEW","data":"https://example.org"}"#
        );
    }

    #[test]
    fn long_options_attached_values_and_repeats() {
        assert_eq!(
            json(&[
                "start",
                "--action=a.B",
                "--type",
                "text/plain",
                "-c",
                "c.One",
                "--category",
                "c.Two",
                "-n",
                "pkg/.Cls",
                "-ppkg",
                "-f",
                "NEW_TASK,0x20",
                "-f",
                "CLEAR_TOP|SINGLE_TOP",
            ]),
            r#"{"kind":"start","action":"a.B","type":"text/plain","component":"pkg/.Cls","package":"pkg","categories":["c.One","c.Two"],"flags":["NEW_TASK","0x20","CLEAR_TOP","SINGLE_TOP"]}"#
        );
    }

    #[test]
    fn extras_of_every_type() {
        assert_eq!(
            json(&[
                "broadcast", "--es", "s", "a \"b\"\n", "--ez", "z", "TRUE", "--ei", "i", "-5",
                "--el", "l", "0x10", "--ef", "f", "1.5", "--eu", "u", "content://x/1", "--esa",
                "sa", "a,b,,c",
            ]),
            "{\"kind\":\"broadcast\",\"extras\":[{\"t\":\"s\",\"k\":\"s\",\"v\":\"a \\\"b\\\"\\n\"},\
             {\"t\":\"z\",\"k\":\"z\",\"v\":\"TRUE\"},{\"t\":\"i\",\"k\":\"i\",\"v\":\"-5\"},\
             {\"t\":\"l\",\"k\":\"l\",\"v\":\"0x10\"},{\"t\":\"f\",\"k\":\"f\",\"v\":\"1.5\"},\
             {\"t\":\"u\",\"k\":\"u\",\"v\":\"content://x/1\"},{\"t\":\"sa\",\"k\":\"sa\",\"v\":\"a,b,,c\"}]}"
        );
    }

    #[test]
    fn command_specific_options() {
        assert_eq!(
            json(&["broadcast", "-a", "x", "--ordered"]),
            r#"{"kind":"broadcast","action":"x","ordered":true}"#
        );
        assert_eq!(
            json(&["service", "-n", "p/.S", "--foreground"]),
            r#"{"kind":"service","component":"p/.S","foreground":true}"#
        );
        assert!(fails(&["start", "-a", "x", "--ordered"]).contains("unknown option --ordered"));
        assert!(fails(&["broadcast", "-a", "x", "--foreground"])
            .contains("unknown option --foreground"));
    }

    #[test]
    fn bad_arguments_never_reach_the_app() {
        assert!(fails(&["nope"]).contains("unknown command 'nope'"));
        assert!(fails(&["start", "-a"]).contains("option -a needs a value"));
        assert!(fails(&["start", "--es", "k"]).contains("needs KEY and VALUE"));
        assert!(fails(&["start", "--ei", "k", "x1"]).contains("'x1' is not a number"));
        assert!(fails(&["start", "--ei", "k", "4294967296"]).contains("does not fit"));
        assert!(fails(&["start", "--ez", "k", "yes"]).contains("not true or false"));
        assert!(fails(&["start", "--ef", "k", "x"]).contains("not a number"));
        assert!(fails(&["start", "stray"]).contains("unexpected argument 'stray'"));
        assert!(fails(&["start", "--bogus"]).contains("unknown option --bogus"));
    }

    #[test]
    fn help_needs_no_app() {
        let t = FakeTransport::replying("{}");
        for args in [&[][..], &["--help"], &["start", "-h"]] {
            let outcome = run_with("intent", args, b"", &t, &[]);
            assert_eq!(outcome.status, 0);
            assert!(String::from_utf8_lossy(&outcome.stdout).starts_with("Usage: tpp intent"));
        }
        assert!(t.calls().is_empty());
    }
}
