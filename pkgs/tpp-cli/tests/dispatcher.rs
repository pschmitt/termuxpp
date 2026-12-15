//! End to end tests of the tpp binary. The command table is the one built into
//! the binary and the commands are the ones of `tpp-api`; the app is played by
//! the test: `am` is a stub that logs the broadcast, and the test connects to
//! the sockets that the broadcast names, as the app does, to read what the
//! command forwarded on standard input and to answer.

#![cfg(target_os = "linux")]

use std::fs;
use std::io::{self, BufRead, BufReader, Read, Write};
use std::os::linux::net::SocketAddrExt;
use std::os::unix::fs::PermissionsExt;
use std::os::unix::net::{SocketAddr, UnixListener, UnixStream};
use std::path::PathBuf;
use std::process::{Child, Command, Output, Stdio};
use std::time::{Duration, Instant};

struct Fixture {
    dir: PathBuf,
}

/// What the app received: the arguments of the broadcast and the standard
/// input that the command forwarded.
struct Call {
    args: Vec<String>,
    stdin: Vec<u8>,
}

impl Call {
    /// The value of the string extra `--es KEY VALUE`.
    fn extra(&self, key: &str) -> Option<&str> {
        self.args
            .windows(3)
            .find(|w| (w[0] == "--es" || w[0] == "-e") && w[1] == key)
            .map(|w| w[2].as_str())
    }

    fn method(&self) -> &str {
        self.extra("api_method").expect("no api_method")
    }

    /// Whether the broadcast carries the extra `FLAG KEY VALUE` (as in
    /// `--ez force true`).
    fn has(&self, flag: &str, key: &str, value: &str) -> bool {
        self.args
            .windows(3)
            .any(|w| w[0] == flag && w[1] == key && w[2] == value)
    }
}

fn connect(name: &str) -> io::Result<UnixStream> {
    UnixStream::connect_addr(&SocketAddr::from_abstract_name(name)?)
}

impl Fixture {
    fn new(name: &str) -> Fixture {
        let dir = std::env::temp_dir().join(format!("tpp-test-{}-{name}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(dir.join("usr/libexec/tpp/plugins")).unwrap();
        fs::create_dir_all(dir.join("usr/bin")).unwrap();
        let fx = Fixture { dir };
        // The arguments go to $AM_LOG, NUL separated; the file with the suffix
        // .done marks the log as complete.
        fx.script(
            "../../bin/am",
            "printf '%s\\0' \"$@\" > \"$AM_LOG\"; : > \"$AM_LOG.done\"",
        );
        fx
    }

    fn libexec(&self) -> PathBuf {
        self.dir.join("usr/libexec/tpp")
    }

    fn am_log(&self) -> PathBuf {
        self.dir.join("am.log")
    }

    fn script(&self, rel: &str, body: &str) {
        let path = self.libexec().join(rel);
        fs::write(&path, format!("#!/bin/sh\n{body}\n")).unwrap();
        fs::set_permissions(&path, fs::Permissions::from_mode(0o755)).unwrap();
    }

    fn plugin(&self, name: &str, body: &str) {
        self.script(&format!("plugins/{name}"), body);
    }

    fn command(&self, args: &[&str]) -> Command {
        let mut cmd = Command::new(env!("CARGO_BIN_EXE_tpp"));
        cmd.args(args)
            .env_clear()
            .env("PATH", "/usr/bin:/bin")
            .env("TPP_API_AM", self.dir.join("usr/bin/am"))
            .env("AM_LOG", self.am_log())
            .env("TPP_PLUGIN_DIR", self.libexec().join("plugins"))
            .env("TMPDIR", &self.dir)
            .stdin(Stdio::null());
        cmd
    }

    /// Run a command that does not call the app.
    fn run(&self, args: &[&str]) -> Output {
        self.command(args).output_retry().unwrap()
    }

    /// Run a command that calls the app, which answers `reply`.
    fn app(&self, args: &[&str], reply: &[u8]) -> (Output, Call) {
        self.app_with(args, reply, |_| {})
    }

    fn app_with(
        &self,
        args: &[&str],
        reply: &[u8],
        tweak: impl Fn(&mut Command),
    ) -> (Output, Call) {
        // Running a stub that a test has just written can fail with ETXTBSY
        // (text file busy) while a parallel test forks; that lasts for moments.
        for _ in 0..100 {
            let mut cmd = self.command(args);
            tweak(&mut cmd);
            let (o, call) = self.play_app(cmd, reply);
            if !String::from_utf8_lossy(&o.stderr).contains("Text file busy") {
                return (o, call);
            }
            std::thread::sleep(Duration::from_millis(20));
        }
        panic!("the am stub stays busy");
    }

    fn play_app(&self, mut cmd: Command, reply: &[u8]) -> (Output, Call) {
        let log = self.am_log();
        let done = self.dir.join("am.log.done");
        let _ = fs::remove_file(&log);
        let _ = fs::remove_file(&done);
        let mut child: Child = cmd
            .stdout(Stdio::piped())
            .stderr(Stdio::piped())
            .spawn()
            .unwrap();

        // Wait for the broadcast, or for the command to end without one
        let deadline = Instant::now() + Duration::from_secs(20);
        let mut args = Vec::new();
        loop {
            if done.exists() {
                args = fs::read(&log)
                    .unwrap()
                    .split(|b| *b == 0)
                    .map(|a| String::from_utf8_lossy(a).into_owned())
                    .collect::<Vec<_>>();
                args.pop(); // after the last NUL
                break;
            }
            if child.try_wait().unwrap().is_some() {
                break;
            }
            assert!(Instant::now() < deadline, "no broadcast from tpp");
            std::thread::sleep(Duration::from_millis(5));
        }
        let mut call = Call {
            args,
            stdin: Vec::new(),
        };
        if !call.args.is_empty() {
            let name = |key: &str| -> String {
                call.extra(key)
                    .unwrap_or_else(|| panic!("no {key}: {:?}", call.args))
                    .to_string()
            };
            let (to_app, from_app) = (name("socket_input"), name("socket_output"));
            // The command waits for the reply socket before it forwards
            // anything
            let mut answer = connect(&from_app).unwrap();
            let mut input = connect(&to_app).unwrap();
            input
                .set_read_timeout(Some(Duration::from_secs(10)))
                .unwrap();
            let _ = input.read_to_end(&mut call.stdin);
            let _ = answer.write_all(reply);
            // dropping the connection ends the reply
        }
        (child.wait_with_output().unwrap(), call)
    }
}

/// Running a script that a test has just written can fail with ETXTBSY (text
/// file busy) when a parallel test forks while the file is still open for
/// writing; that lasts for moments only.
trait OutputRetry {
    fn output_retry(&mut self) -> io::Result<Output>;
}

impl OutputRetry for Command {
    fn output_retry(&mut self) -> io::Result<Output> {
        let mut o = self.output()?;
        for _ in 0..50 {
            let busy = o.status.code() == Some(126)
                && String::from_utf8_lossy(&o.stderr).contains("Text file busy");
            if !busy {
                break;
            }
            std::thread::sleep(Duration::from_millis(20));
            o = self.output()?;
        }
        Ok(o)
    }
}

impl Drop for Fixture {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.dir);
    }
}

fn out(o: &Output) -> String {
    String::from_utf8_lossy(&o.stdout).into_owned()
}

fn err(o: &Output) -> String {
    String::from_utf8_lossy(&o.stderr).into_owned()
}

fn code(o: &Output) -> i32 {
    o.status.code().unwrap()
}

const BATTERY: &[u8] = b"{\"percentage\": 85, \"status\": \"FULL\"}\n";

#[test]
fn groups_default_to_list_or_get() {
    let fx = Fixture::new("default-actions");
    for (group, action, reply) in [
        ("clipboard", "get", b"hello".as_slice()),
        ("contacts", "list", b"[]".as_slice()),
        ("notification", "list", b"[]".as_slice()),
        ("sms", "list", b"[]".as_slice()),
        ("usb", "list", b"[]".as_slice()),
        ("sensor", "list", b"[]".as_slice()),
    ] {
        let (default, default_call) = fx.app(&[group], reply);
        let (explicit, explicit_call) = fx.app(&[group, action], reply);
        assert_eq!(code(&default), code(&explicit), "{group}");
        assert_eq!(default.stdout, explicit.stdout, "{group}");
        assert_eq!(default_call.method(), explicit_call.method(), "{group}");
    }
}

#[test]
fn api_errors_fail_in_human_and_json_modes() {
    let fx = Fixture::new("api-errors");
    for command in ["battery", "location"] {
        let reply = br#"{"API_ERROR":"permission denied"}"#;
        let (human, _) = fx.app(&[command], reply);
        assert_ne!(code(&human), 0, "{command}");
        assert!(out(&human).is_empty(), "{command}");
        assert!(err(&human).contains("permission denied"), "{command}");
        let (json, _) = fx.app(&["--json", command], reply);
        assert_ne!(code(&json), 0, "{command}");
        assert!(out(&json).contains("\"error\""), "{command}");
    }
}

#[test]
fn help_respects_color_controls() {
    let fx = Fixture::new("help-color");
    for args in [
        &["--help"][..],
        &["contacts", "list", "--help"][..],
        &["settings", "--help"][..],
        &["session", "--help"][..],
    ] {
        let colored = fx
            .command(args)
            .env("CLICOLOR_FORCE", "1")
            .output_retry()
            .unwrap();
        assert_eq!(code(&colored), 0, "{args:?}");
        assert!(
            out(&colored).contains("\x1b["),
            "{args:?}: {}",
            out(&colored)
        );
        let plain = fx
            .command(args)
            .env("CLICOLOR_FORCE", "1")
            .env("NO_COLOR", "1")
            .output_retry()
            .unwrap();
        assert!(!out(&plain).contains("\x1b["), "{args:?}");
    }
}

#[test]
fn bare_usage_and_usage_errors_use_stderr_colors() {
    let fx = Fixture::new("usage-stderr-color");
    for args in [&[][..], &["wifi", "unknown"], &["--unknown"]] {
        let output = fx
            .command(args)
            .env("CLICOLOR_FORCE", "1")
            .output_retry()
            .unwrap();
        assert_eq!(code(&output), 2);
        assert!(out(&output).is_empty());
        assert!(err(&output).contains("\x1b[1;36mUsage:"), "{args:?}");
        let output = fx
            .command(args)
            .env("CLICOLOR_FORCE", "1")
            .env("NO_COLOR", "1")
            .output_retry()
            .unwrap();
        assert!(!err(&output).contains("\x1b["), "{args:?}");
    }
}

#[test]
fn structured_read_commands_render_human_and_json_results() {
    let fx = Fixture::new("structured-commands");
    let commands: &[&[&str]] = &[
        &["battery"],
        &["audio", "info"],
        &["camera", "info"],
        &["call-log"],
        &["contacts", "list"],
        &["location"],
        &["keystore", "list"],
        &["saf", "dirs"],
        &["sensor", "list"],
        &["sms", "list"],
        &["notification", "list"],
        &["tts", "engines"],
        &["telephony", "cell-info"],
        &["telephony", "device-info"],
        &["usb", "list"],
        &["volume"],
        &["wifi", "connection"],
        &["wifi", "scan"],
    ];
    for command in commands {
        let (human, _) = fx.app(command, b"[{\"name\":\"example\",\"count\":2}]\n");
        assert_eq!(code(&human), 0, "{command:?}: {}", err(&human));
        let expected = if *command == ["location"] {
            "name: example\ncount: 2\n"
        } else {
            "- name: example\n  count: 2\n"
        };
        assert_eq!(out(&human).trim_end(), expected.trim_end(), "{command:?}");
        let mut args = vec!["--json"];
        args.extend_from_slice(command);
        let (json, _) = fx.app(&args, b"[{\"name\":\"example\",\"count\":2}]\n");
        assert_eq!(code(&json), 0, "{command:?}: {}", err(&json));
        assert_eq!(
            out(&json).trim_end(),
            "[\n  {\n    \"name\": \"example\",\n    \"count\": 2\n  }\n]",
            "{command:?}"
        );
    }
}

#[test]
fn silent_actions_acknowledge_requests() {
    let fx = Fixture::new("silent-actions");
    let commands: &[&[&str]] = &[
        &["vibrate", "-d", "100"],
        &["toast", "hello"],
        &["torch", "on"],
        &["notification", "send", "-t", "hello"],
        &["notification", "remove", "example"],
        &["notification", "create-channel", "example", "Example"],
        &["notification", "delete-channel", "example"],
        &["media", "play"],
        &["media", "pause"],
        &["media", "stop"],
        &["brightness", "100"],
        &["clipboard", "set", "example"],
        &["wifi", "enable"],
        &["wifi", "disable"],
        &["telephony", "call", "123"],
        &["media", "scan", "/example"],
        &["sms", "send", "-n", "123", "example"],
        &["infrared", "transmit", "-f", "38000", "100,100"],
        &["tts", "speak", "example"],
        &["download", "https://example.invalid/file"],
        &["wallpaper", "-u", "https://example.invalid/image"],
    ];
    for command in commands {
        let (human, _) = fx.app(command, b"");
        assert_eq!(code(&human), 0, "{command:?}: {}", err(&human));
        let expected = if command[0] == "toast" {
            "Toast requested\n"
        } else {
            "Request sent\n"
        };
        assert_eq!(out(&human), expected, "{command:?}");
        let mut args = vec!["--json"];
        args.extend_from_slice(command);
        let (json, _) = fx.app(&args, b"");
        assert_eq!(code(&json), 0, "{command:?}: {}", err(&json));
        assert_eq!(
            out(&json),
            "{\n  \"status\": \"request sent\"\n}\n",
            "{command:?}"
        );
    }
    let (info, _) = fx.app(&["media", "info"], b"");
    assert_eq!(code(&info), 1);
    assert!(err(&info).contains("No response from TermuxPP"));
    let invalid = fx.run(&["torch", "invalid"]);
    assert_ne!(code(&invalid), 0);
    assert!(!out(&invalid).contains("Request sent"));
    let help = fx.run(&["vibrate", "--help"]);
    assert_eq!(code(&help), 0);
    assert!(!out(&help).contains("Request sent"));
}

#[test]
fn human_and_json_output() {
    let fx = Fixture::new("json");
    let (human, call) = fx.app(&["battery"], BATTERY);
    assert_eq!(code(&human), 0, "{}", err(&human));
    assert_eq!(call.method(), "BatteryStatus");
    assert!(out(&human).contains("percentage: 85"));
    assert!(!out(&human).contains('\u{1b}'));

    let (json, _) = fx.app(&["--json", "battery"], BATTERY);
    assert_eq!(code(&json), 0);
    assert_eq!(
        out(&json),
        "{\n  \"percentage\": 85,\n  \"status\": \"FULL\"\n}\n"
    );
    // --json after the command is the same
    let (again, _) = fx.app(&["battery", "--json"], BATTERY);
    assert_eq!(out(&again), out(&json));
}

#[test]
fn battery_prints_one_field() {
    let fx = Fixture::new("battery-field");
    let (o, call) = fx.app(&["battery", "status"], BATTERY);
    assert_eq!(code(&o), 0, "{}", err(&o));
    assert_eq!(call.method(), "BatteryStatus");
    assert_eq!(out(&o), "FULL\n");
    let (o, _) = fx.app(&["battery", "percentage"], BATTERY);
    assert_eq!(out(&o), "85\n");
    let (o, _) = fx.app(&["battery", "nope"], BATTERY);
    assert_eq!(code(&o), 1);
    assert!(err(&o).contains("no such field: nope"), "{}", err(&o));
}

#[test]
fn color_is_opt_in_off_a_terminal() {
    let fx = Fixture::new("color");
    let (o, _) = fx.app_with(&["--json", "battery"], BATTERY, |c| {
        c.env("CLICOLOR_FORCE", "1");
    });
    assert!(out(&o).contains("\u{1b}[1;34m"));
    let (o, _) = fx.app_with(&["--json", "battery"], BATTERY, |c| {
        c.env("CLICOLOR_FORCE", "1").env("NO_COLOR", "1");
    });
    assert!(!out(&o).contains('\u{1b}'));
}

#[test]
fn text_is_passed_through_and_wrapped_for_json() {
    let fx = Fixture::new("text");
    let (o, call) = fx.app(&["clipboard", "get"], b"\0TPPTXT1\na \"b\"\nc");
    assert_eq!(call.method(), "Clipboard");
    assert_eq!(call.extra("api_version"), Some("4"));
    assert_eq!(out(&o), "a \"b\"\nc");
    let (o, _) = fx.app(&["--json", "clipboard", "get"], b"a \"b\"\nc");
    assert_eq!(out(&o), "{\n  \"output\": \"a \\\"b\\\"\\nc\"\n}\n");
}

#[test]
fn clipboard_images_use_raw_output_through_the_dispatcher() {
    let fx = Fixture::new("clipboard-image");
    let args = ["clipboard", "get", "--image-with-mime"];
    let (output, call) = fx.app(&args, b"\0TPPIMG1\nimage/png\n4\n\xff\0\r\n");
    assert_eq!(code(&output), 0, "{}", err(&output));
    assert_eq!(output.stdout, b"image/png\n\xff\0\r\n");
    assert_eq!(call.extra("api_version"), Some("3"));

    let (automatic, call) = fx.app(
        &["clipboard", "get"],
        b"\0TPPIMG1\nimage/png\n4\n\xff\0\r\n",
    );
    assert_eq!(code(&automatic), 0);
    assert_eq!(automatic.stdout, b"\xff\0\r\n");
    assert_eq!(call.extra("api_version"), Some("4"));

    let (text, call) = fx.app(&["clipboard", "get", "--text"], b"\0TPPTXT1\n");
    assert_eq!(code(&text), 0);
    assert!(text.stdout.is_empty());
    assert!(call.has("--ez", "text_only", "true"));

    let rejected = fx.run(&["--json", "clipboard", "get", "--image"]);
    assert_eq!(code(&rejected), 2);
    assert!(rejected.stdout.is_empty());
    assert!(err(&rejected).contains("--json is not supported"));
}

#[test]
fn clipboard_image_sets_forward_the_bytes_and_report_the_apps_answer() {
    let fx = Fixture::new("clipboard-set-image");
    let image = fx.dir.join("shot.png");
    let png = b"\x89PNG\r\n\x1a\n\0\0\0\rIHDR\0\xff\n";
    fs::write(&image, png).unwrap();
    let stdin = |command: &mut Command| {
        command.stdin(Stdio::from(fs::File::open(&image).unwrap()));
    };

    let (output, call) = fx.app_with(&["clipboard", "set", "--image"], b"\0TPPSET1\nok\n", stdin);
    assert_eq!(code(&output), 0, "{}", err(&output));
    assert_eq!(out(&output), "Request sent\n");
    assert_eq!(call.method(), "Clipboard");
    assert_eq!(call.extra("api_version"), Some("5"));
    assert_eq!(call.extra("mime_type"), None);
    assert_eq!(call.stdin, png);

    let (output, call) = fx.app_with(
        &["--json", "clipboard", "set", "--type=image/png"],
        b"\0TPPSET1\nok\n",
        stdin,
    );
    assert_eq!(code(&output), 0, "{}", err(&output));
    assert_eq!(call.extra("mime_type"), Some("image/png"));
    assert!(out(&output).contains("\"status\""), "{}", out(&output));

    let (output, _) = fx.app_with(
        &["clipboard", "set", "--image"],
        b"\0TPPSET1\nerror\nthe data is image/png, not image/gif\n",
        stdin,
    );
    assert_eq!(code(&output), 1);
    assert!(out(&output).is_empty());
    assert!(err(&output).contains("the data is image/png, not image/gif"));
}

#[test]
fn binary_output_is_not_altered_and_refused_for_json() {
    let fx = Fixture::new("binary");
    let (o, _) = fx.app(&["toast", "hi"], b"ab\0cd");
    assert_eq!(o.stdout, b"ab\0cd");
    let (o, _) = fx.app(&["--json", "toast", "hi"], b"ab\0cd");
    assert_eq!(code(&o), 3);
    assert!(o.stdout.is_empty());
}

#[test]
fn invalid_utf8_is_refused_with_json_only() {
    let fx = Fixture::new("utf8");
    let (o, _) = fx.app(&["toast", "hi"], b"a\xffb\n");
    assert_eq!(o.stdout, b"a\xffb\n");
    let (o, _) = fx.app(&["--json", "toast", "hi"], b"a\xffb\n");
    assert_eq!(code(&o), 3);
    let (o, _) = fx.app(&["--json", "toast", "hi"], "caf\u{e9}\n".as_bytes());
    assert_eq!(out(&o), "{\n  \"output\": \"caf\u{e9}\"\n}\n");
}

#[test]
fn empty_output_and_exit_status() {
    let fx = Fixture::new("empty");
    let (o, _) = fx.app(&["battery"], b"");
    assert_eq!(code(&o), 1);
    assert!(err(&o).contains("No response from TermuxPP"));
    let (o, _) = fx.app(&["--json", "battery"], b"");
    assert_eq!(code(&o), 1);
    assert!(out(&o).contains("No response from TermuxPP"));

    // saf remove exits with the number that the app answers
    let (o, call) = fx.app(&["saf", "remove", "content://x"], b"7\n");
    assert_eq!(code(&o), 7);
    assert_eq!(call.method(), "SAF");
    assert_eq!(call.extra("uri"), Some("content://x"));
    let (o, _) = fx.app(&["saf", "remove", "content://x"], b"0\n");
    assert_eq!(code(&o), 0);
}

#[test]
fn raw_commands_pass_bytes_and_refuse_json() {
    let fx = Fixture::new("raw");
    // keystore sign prints the decoded signature
    let (o, call) = fx.app(&["keystore", "sign", "key", "SHA256"], b"/wBzaWc=\n");
    assert_eq!(o.stdout, b"\xff\0sig");
    assert_eq!(call.extra("alias"), Some("key"));
    let o = fx.run(&["--json", "keystore", "sign", "x", "y"]);
    assert_eq!(code(&o), 2);
    assert!(err(&o).contains("--json is not supported"), "{}", err(&o));
    let (o, call) = fx.app(&["sensor", "list"], b"x\0y");
    assert_eq!(o.stdout, b"x\0y");
    assert_eq!(call.method(), "Sensor");
    // help is never refused, and the other actions are auto
    let o = fx.run(&["--json", "keystore", "--help"]);
    assert_eq!(code(&o), 0);
    assert!(out(&o).contains("keystore"), "{}", out(&o));
    let (o, _) = fx.app(&["--json", "keystore", "list"], b"{\"keys\": []}\n");
    assert_eq!(out(&o), "{\n  \"keys\": []\n}\n");
}

#[test]
fn sensor_renders_each_reading_and_supports_json() {
    let fx = Fixture::new("sensor-render");
    let reply =
        b"{\"accelerometer\":{\"values\":[1,2,3]}}\n{\"accelerometer\":{\"values\":[4,5,6]}}\n";
    let (human, _) = fx.app(&["sensor", "read", "-a", "-n", "2"], reply);
    assert_eq!(code(&human), 0);
    assert!(out(&human).contains("accelerometer:"), "{}", out(&human));
    assert!(!out(&human).contains("\"accelerometer\""));
    let (json, _) = fx.app(&["sensor", "list", "--json"], b"{\"sensors\":[\"gyro\"]}\n");
    assert_eq!(code(&json), 0);
    assert!(out(&json).contains("\"sensors\": ["), "{}", out(&json));
}

#[test]
fn location_updates_render_for_people_and_remain_an_array_in_json() {
    let fx = Fixture::new("location-render");
    let reply = b"[\n{\"latitude\":1},\n{\"latitude\":2}\n]\n";
    let (human, _) = fx.app(&["location", "watch"], reply);
    assert_eq!(code(&human), 0);
    assert!(out(&human).contains("latitude: 1"), "{}", out(&human));
    assert!(out(&human).contains("latitude: 2"), "{}", out(&human));
    let (json, _) = fx.app(&["location", "watch", "--json"], reply);
    assert_eq!(code(&json), 0);
    assert!(out(&json).starts_with("[\n"), "{}", out(&json));
}

#[test]
fn fixed_arguments_and_user_arguments() {
    let fx = Fixture::new("args");
    let (_, call) = fx.app(&["wifi", "enable"], b"");
    assert_eq!(call.method(), "WifiEnable");
    assert!(call.has("--ez", "enabled", "true"), "{:?}", call.args);
    let (_, call) = fx.app(&["wifi", "disable"], b"");
    assert!(call.has("--ez", "enabled", "false"), "{:?}", call.args);
    let (_, call) = fx.app(&["vibrate", "-d", "50", "-f"], b"");
    assert!(call.has("--ei", "duration_ms", "50"), "{:?}", call.args);
    assert!(call.has("--ez", "force", "true"), "{:?}", call.args);

    // the text of toast goes to the app on standard input; --json after a
    // "--" is not ours
    let (o, call) = fx.app(&["toast", "a b", "--", "--json"], b"");
    assert_eq!(code(&o), 0, "{}", err(&o));
    assert_eq!(call.stdin, b"a b -- --json\n");
    // --json before it is, and wraps the answer
    let (o, call) = fx.app(&["--json", "toast", "a b", "--", "--json"], b"shown");
    assert_eq!(call.stdin, b"a b -- --json\n");
    assert_eq!(out(&o), "{\n  \"output\": \"shown\"\n}\n");
}

#[test]
fn an_unreachable_app_is_reported() {
    let fx = Fixture::new("noapp");
    let o = fx
        .command(&["battery"])
        .env("TPP_API_AM", fx.dir.join("no-such-am"))
        .output_retry()
        .unwrap();
    assert_ne!(code(&o), 0);
    assert!(o.stdout.is_empty());
    assert!(err(&o).contains("no-such-am"), "{}", err(&o));
}

#[test]
fn help_list_and_unknown() {
    let fx = Fixture::new("help");
    let o = fx.run(&["--help"]);
    assert_eq!(code(&o), 0);
    assert!(out(&o).starts_with("Usage: tpp [--json] COMMAND"));
    assert_eq!(out(&fx.run(&["help"])), out(&o));
    let o = fx.run(&["list"]);
    assert_eq!(code(&o), 2);
    assert!(err(&o).contains("unknown command 'list'"));
    let o = fx.run(&["wifi"]);
    assert_eq!(code(&o), 2);
    assert!(err(&o).contains("Usage: tpp [--json] wifi COMMAND"));
    let o = fx.run(&["help", "wifi"]);
    assert_eq!(code(&o), 0);
    assert!(out(&o).contains("scan"));
    let o = fx.run(&["wifi", "nope"]);
    assert_eq!(code(&o), 2);
    assert!(err(&o).contains("unknown command 'nope'"));
    let o = fx.run(&["nope"]);
    assert_eq!(code(&o), 2);
    assert!(err(&o).contains("unknown command 'nope'"));
    let o = fx.run(&["--nope"]);
    assert_eq!(code(&o), 2);
    assert!(err(&o).contains("unknown option '--nope'"));
    assert_eq!(code(&fx.run(&[])), 2);
}

#[test]
fn plugins() {
    let fx = Fixture::new("plugins");
    fx.plugin(
        "hello",
        "printf 'argv:'; printf ' [%s]' \"$@\"; echo; echo oops >&2; exit 5",
    );
    let o = fx.run(&["hello", "a b", "--json", "c"]);
    assert_eq!(code(&o), 5);
    assert_eq!(out(&o), "argv: [a b] [--json] [c]\n");
    assert_eq!(err(&o), "oops\n");
    // a leading --json is added in front of "--"
    let o = fx.run(&["--json", "hello", "x", "--", "y"]);
    assert_eq!(out(&o), "argv: [x] [--json] [--] [y]\n");
    // built-ins win, plugins are listed, and help asks the plugin
    fx.plugin("battery", "echo plugin");
    let (o, _) = fx.app(&["battery"], BATTERY);
    assert!(out(&o).contains("percentage"));
    assert!(out(&fx.run(&["--help"])).contains("Plugins:\n  hello\n"));
    let o = fx.run(&["help", "hello"]);
    assert!(out(&o).contains("[--help]"));
    // not executable
    fx.script("plugins/dull", "echo x");
    fs::set_permissions(
        fx.libexec().join("plugins/dull"),
        fs::Permissions::from_mode(0o644),
    )
    .unwrap();
    assert_eq!(code(&fx.run(&["dull"])), 2);
    // no plugins at all
    let o = fx
        .command(&["hello"])
        .env("TPP_PLUGIN_DIR", "")
        .output_retry()
        .unwrap();
    assert_eq!(code(&o), 2);
}

fn complete(fx: &Fixture, words: &[&str]) -> (i32, Vec<String>) {
    let mut args = vec!["--complete"];
    args.extend_from_slice(words);
    let o = fx.run(&args);
    (code(&o), out(&o).lines().map(str::to_string).collect())
}

#[test]
fn completion() {
    let fx = Fixture::new("complete");
    let (rc, names) = complete(&fx, &["w"]);
    assert_eq!(rc, 0);
    assert!(names.contains(&"wifi".to_string()));
    assert!(!names.contains(&"battery".to_string()));
    let (_, names) = complete(&fx, &[""]);
    assert!(names.contains(&"help".to_string()));
    assert!(!names.contains(&"list".to_string()));
    let (_, actions) = complete(&fx, &["wifi", ""]);
    assert!(actions.contains(&"scan".to_string()));
    let (_, flags) = complete(&fx, &["wifi", "scan", "-"]);
    assert!(flags.contains(&"--json".to_string()) && flags.contains(&"--help".to_string()));
    // --json is not offered twice
    let (_, flags) = complete(&fx, &["--json", "wifi", "scan", "-"]);
    assert!(!flags.contains(&"--json".to_string()));
    // raw commands have no --json
    let (_, flags) = complete(&fx, &["keystore", "sign", "-"]);
    assert!(!flags.contains(&"--json".to_string()));
    // nothing to suggest after "--"
    assert_eq!(complete(&fx, &["keystore", "--", ""]).0, 1);
}

#[test]
fn plugin_completion_is_delegated() {
    let fx = Fixture::new("plugin-complete");
    fx.plugin(
        "hello",
        "if [ \"$1\" = __complete ]; then shift; printf '%s\\n' one \"$@\"; exit 3; fi",
    );
    let o = fx.run(&["--complete", "hello", "x", "y"]);
    assert_eq!(code(&o), 3);
    assert_eq!(out(&o), "one\nx\ny\n");
}

#[test]
fn a_bare_binary_lists_and_completes() {
    // The tables and the commands are in the binary, so help and completion
    // work next to it without any installed file.
    let fx = Fixture::new("builtin");
    let bin = fx.dir.join("usr/bin/tpp");
    fs::copy(env!("CARGO_BIN_EXE_tpp"), &bin).unwrap();
    let run = |args: &[&str]| -> Output {
        // A parallel test may fork while the copy is still open for writing,
        // which makes the exec fail with ETXTBSY (errno 26) for a moment.
        for _ in 0..50 {
            let result = Command::new(&bin)
                .args(args)
                .env_clear()
                .env("PATH", "/usr/bin:/bin")
                .env("TPP_PLUGIN_DIR", "")
                .stdin(Stdio::null())
                .output();
            match result {
                Err(e) if e.raw_os_error() == Some(26) => {
                    std::thread::sleep(Duration::from_millis(20))
                }
                other => return other.unwrap(),
            }
        }
        panic!("{} stays busy", bin.display());
    };
    let o = run(&["--command-names"]);
    assert_eq!(code(&o), 0, "{}", err(&o));
    assert!(out(&o).contains("wifi scan"));
    let o = run(&["--complete", "wifi", ""]);
    assert!(out(&o).contains("scan"));
    // the usage of every command is the one of the binary
    let o = run(&["battery", "-h"]);
    assert_eq!(code(&o), 0, "{}", err(&o));
    assert_eq!(Some(out(&o).as_str()), tpp_api::usage("battery-status"));
}

#[test]
fn the_session_group_is_part_of_the_binary() {
    let fx = Fixture::new("session");
    // No socket: the session command reports it and exits with status 1
    let o = fx
        .command(&["session", "list"])
        .env("TPP_SESSION_SOCKET", "tpp-test-no-such-socket")
        .output_retry()
        .unwrap();
    assert_eq!(code(&o), 1, "{}", err(&o));
    // --help and usage errors come from the session code, status 0 and 2
    let o = fx.run(&["session", "--help"]);
    assert_eq!(code(&o), 0);
    assert!(out(&o).starts_with("usage: tpp session "), "{}", out(&o));
    assert_eq!(out(&fx.run(&["help", "session"])), out(&o));
    assert_eq!(code(&fx.run(&["session", "--nope"])), 2);
    // it is listed and completed next to the table groups
    assert!(out(&fx.run(&["--help"])).contains("  session "));
    let names = out(&fx.run(&["--command-names"]));
    let names: Vec<&str> = names.lines().collect();
    assert!(
        names.contains(&"session") && names.contains(&"wifi scan") && names.contains(&"battery"),
        "{names:?}"
    );
    let (_, names) = complete(&fx, &["s"]);
    assert!(names.contains(&"session".to_string()));
    let (_, subs) = complete(&fx, &["session", ""]);
    assert!(
        subs.iter().any(|s| s == "list") && subs.iter().any(|s| s == "focus"),
        "{subs:?}"
    );
    // a plugin of that name does not shadow it
    fx.plugin("session", "echo plugin");
    assert!(out(&fx.run(&["session", "--help"])).starts_with("usage: tpp session "));
    assert!(!out(&fx.run(&["--help"])).contains("Plugins:"));
}

#[test]
fn ime_commands_send_overrides_to_the_app() {
    let fx = Fixture::new("ime");
    let name = format!("tpp-ime-test-{}", std::process::id());
    let listener =
        UnixListener::bind_addr(&SocketAddr::from_abstract_name(&name).unwrap()).unwrap();
    listener.set_nonblocking(true).unwrap();
    let reply = r#"{"result":{"voice":{"enabled":true,"configured":false,"override":true},"image":{"enabled":true,"configured":true,"override":null}}}"#;
    for (args, expected, shown) in [
        (
            &["ime"][..],
            r#"["ime"]"#,
            "voice  on   (override; config.yaml: off)\nimage  on   (config.yaml)\n",
        ),
        (
            &["ime", "voice", "on"][..],
            r#"["ime", "voice", "on"]"#,
            "voice  on   (override; config.yaml: off)\n",
        ),
        (
            &["ime", "v", "tog"][..],
            r#"["ime", "voice", "toggle"]"#,
            "voice  on   (override; config.yaml: off)\n",
        ),
        (
            &["ime", "image", "status"][..],
            r#"["ime"]"#,
            "image  on   (config.yaml)\n",
        ),
        (
            &["ime", "image", "reset"][..],
            r#"["ime", "image", "reset"]"#,
            "image  on   (config.yaml)\n",
        ),
    ] {
        let child = fx
            .command(args)
            .env("TPP_SESSION_SOCKET", &name)
            .env("NO_COLOR", "1")
            .stdout(Stdio::piped())
            .stderr(Stdio::piped())
            .spawn()
            .unwrap();
        let deadline = Instant::now() + Duration::from_secs(5);
        let stream = loop {
            match listener.accept() {
                Ok((stream, _)) => break stream,
                Err(error) if error.kind() == io::ErrorKind::WouldBlock => {
                    assert!(Instant::now() < deadline, "no ime request for {args:?}");
                    std::thread::sleep(Duration::from_millis(5));
                }
                Err(error) => panic!("could not accept ime request: {error}"),
            }
        };
        stream
            .set_read_timeout(Some(Duration::from_secs(5)))
            .unwrap();
        let mut stream = BufReader::new(stream);
        let mut request = String::new();
        stream.read_line(&mut request).unwrap();
        assert_eq!(request.trim_end(), expected);
        stream
            .get_mut()
            .write_all(format!("{reply}\n").as_bytes())
            .unwrap();
        let output = child.wait_with_output().unwrap();
        assert_eq!(code(&output), 0, "{}", err(&output));
        assert_eq!(out(&output), shown);
    }
    assert_eq!(code(&fx.run(&["ime", "mic"])), 2);
    assert_eq!(code(&fx.run(&["ime", "voice", "maybe"])), 2);
    assert_eq!(code(&fx.run(&["ime", "voice", "on", "extra"])), 2);
    assert_eq!(complete(&fx, &["ime", "v"]).1, ["voice"]);
    assert_eq!(complete(&fx, &["ime", "voice", "t"]).1, ["toggle"]);
}

#[test]
fn voice_commands_ask_the_app_to_listen() {
    let fx = Fixture::new("voice");
    let name = format!("tpp-voice-test-{}", std::process::id());
    let listener =
        UnixListener::bind_addr(&SocketAddr::from_abstract_name(&name).unwrap()).unwrap();
    listener.set_nonblocking(true).unwrap();
    for (args, expected, reply, shown) in [
        (
            &["voice"][..],
            r#"["voice", "toggle"]"#,
            true,
            "listening\n",
        ),
        (
            &["voice", "sto"][..],
            r#"["voice", "stop"]"#,
            false,
            "stopped\n",
        ),
        (
            &["voice", "start", "-l", "en-US"][..],
            r#"["voice", "start", "en-US"]"#,
            true,
            "listening\n",
        ),
        (
            &["voice", "--language=de-DE"][..],
            r#"["voice", "toggle", "de-DE"]"#,
            true,
            "listening\n",
        ),
    ] {
        let child = fx
            .command(args)
            .env("TPP_SESSION_SOCKET", &name)
            .env("NO_COLOR", "1")
            .stdout(Stdio::piped())
            .stderr(Stdio::piped())
            .spawn()
            .unwrap();
        let deadline = Instant::now() + Duration::from_secs(5);
        let stream = loop {
            match listener.accept() {
                Ok((stream, _)) => break stream,
                Err(error) if error.kind() == io::ErrorKind::WouldBlock => {
                    assert!(Instant::now() < deadline, "no voice request for {args:?}");
                    std::thread::sleep(Duration::from_millis(5));
                }
                Err(error) => panic!("could not accept voice request: {error}"),
            }
        };
        stream
            .set_read_timeout(Some(Duration::from_secs(5)))
            .unwrap();
        let mut stream = BufReader::new(stream);
        let mut request = String::new();
        stream.read_line(&mut request).unwrap();
        assert_eq!(request.trim_end(), expected);
        let reply = format!(r#"{{"result":{{"listening":{reply}}}}}"#);
        stream
            .get_mut()
            .write_all(format!("{reply}\n").as_bytes())
            .unwrap();
        let output = child.wait_with_output().unwrap();
        assert_eq!(code(&output), 0, "{}", err(&output));
        assert_eq!(out(&output), shown);
    }
    assert_eq!(code(&fx.run(&["voice", "loud"])), 2);
    assert_eq!(code(&fx.run(&["voice", "--language"])), 2);
    assert_eq!(code(&fx.run(&["voice", "start", "stop"])), 2);
    assert_eq!(complete(&fx, &["voice", "st"]).1, ["start", "stop"]);
}

#[test]
fn action_and_multiplexer_commands_run_actions_in_the_app() {
    let fx = Fixture::new("action");
    let name = format!("tpp-action-test-{}", std::process::id());
    let listener =
        UnixListener::bind_addr(&SocketAddr::from_abstract_name(&name).unwrap()).unwrap();
    listener.set_nonblocking(true).unwrap();
    for (args, expected) in [
        (
            &["action", "next-tmux-window"][..],
            r#"["action", "next-tmux-window"]"#,
        ),
        (
            &["action", "minimize"][..],
            r#"["action", "minimize-extra-keys"]"#,
        ),
        (
            &["action", "send-keys", "CTRL", "l"][..],
            r#"["action", "send-keys", "CTRL l"]"#,
        ),
        (
            &["action", "run-command", "--context", "nix", "ls", "-l"][..],
            r#"["action", "run-command", "ls -l", "nix"]"#,
        ),
        (&["tmux", "next"][..], r#"["action", "next-tmux-window"]"#),
        (
            &["tmux", "prev"][..],
            r#"["action", "previous-tmux-window"]"#,
        ),
        (&["tmux", "new"][..], r#"["action", "new-tmux-window"]"#),
        (&["zellij", "next"][..], r#"["action", "next-tmux-window"]"#),
        (&["zj", "prev"][..], r#"["action", "previous-tmux-window"]"#),
        (&["zellij", "new"][..], r#"["action", "new-tmux-window"]"#),
    ] {
        let child = fx
            .command(args)
            .env("TPP_SESSION_SOCKET", &name)
            .env("NO_COLOR", "1")
            .stdout(Stdio::piped())
            .stderr(Stdio::piped())
            .spawn()
            .unwrap();
        let deadline = Instant::now() + Duration::from_secs(5);
        let stream = loop {
            match listener.accept() {
                Ok((stream, _)) => break stream,
                Err(error) if error.kind() == io::ErrorKind::WouldBlock => {
                    assert!(Instant::now() < deadline, "no action request for {args:?}");
                    std::thread::sleep(Duration::from_millis(5));
                }
                Err(error) => panic!("could not accept action request: {error}"),
            }
        };
        stream
            .set_read_timeout(Some(Duration::from_secs(5)))
            .unwrap();
        let mut stream = BufReader::new(stream);
        let mut request = String::new();
        stream.read_line(&mut request).unwrap();
        assert_eq!(request.trim_end(), expected);
        stream
            .get_mut()
            .write_all(b"{\"result\":{\"action\":\"x\"}}\n")
            .unwrap();
        let output = child.wait_with_output().unwrap();
        assert_eq!(code(&output), 0, "{}", err(&output));
        assert_eq!(out(&output), "");
    }
    for (args, shown) in [
        (&["zellij", "new", "--json"][..], "new-zellij-tab"),
        (&["zj", "next", "--json"][..], "next-zellij-tab"),
        (&["zj", "prev", "--json"][..], "previous-zellij-tab"),
        (&["tmux", "new", "--json"][..], "new-tmux-window"),
    ] {
        let child = fx
            .command(args)
            .env("TPP_SESSION_SOCKET", &name)
            .env("NO_COLOR", "1")
            .stdout(Stdio::piped())
            .stderr(Stdio::piped())
            .spawn()
            .unwrap();
        let deadline = Instant::now() + Duration::from_secs(5);
        let stream = loop {
            match listener.accept() {
                Ok((stream, _)) => break stream,
                Err(error) if error.kind() == io::ErrorKind::WouldBlock => {
                    assert!(Instant::now() < deadline, "no action request for {args:?}");
                    std::thread::sleep(Duration::from_millis(5));
                }
                Err(error) => panic!("could not accept action request: {error}"),
            }
        };
        stream
            .set_read_timeout(Some(Duration::from_secs(5)))
            .unwrap();
        let mut stream = BufReader::new(stream);
        let mut request = String::new();
        stream.read_line(&mut request).unwrap();
        let action = shown.replace("zellij-tab", "tmux-window");
        assert_eq!(request.trim_end(), format!(r#"["action", "{action}"]"#));
        stream
            .get_mut()
            .write_all(format!("{{\"result\":{{\"action\":\"{action}\"}}}}\n").as_bytes())
            .unwrap();
        let output = child.wait_with_output().unwrap();
        assert_eq!(code(&output), 0, "{}", err(&output));
        assert!(out(&output).contains(shown), "{args:?}: {}", out(&output));
    }
    assert_eq!(code(&fx.run(&["action"])), 2);
    assert_eq!(code(&fx.run(&["action", "bogus"])), 2);
    assert_eq!(code(&fx.run(&["action", "send-keys"])), 2);
    assert_eq!(code(&fx.run(&["action", "next-session", "extra"])), 2);
    assert_eq!(complete(&fx, &["action", "min"]).1, ["minimize-extra-keys"]);
    assert_eq!(complete(&fx, &["tmux", "ne"]).1, ["next", "new"]);
    assert_eq!(complete(&fx, &["zj", "ne"]).1, ["next", "new"]);
    assert!(complete(&fx, &["zellij", "att"]).1.is_empty());
    assert_eq!(code(&fx.run(&["zj", "attach"])), 2);
}

#[test]
fn ui_commands_send_actions_and_search_to_the_app() {
    let fx = Fixture::new("ui");
    let name = format!("tpp-ui-test-{}", std::process::id());
    let listener =
        UnixListener::bind_addr(&SocketAddr::from_abstract_name(&name).unwrap()).unwrap();
    listener.set_nonblocking(true).unwrap();

    for (args, expected) in [
        (&["ui", "more"][..], r#"["ui", "more"]"#),
        (&["ui", "sidebar"][..], r#"["ui", "sidebar"]"#),
        (
            &["ui", "session-switcher"][..],
            r#"["ui", "session-switcher"]"#,
        ),
        (
            &["--json", "ui", "settings", "--search", "font size"][..],
            r#"["ui", "settings", "font size"]"#,
        ),
        // A plain show keeps the original form; the rest add an options object.
        (&["ui", "palette"][..], r#"["ui", "palette"]"#),
        (&["ui", "pal", "show"][..], r#"["ui", "palette"]"#),
        (&["ui", "clear"][..], r#"["ui", "clear"]"#),
        (
            &["ui", "sidebar", "toggle", "--right"][..],
            r#"["ui", "sidebar", {"op": "toggle", "side": "right"}]"#,
        ),
        (
            &["ui", "session-switcher", "hide"][..],
            r#"["ui", "session-switcher", {"op": "hide"}]"#,
        ),
        (
            &["ui", "palette", "--search", "font"][..],
            r#"["ui", "palette", {"op": "show", "query": "font"}]"#,
        ),
        (
            &["ui", "settings", "toggle", "--search", "font"][..],
            r#"["ui", "settings", {"op": "toggle", "query": "font"}]"#,
        ),
        (
            &["ui", "shortcuts", "--search", "dep"][..],
            r#"["ui", "shortcuts", {"op": "show", "query": "dep"}]"#,
        ),
        (
            &["ui", "palette", "--fs"][..],
            r#"["ui", "palette", {"op": "show", "fullscreen": true}]"#,
        ),
        (
            &["ui", "tmux-switcher", "toggle", "--no-fullscreen"][..],
            r#"["ui", "tmux-switcher", {"op": "toggle", "fullscreen": false}]"#,
        ),
        (
            &["zj", "switcher", "--fs"][..],
            r#"["ui", "tmux-switcher", {"op": "show", "fullscreen": true}]"#,
        ),
    ] {
        let child = fx
            .command(args)
            .env("TPP_SESSION_SOCKET", &name)
            .stdout(Stdio::piped())
            .stderr(Stdio::piped())
            .spawn()
            .unwrap();
        let deadline = Instant::now() + Duration::from_secs(5);
        let stream = loop {
            match listener.accept() {
                Ok((stream, _)) => break stream,
                Err(error) if error.kind() == io::ErrorKind::WouldBlock => {
                    assert!(Instant::now() < deadline, "no UI request for {args:?}");
                    std::thread::sleep(Duration::from_millis(5));
                }
                Err(error) => panic!("could not accept UI request: {error}"),
            }
        };
        stream
            .set_read_timeout(Some(Duration::from_secs(5)))
            .unwrap();
        let mut stream = BufReader::new(stream);
        let mut request = String::new();
        stream.read_line(&mut request).unwrap();
        assert_eq!(request.trim_end(), expected);
        stream.get_mut().write_all(b"{\"result\":null}\n").unwrap();
        let output = child.wait_with_output().unwrap();
        assert_eq!(code(&output), 0, "{}", err(&output));
        if args[0] == "--json" {
            assert!(out(&output).contains(r#""action": "settings""#));
        } else {
            assert!(out(&output).is_empty());
        }
    }

    assert_eq!(code(&fx.run(&["ui", "settings", "--search"])), 2);
    assert_eq!(code(&fx.run(&["ui", "sidebar", "--search", "font"])), 2);
    assert_eq!(code(&fx.run(&["ui", "palette", "--right"])), 2);
    assert_eq!(code(&fx.run(&["ui", "sidebar", "--fullscreen"])), 2);
    assert_eq!(
        code(&fx.run(&["ui", "palette", "--fs", "--no-fullscreen"])),
        2
    );
    assert_eq!(code(&fx.run(&["ui", "palette", "hide", "--fs"])), 2);
    assert_eq!(code(&fx.run(&["ui", "clear", "toggle"])), 2);
    assert_eq!(code(&fx.run(&["ui", "more", "show", "hide"])), 2);
    assert_eq!(
        code(&fx.run(&["ui", "palette", "hide", "--search", "x"])),
        2
    );
    assert_eq!(complete(&fx, &["ui", "settings", "--s"]).1, ["--search"]);
    assert_eq!(
        complete(&fx, &["ui", "palette", "--f"]).1,
        ["--fs", "--fullscreen"]
    );
    assert!(complete(&fx, &["ui", "palette", "--fs", "--"])
        .1
        .iter()
        .all(|word| word != "--fullscreen"));
    assert_eq!(complete(&fx, &["ui", "si"]).1, ["sidebar"]);
    assert_eq!(complete(&fx, &["ui", "palette", "t"]).1, ["toggle"]);
    assert_eq!(
        complete(&fx, &["ui", "sidebar", "toggle", "--r"]).1,
        ["--right"]
    );
    assert!(complete(&fx, &["ui", "clear", ""])
        .1
        .iter()
        .all(|word| word.starts_with("--")));
}

#[test]
fn ui_picker_sends_stdin_lines_and_prints_the_choice() {
    let fx = Fixture::new("picker");
    let name = format!("tpp-picker-test-{}", std::process::id());
    let listener =
        UnixListener::bind_addr(&SocketAddr::from_abstract_name(&name).unwrap()).unwrap();
    listener.set_nonblocking(true).unwrap();

    for (reply, status, printed) in [
        (r#"{"result": "beta two"}"#, 0, "beta two\n"),
        (r#"{"result": null}"#, 130, ""),
        (r#"{"error": "Cannot open the picker"}"#, 1, ""),
    ] {
        let mut child = fx
            .command(&["ui", "picker", "--title", "Files", "--query", "be"])
            .env("TPP_SESSION_SOCKET", &name)
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::piped())
            .spawn()
            .unwrap();
        child
            .stdin
            .take()
            .unwrap()
            .write_all(b"alpha one\r\n\n  \nbeta two\n")
            .unwrap();
        let deadline = Instant::now() + Duration::from_secs(5);
        let stream = loop {
            match listener.accept() {
                Ok((stream, _)) => break stream,
                Err(error) if error.kind() == io::ErrorKind::WouldBlock => {
                    assert!(Instant::now() < deadline, "no picker request");
                    std::thread::sleep(Duration::from_millis(5));
                }
                Err(error) => panic!("could not accept picker request: {error}"),
            }
        };
        stream
            .set_read_timeout(Some(Duration::from_secs(5)))
            .unwrap();
        let mut stream = BufReader::new(stream);
        let mut request = String::new();
        stream.read_line(&mut request).unwrap();
        // Blank lines and carriage returns are dropped.
        assert_eq!(
            request.trim_end(),
            r#"["picker", {"items": ["alpha one", "beta two"], "title": "Files", "query": "be"}]"#
        );
        stream
            .get_mut()
            .write_all(format!("{reply}\n").as_bytes())
            .unwrap();
        let output = child.wait_with_output().unwrap();
        assert_eq!(code(&output), status, "{}", err(&output));
        assert_eq!(out(&output), printed);
    }

    let empty = fx
        .command(&["ui", "picker"])
        .env("TPP_SESSION_SOCKET", &name)
        .stdin(Stdio::null())
        .output()
        .unwrap();
    assert_eq!(code(&empty), 1, "{}", err(&empty));
    assert!(err(&empty).contains("no lines"), "{}", err(&empty));
    assert_eq!(code(&fx.run(&["ui", "picker", "--title"])), 2);
    assert_eq!(code(&fx.run(&["ui", "picker", "show"])), 2);
    assert_eq!(complete(&fx, &["ui", "picker", "--q"]).1, ["--query"]);
    assert!(complete(&fx, &["ui", "picker", "--title", ""]).1.is_empty());
}

#[test]
fn every_command_answers_help_from_the_binary() {
    // No app and no file is needed for the usage text of any command
    let fx = Fixture::new("usage");
    let names = out(&fx.run(&["--command-names"]));
    let mut seen = 0;
    for name in names.lines().filter(|n| *n != "session") {
        let words: Vec<&str> = name.split(' ').collect();
        let mut args = words.clone();
        args.push("--help");
        let o = fx
            .command(&args)
            .env("CLICOLOR_FORCE", "1")
            .output_retry()
            .unwrap();
        assert!(out(&o).contains("\x1b["), "{name}");
        assert_eq!(code(&o), 0, "{name}: {}", err(&o));
        assert!(!out(&o).is_empty(), "{name}");
        seen += 1;
    }
    assert!(seen > 50, "{seen}");
}

#[test]
fn dialog_reports_progress_and_keeps_the_answer_on_stdout() {
    let fx = Fixture::new("dialog-feedback");
    let (output, call) = fx.app(
        &["dialog", "show", "text", "--title", "Your name"],
        br#"{"code":-1,"text":"Ada"}"#,
    );
    assert_eq!(code(&output), 0);
    assert_eq!(call.method(), "Dialog");
    assert_eq!(call.extra("input_title"), Some("Your name"));
    assert!(err(&output).contains("Answer on the device"));
    assert!(out(&output).contains("Ada"));
    assert!(!out(&output).contains("Opening dialog"));

    let (output, _) = fx.app(&["--json", "dialog"], br#"{"code":-1,"text":"Ada"}"#);
    assert!(err(&output).is_empty());
    assert!(out(&output).contains(r#""text": "Ada""#));
    // The widgets, options and icon names are in the help; there is no list.
    let output = fx.run(&["dialog", "show", "--help"]);
    assert_eq!(code(&output), 0);
    for word in ["confirm", "login", "--icon", "--keep", "program-rust"] {
        assert!(out(&output).contains(word), "{word}: {}", out(&output));
    }
    assert_ne!(code(&fx.run(&["dialog", "list"])), 0);
    assert_ne!(code(&fx.run(&["dialog", "show", "-l"])), 0);
}

#[test]
fn dialog_icon_and_keep_reach_the_app() {
    let fx = Fixture::new("dialog-icon");
    let answer = br#"{"code":-1,"text":"x"}"#;
    let (output, call) = fx.app(
        &[
            "dialog",
            "show",
            "--icon",
            "lock",
            "--keep",
            "--subtitle",
            "Build host",
        ],
        answer,
    );
    assert_eq!(code(&output), 0, "{}", err(&output));
    assert_eq!(call.extra("input_icon"), Some("lock"));
    assert_eq!(call.extra("input_subtitle"), Some("Build host"));
    assert!(call
        .args
        .windows(3)
        .any(|w| w[0] == "--ez" && w[1] == "keep_others" && w[2] == "true"));

    let (_, call) = fx.app(&["dialog", "show", "-I", "\u{1f512}"], answer);
    assert_eq!(call.extra("input_icon_glyph"), Some("\u{1f512}"));

    // A mistyped name fails here, before anything opens.
    let output = fx.run(&["dialog", "show", "--icon", "lok"]);
    assert_eq!(code(&output), 2);
    assert!(err(&output).contains("unknown icon"), "{}", err(&output));
    let output = fx.run(&["dialog", "show", "--icon", "/nonexistent/icon.png"]);
    assert_eq!(code(&output), 2);
}

#[test]
fn dialog_icon_completes_names_and_files() {
    let fx = Fixture::new("dialog-icon-complete");
    let (status, names) = complete(&fx, &["dialog", "show", "--icon", "program-r"]);
    assert_eq!(status, 0);
    assert_eq!(names, ["program-rust"]);
    let (_, names) = complete(&fx, &["dialog", "show", "-t", "x", "--icon", ""]);
    assert!(names.contains(&"lock".to_string()), "{names:?}");
    // Paths, and words no name starts with, are left to the shell's files.
    for word in ["./", "~/pics/", "/sdcard/a", "avatar"] {
        assert_eq!(
            complete(&fx, &["dialog", "show", "--icon", word]).0,
            1,
            "{word}"
        );
    }
}

#[test]
fn dialog_prints_only_the_answer() {
    let fx = Fixture::new("dialog-answer");
    let (output, call) = fx.app(
        &["dialog", "show", "text", "-p"],
        br#"{"code":-1,"text":"secret"}"#,
    );
    assert_eq!(code(&output), 0);
    assert_eq!(out(&output), "secret\n");
    assert!(call.extra("dialog_id").is_some_and(|id| !id.is_empty()));

    let (output, _) = fx.app(&["--json", "dialog"], br#"{"code":-1,"text":"Ada"}"#);
    assert_eq!(code(&output), 0);
    assert!(!out(&output).contains("code"), "{}", out(&output));

    // Cancel, Back or a tap outside
    let (output, _) = fx.app(&["dialog", "show"], br#"{"code":-2,"text":""}"#);
    assert_eq!(code(&output), 1);
    assert!(out(&output).is_empty());
    assert!(err(&output).contains("cancelled"));
    let (output, _) = fx.app(&["--json", "dialog", "show"], br#"{"code":-2,"text":""}"#);
    assert_eq!(code(&output), 1);
    assert!(out(&output).contains("cancelled"));

    // A confirm answered no is an answer, with status 1
    let (output, _) = fx.app(
        &["dialog", "show", "confirm"],
        br#"{"code":-2,"text":"no"}"#,
    );
    assert_eq!(code(&output), 1);
    assert_eq!(out(&output), "no\n");
    let (output, _) = fx.app(
        &["dialog", "show", "confirm"],
        br#"{"code":-1,"text":"yes"}"#,
    );
    assert_eq!(code(&output), 0);
    assert_eq!(out(&output), "yes\n");

    let (output, _) = fx.app(
        &["dialog", "show", "checkbox", "-v", "a,b,c"],
        br#"{"code":-1,"text":"[a, c]","values":[{"index":0,"text":"a"},{"index":2,"text":"c"}]}"#,
    );
    assert_eq!(out(&output), "a\nc\n");
    let (output, _) = fx.app(
        &["dialog", "show", "checkbox", "-v", "a,b"],
        br#"{"code":-1,"text":"[]","values":[]}"#,
    );
    assert_eq!(code(&output), 0);
    assert_eq!(out(&output), "");

    let (output, call) = fx.app(
        &[
            "dialog",
            "show",
            "login",
            "--username",
            "ada",
            "--bottom-sheet",
        ],
        br#"{"code":-1,"text":"ada","username":"ada","password":"pw"}"#,
    );
    assert_eq!(code(&output), 0, "{}", err(&output));
    assert_eq!(out(&output), "ada\npw\n");
    assert_eq!(call.extra("input_method"), Some("login"));
    assert_eq!(call.extra("input_username"), Some("ada"));
    assert!(call
        .args
        .windows(3)
        .any(|w| w[0] == "--ez" && w[1] == "bottom_sheet" && w[2] == "true"));

    let (output, call) = fx.app(
        &["dialog", "show", "date", "-b"],
        br#"{"code":-1,"text":"Wed Dec 02 00:00:00 CET 2026"}"#,
    );
    assert_eq!(code(&output), 0, "{}", err(&output));
    assert_eq!(call.extra("input_method"), Some("date"));
    let (output, _) = fx.app(&["dialog", "show", "text", "-u", "x"], b"");
    assert_ne!(code(&output), 0);
}

#[test]
fn valueless_flags_do_not_consume_option_values() {
    let fx = Fixture::new("option-value");
    for args in [
        &["dialog", "show", "--title", "--json"][..],
        &["dialog", "show", "--title=--json"][..],
    ] {
        let (output, call) = fx.app(args, br#"{"text":"Ada"}"#);
        assert_eq!(code(&output), 0);
        assert_eq!(call.extra("input_title"), Some("--json"));
        assert!(err(&output).contains("Opening dialog"));
    }
    let (output, call) = fx.app(
        &["dialog", "show", "--title=Hello", "--json"],
        br#"{"text":"Ada"}"#,
    );
    assert_eq!(call.extra("input_title"), Some("Hello"));
    assert!(err(&output).is_empty());
    assert!(tpp_session::json::parse(&out(&output)).is_ok());
}

#[test]
fn bad_public_arguments_exit_with_failure() {
    let fx = Fixture::new("bad-arguments");
    for args in [
        &["volume", "set", "music", "loud"][..],
        &["volume", "set", "misspelled", "3"],
        &["nfc", "write", "--text"],
        &["nfc", "write", "unexpected"],
        &["dialog", "show", "unknown-widget"],
        &["dialog", "show", "text", "unexpected"],
    ] {
        let output = fx.run(args);
        assert_eq!(code(&output), 2, "{args:?}: {}", err(&output));
        assert!(out(&output).is_empty(), "{args:?}");
        assert!(!err(&output).is_empty(), "{args:?}");
    }
}

#[test]
fn audit_actions() {
    let fx = Fixture::new("audit-actions");
    let (output, call) = fx.app(&["sms", "conversations"], b"[]");
    assert_eq!(code(&output), 0, "{}", err(&output));
    assert!(call.has("--ez", "conversation-list", "true"));
    let (output, call) = fx.app(&["location", "last", "--provider=network"], b"[]");
    assert_eq!(code(&output), 0, "{}", err(&output));
    assert_eq!(call.extra("request"), Some("last"));
    assert_eq!(call.extra("provider"), Some("network"));
}

#[test]
fn unique_prefixes_resolve_commands_and_actions() {
    let fx = Fixture::new("prefixes");
    let (output, call) = fx.app(&["not", "l"], b"[]");
    assert_eq!(code(&output), 0, "{}", err(&output));
    assert_eq!(call.method(), "NotificationList");
    assert_eq!(
        out(&fx.run(&["help", "not", "l"])),
        out(&fx.run(&["notification", "list", "--help"]))
    );
    assert_eq!(
        out(&fx.run(&["sess", "l", "--help"])),
        out(&fx.run(&["session", "list", "--help"]))
    );
    let ambiguous = fx.run(&["s"]);
    assert_eq!(code(&ambiguous), 2);
    assert!(err(&ambiguous).contains("session") && err(&ambiguous).contains("sensor"));
    let ambiguous = fx.run(&["media", "p"]);
    assert_eq!(code(&ambiguous), 2);
    assert!(err(&ambiguous).contains("pause, play"));
    let (_, options) = complete(&fx, &["not", "l", "--"]);
    assert!(options.contains(&"--help".to_owned()));
}

#[test]
fn toast_requires_a_message_and_keeps_piped_input_quiet() {
    let fx = Fixture::new("toast-input");
    let output = fx.run(&["toast"]);
    assert_eq!(code(&output), 2);
    assert!(out(&output).is_empty());
    assert!(err(&output).contains("no message received"));
    let message = fx.dir.join("message");
    fs::write(&message, b"Build finished\n").unwrap();
    let (output, call) = fx.app_with(&["toast"], b"", |command| {
        command.stdin(Stdio::from(fs::File::open(&message).unwrap()));
    });
    assert_eq!(code(&output), 0);
    assert_eq!(call.method(), "Toast");
    assert_eq!(out(&output), "Toast requested\n");
    assert_eq!(call.stdin, b"Build finished\n");
    assert!(err(&output).is_empty());
    let (output, call) = fx.app(&["toast", "--", "-n"], b"");
    assert_eq!(code(&output), 0);
    assert_eq!(call.stdin, b"-n\n");
}

#[test]
fn public_help_and_input_errors_are_consistent() {
    let fx = Fixture::new("public-usage");
    let help = fx.run(&["toast", "--short", "--help"]);
    assert_eq!(code(&help), 0);
    assert!(out(&help).contains("Usage: tpp toast"));
    assert!(err(&help).is_empty());

    for args in [
        &["help", "battery", "typo"][..],
        &["brightness", "nonsense"],
        &["brightness", "256"],
        &["brightness", "2junk"],
        &["wallpaper"],
        &[
            "wallpaper",
            "--file",
            "image",
            "--url",
            "https://example.invalid",
        ],
    ] {
        let output = fx.run(args);
        assert_eq!(code(&output), 2, "{args:?}");
        assert!(out(&output).is_empty(), "{args:?}");
        assert!(!err(&output).is_empty(), "{args:?}");
    }
}

#[test]
fn narrow_help_stacks_command_descriptions() {
    let fx = Fixture::new("narrow-help");
    let narrow = fx
        .command(&["--help"])
        .env("COLUMNS", "45")
        .output_retry()
        .unwrap();
    let wide = fx
        .command(&["--help"])
        .env("COLUMNS", "120")
        .output_retry()
        .unwrap();
    assert!(out(&narrow).lines().all(|line| line.chars().count() <= 45));
    assert!(out(&narrow).contains("  battery\n    Show the battery status"));
    assert!(out(&wide)
        .lines()
        .any(|line| line.contains("battery") && line.contains("Show the battery status")));
}

#[test]
fn text_commands_read_redirected_input() {
    let fx = Fixture::new("text-input");
    let message = fx.dir.join("message");
    fs::write(&message, b"First line\nSecond line\n").unwrap();
    for (args, method) in [
        (&["share"][..], "Share"),
        (&["clipboard", "set"][..], "Clipboard"),
        (&["tts", "speak"][..], "TextToSpeech"),
        (&["sms", "send", "--number", "123"][..], "SmsSend"),
        (&["notification", "send"][..], "Notification"),
    ] {
        let (output, call) = fx.app_with(args, b"", |command| {
            command.stdin(Stdio::from(fs::File::open(&message).unwrap()));
        });
        assert_eq!(code(&output), 0, "{args:?}: {}", err(&output));
        assert_eq!(call.method(), method);
        assert!(call.stdin.starts_with(b"First line\nSecond line\n"));
        assert!(err(&output).is_empty(), "{args:?}");
    }
}

#[test]
fn json_errors_are_structured() {
    let fx = Fixture::new("json-errors");
    let output = fx.run(&["location", "get", "--provider", "bogus", "--json"]);
    assert_eq!(code(&output), 2);
    let parsed = tpp_session::json::parse(&out(&output)).unwrap();
    let error = parsed.get("error").unwrap();
    assert_eq!(
        error.get("exit_code"),
        Some(&tpp_session::json::Value::Number("2".to_owned()))
    );
    assert!(error.get("message").unwrap().display().contains("bogus"));
}

#[test]
fn plugin_action_manifest_resolves_nested_prefixes() {
    let fx = Fixture::new("plugin-actions");
    fx.plugin("app", "printf '%s\\n' \"$@\"");
    fs::write(
        fx.libexec().join("plugins/app.actions"),
        "update\nupdate check\nupdate cancel\nrestart\n",
    )
    .unwrap();
    let output = fx.run(&["app", "u", "ch"]);
    assert_eq!(out(&output), "update\ncheck\n");
    assert_eq!(out(&fx.run(&["help", "app", "re"])), "restart\n--help\n");
    let ambiguous = fx.run(&["app", "u", "c"]);
    assert_eq!(code(&ambiguous), 2);
    assert!(err(&ambiguous).contains("cancel, check"));
    let (_, nested_help) = complete(&fx, &["help", "app", "u", ""]);
    assert_eq!(nested_help, ["cancel", "check"]);
    let (_, candidates) = complete(&fx, &["app", "u", "ch", "--"]);
    assert_eq!(candidates, ["__complete", "update", "check", "--"]);
}

#[test]
fn toast_waits_for_eof_on_a_slow_pipe() {
    use std::os::fd::OwnedFd;
    let fx = Fixture::new("slow-toast");
    let (output, call) = fx.app_with(&["toast"], b"", |command| {
        let (mut writer, reader) = UnixStream::pair().unwrap();
        command.stdin(Stdio::from(OwnedFd::from(reader)));
        std::thread::spawn(move || {
            if writer.write_all(b"first ").is_ok() {
                std::thread::sleep(Duration::from_millis(3100));
                let _ = writer.write_all(b"second");
            }
        });
    });
    assert_eq!(code(&output), 0);
    assert_eq!(call.stdin, b"first second\n");
}

#[test]
fn shortcuts_list_and_run_ask_the_app() {
    let fx = Fixture::new("shortcuts");
    let name = format!("tpp-shortcuts-test-{}", std::process::id());
    let listener =
        UnixListener::bind_addr(&SocketAddr::from_abstract_name(&name).unwrap()).unwrap();
    listener.set_nonblocking(true).unwrap();

    let list_reply = r#"{"result":[{"name":"deploy","background":false,"guest":true,"home_path":".config/termuxpp/shortcuts/deploy","path":"/x"},{"name":"sync","background":true,"guest":false,"home_path":".config/termuxpp/shortcuts/tasks/sync","path":"/y"}]}"#;
    for (args, expected, reply, output) in [
        (
            &["shortcuts"][..],
            r#"["shortcuts", "list"]"#,
            list_reply,
            "deploy  session     guest   ~/.config/termuxpp/shortcuts/deploy",
        ),
        (
            &["short", "deploy", "--background", "--", "a b"][..],
            r#"["shortcuts", "run", {"name": "deploy", "background": true, "args": ["a b"]}]"#,
            r#"{"result":{"name":"deploy","background":true}}"#,
            "",
        ),
        (
            &["shortcuts", "cat", "deploy"][..],
            r#"["shortcuts", "cat", "deploy"]"#,
            r##"{"result":"#!/bin/sh\necho hi\n"}"##,
            "#!/bin/sh\necho hi\n",
        ),
        (
            &["shortcuts", "run", "sync"][..],
            r#"["shortcuts", "run", {"name": "sync", "args": []}]"#,
            r#"{"result":{"name":"sync","background":true}}"#,
            "",
        ),
    ] {
        let child = fx
            .command(args)
            .env("TPP_SESSION_SOCKET", &name)
            .stdout(Stdio::piped())
            .stderr(Stdio::piped())
            .spawn()
            .unwrap();
        let deadline = Instant::now() + Duration::from_secs(5);
        let stream = loop {
            match listener.accept() {
                Ok((stream, _)) => break stream,
                Err(error) if error.kind() == io::ErrorKind::WouldBlock => {
                    assert!(Instant::now() < deadline, "no request for {args:?}");
                    std::thread::sleep(Duration::from_millis(5));
                }
                Err(error) => panic!("could not accept request: {error}"),
            }
        };
        stream
            .set_read_timeout(Some(Duration::from_secs(5)))
            .unwrap();
        let mut stream = BufReader::new(stream);
        let mut request = String::new();
        stream.read_line(&mut request).unwrap();
        assert_eq!(request.trim_end(), expected);
        stream
            .get_mut()
            .write_all(format!("{reply}\n").as_bytes())
            .unwrap();
        let output_result = child.wait_with_output().unwrap();
        assert_eq!(code(&output_result), 0, "{}", err(&output_result));
        assert!(
            out(&output_result).contains(output),
            "{}",
            out(&output_result)
        );
    }

    assert_eq!(code(&fx.run(&["shortcuts", "run"])), 2);
    assert_eq!(
        code(&fx.run(&["shortcuts", "x", "--background", "--session"])),
        2
    );
    assert!(out(&fx.run(&["shortcuts", "--help"])).contains("--foreground"));
}

#[test]
fn timers_list_run_reload_and_log_ask_the_app() {
    let fx = Fixture::new("timers");
    let name = format!("tpp-timers-test-{}", std::process::id());
    let listener =
        UnixListener::bind_addr(&SocketAddr::from_abstract_name(&name).unwrap()).unwrap();
    listener.set_nonblocking(true).unwrap();

    let list_reply = r#"{"result":[{"name":"gc","guest":true,"home_path":".config/termuxpp/timers/gc.timer","path":"/x","valid":true,"error":null,"enabled":true,"schedule":"@daily","kind":"cron","next":32503680000000,"next_local":"3000-01-01 00:00:00","last_start":1000,"last_start_local":"1970-01-01 00:00:01","last_exit":0,"running":false},{"name":"bad","guest":false,"home_path":".config/termuxpp/cron/bad.timer","path":"/y","valid":false,"error":"line 2: unknown key"}]}"#;
    for (args, expected, reply, output) in [
        (
            &["timers"][..],
            r#"["timers", "list"]"#,
            list_reply,
            "3000-01-01 00:00:00 (in ",
        ),
        (
            &["timers", "list"][..],
            r#"["timers", "list"]"#,
            list_reply,
            "line 2: unknown key",
        ),
        (
            &["timers", "run", "gc"][..],
            r#"["timers", "run", "gc"]"#,
            r#"{"result":{"name":"gc","started":true}}"#,
            "",
        ),
        (
            &["timers", "reload"][..],
            r#"["timers", "reload"]"#,
            r#"{"result":{"timers":2,"armed":1,"invalid":1,"ran":0}}"#,
            "2 timers, 1 armed, 1 invalid",
        ),
        (
            &["timers", "log", "gc", "-n", "1"][..],
            r#"["timers", "log", "gc", 524288]"#,
            r#"{"result":"--- first\nold\n--- second\nnew\n"}"#,
            "new",
        ),
    ] {
        let child = fx
            .command(args)
            .env("TPP_SESSION_SOCKET", &name)
            .stdout(Stdio::piped())
            .stderr(Stdio::piped())
            .spawn()
            .unwrap();
        let deadline = Instant::now() + Duration::from_secs(5);
        let stream = loop {
            match listener.accept() {
                Ok((stream, _)) => break stream,
                Err(error) if error.kind() == io::ErrorKind::WouldBlock => {
                    assert!(Instant::now() < deadline, "no request for {args:?}");
                    std::thread::sleep(Duration::from_millis(5));
                }
                Err(error) => panic!("could not accept request: {error}"),
            }
        };
        stream
            .set_read_timeout(Some(Duration::from_secs(5)))
            .unwrap();
        let mut stream = BufReader::new(stream);
        let mut request = String::new();
        stream.read_line(&mut request).unwrap();
        assert_eq!(request.trim_end(), expected);
        stream
            .get_mut()
            .write_all(format!("{reply}\n").as_bytes())
            .unwrap();
        let output_result = child.wait_with_output().unwrap();
        assert_eq!(code(&output_result), 0, "{}", err(&output_result));
        assert!(
            out(&output_result).contains(output),
            "{}",
            out(&output_result)
        );
        if args.contains(&"log") {
            assert!(!out(&output_result).contains("old"));
        }
    }

    assert_eq!(code(&fx.run(&["timers", "run"])), 2);
    assert_eq!(code(&fx.run(&["timers", "log"])), 2);
    assert_eq!(code(&fx.run(&["timers", "frobnicate"])), 2);
    assert!(out(&fx.run(&["timers", "--help"])).contains("OnCalendar"));
}

#[test]
fn version_shows_the_guest_and_the_app() {
    let fx = Fixture::new("version");
    let share = fx.dir.join("usr/share/tpp");
    fs::create_dir_all(&share).unwrap();
    fs::write(
        share.join("source-version"),
        format!("{}\n", "a".repeat(64)),
    )
    .unwrap();
    fs::write(share.join("app-version"), "1.0.0+abc1234\n").unwrap();
    // The guest: its current system runs a tpp package with its source digest.
    let runtime = fx.dir.join("runtime");
    let system = "cccccccccccccccccccccccccccccccc-termuxpp-system-p11";
    let package = "nix/store/dddddddddddddddddddddddddddddddd-tpp-0.1.0";
    let root = runtime.join("root");
    fs::create_dir_all(root.join("nix/store").join(system).join("sw/bin")).unwrap();
    fs::create_dir_all(root.join(package).join("share/tpp")).unwrap();
    fs::write(runtime.join("current-system"), system).unwrap();
    fs::write(
        root.join("nix/store").join(system).join("sw/bin/tpp"),
        format!("exec /{package}/bin/tpp \"$@\"\n"),
    )
    .unwrap();
    fs::write(
        root.join(package).join("share/tpp/source-version"),
        "b".repeat(64),
    )
    .unwrap();

    for args in [&["version"][..], &["--version"][..]] {
        let output = fx
            .command(args)
            .env("TPP_APP_PREFIX", fx.dir.join("usr"))
            .env("TPP_GUEST_RUNTIME", &runtime)
            .output()
            .unwrap();
        assert_eq!(code(&output), 0, "{args:?}: {}", err(&output));
        let text = out(&output);
        assert!(text.contains("1.0.0+abc1234"), "{text}");
        assert!(text.contains(&"a".repeat(12)), "{text}");
        // A guest build (the Nix package's tests) is the guest itself; any
        // other reads the guest from its runtime.
        let guest = text.lines().find(|l| l.starts_with("guest")).unwrap_or("");
        assert!(
            guest.contains(&"b".repeat(12)) || guest.contains("(this tpp)"),
            "{text}"
        );
        assert!(text.contains("different builds"), "{text}");
    }

    let output = fx
        .command(&["--json", "version"])
        .env("TPP_APP_PREFIX", fx.dir.join("usr"))
        .env("TPP_GUEST_RUNTIME", &runtime)
        .output()
        .unwrap();
    let text = out(&output);
    assert!(text.contains(r#""app_version": "1.0.0+abc1234""#), "{text}");
    assert!(text.contains(r#""same_build": false"#), "{text}");

    let output = fx.run(&["version", "--help"]);
    assert_eq!(code(&output), 0);
    assert!(out(&output).contains("tpp --version"));
    assert_eq!(code(&fx.run(&["version", "extra"])), 2);
}

#[test]
fn boot_list_log_and_run_ask_the_app() {
    let fx = Fixture::new("boot");
    let name = format!("tpp-boot-test-{}", std::process::id());
    let listener =
        UnixListener::bind_addr(&SocketAddr::from_abstract_name(&name).unwrap()).unwrap();
    listener.set_nonblocking(true).unwrap();

    let list_reply = r#"{"result":[{"name":"lsprivilege.sh","path":"/h/.config/termuxpp/boot/lsprivilege.sh","environment":"android","log":"/l","last_run":1,"last_run_local":"2026-12-15 08:00:00","running":false,"exit":1}]}"#;
    for (args, expected, reply, output) in [
        (
            &["boot"][..],
            r#"["boot", "list"]"#,
            list_reply,
            "lsprivilege.sh  android  exit 1 (2026-12-15 08:00:00)",
        ),
        (
            &["boot", "log", "lsprivilege.sh", "-n", "1"][..],
            r#"["boot", "log", "lsprivilege.sh", {"max": 524288, "offset": 0, "previous": false}]"#,
            r#"{"result":{"path":"/l","size":20,"text":"== start\nfailed\n== exit status 1\n","running":false,"exit":1}}"#,
            "== exit status 1\n",
        ),
        (
            &["boot", "log", "--previous", "lsprivilege.sh"][..],
            r#"["boot", "log", "lsprivilege.sh", {"max": 524288, "offset": 0, "previous": true}]"#,
            r#"{"result":{"path":"/l.1","size":3,"text":"ok\n","running":false,"exit":0}}"#,
            "ok\n",
        ),
        (
            &["boot", "run", "lsprivilege.sh"][..],
            r#"["boot", "run", "lsprivilege.sh"]"#,
            r#"{"result":{"name":"lsprivilege.sh","environment":"android","log":"/l"}}"#,
            "",
        ),
        (
            &["boot", "cat", "lsprivilege.sh"][..],
            r#"["boot", "cat", "lsprivilege.sh"]"#,
            r##"{"result":"#!/system/bin/sh\nid\n"}"##,
            "#!/system/bin/sh\nid\n",
        ),
    ] {
        let child = fx
            .command(args)
            .env("TPP_SESSION_SOCKET", &name)
            .stdout(Stdio::piped())
            .stderr(Stdio::piped())
            .spawn()
            .unwrap();
        let deadline = Instant::now() + Duration::from_secs(5);
        let stream = loop {
            match listener.accept() {
                Ok((stream, _)) => break stream,
                Err(error) if error.kind() == io::ErrorKind::WouldBlock => {
                    assert!(Instant::now() < deadline, "no request for {args:?}");
                    std::thread::sleep(Duration::from_millis(5));
                }
                Err(error) => panic!("could not accept request: {error}"),
            }
        };
        stream
            .set_read_timeout(Some(Duration::from_secs(5)))
            .unwrap();
        let mut stream = BufReader::new(stream);
        let mut request = String::new();
        stream.read_line(&mut request).unwrap();
        assert_eq!(request.trim_end(), expected);
        stream
            .get_mut()
            .write_all(format!("{reply}\n").as_bytes())
            .unwrap();
        let output_result = child.wait_with_output().unwrap();
        assert_eq!(code(&output_result), 0, "{}", err(&output_result));
        assert!(
            out(&output_result).contains(output),
            "{}",
            out(&output_result)
        );
        if args == ["boot", "log", "lsprivilege.sh", "-n", "1"] {
            assert!(!out(&output_result).contains("failed"));
        }
    }

    assert_eq!(code(&fx.run(&["boot", "run"])), 2);
    assert_eq!(code(&fx.run(&["boot", "nope"])), 2);
    assert!(out(&fx.run(&["boot", "--help"])).contains("environment: android"));
}
