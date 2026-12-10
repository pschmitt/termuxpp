//! `clipboard-set`: `tpp clipboard set [text]`, `tpp clipboard set -i [-t MIME]`.
//!
//! Deviations: `-i` (image) and `-t MIME` are TermuxPP additions. With them
//! the standard input is an image that goes onto the Android clipboard as it
//! is; the script knew only `-h`, so it rejected both as illegal options.
use crate::{Call, Io, Stdin};
use std::io::Read;

pub const USAGE: &str = include_str!("../help/clipboard-set.txt");
const NAME: &str = "tpp clipboard set";
const SET_MAGIC: &[u8] = b"\0TPPSET1\n";
const MAX_IMAGE_BYTES: u64 = 32 * 1024 * 1024;

pub fn run(args: &[String], io: &mut Io) -> i32 {
    use crate::getopts::{Getopts, Opt};
    let mut g = Getopts::new(args, ":hit:");
    let mut image = false;
    let mut mime = None;
    while let Some(o) = g.next_opt() {
        match o {
            Opt::Flag('h') => return super::show_usage(io, USAGE),
            Opt::Flag('i') => image = true,
            Opt::Arg('t', value) => {
                image = true;
                mime = Some(value);
            }
            Opt::Illegal(c) | Opt::MissingArg(c) | Opt::Arg(c, _) | Opt::Flag(c) => {
                return super::illegal_option(io, NAME, c)
            }
        }
    }
    let rest = g.rest();
    if image {
        if !rest.is_empty() {
            return super::invalid_argument(
                io,
                &format!("{NAME}: --image reads the image from standard input, not from arguments"),
            );
        }
        return set_image(io, mime.as_deref());
    }

    let call = Call::new("Clipboard").e("api_version", 2).ez("set", true);
    if rest.is_empty() && io.strict_usage {
        return match io.read_message(NAME, "tpp clipboard set \"Text to copy\"") {
            Ok(text) => io.run_call(call.stdin_bytes(text)),
            Err(status) => status,
        };
    }
    if rest.is_empty() {
        io.run_call(call)
    } else {
        // echo -n "$@" | termux-api ...
        io.run_call(call.stdin(Stdin::Bytes(rest.join(" ").into_bytes())))
    }
}

fn set_image(io: &mut Io, mime: Option<&str>) -> i32 {
    use std::io::IsTerminal;
    if io.strict_usage && std::io::stdin().is_terminal() {
        io.errln(&format!("{NAME}: pipe the image into the command."));
        io.errln(&format!("Example: curl -s URL | {NAME} --image"));
        return 2;
    }
    let mut bytes = Vec::new();
    if let Err(error) = io
        .take_stdin()
        .take(MAX_IMAGE_BYTES + 1)
        .read_to_end(&mut bytes)
    {
        io.errln(&format!("{NAME}: could not read the image: {error}"));
        return 1;
    }
    if bytes.is_empty() {
        io.errln(&format!("{NAME}: no image data on standard input"));
        return 1;
    }
    if bytes.len() as u64 > MAX_IMAGE_BYTES {
        io.errln(&format!("{NAME}: the image is larger than 32 MiB"));
        return 1;
    }

    let mut call = Call::new("Clipboard").es("api_version", 5).ez("set", true);
    if let Some(mime) = mime {
        call = call.es("mime_type", mime);
    }
    let (output, mut reply) = match io.call_capture(call.stdin(Stdin::Bytes(bytes))) {
        Ok(value) => value,
        Err(error) => {
            io.errln(&format!("tpp: {error}"));
            return 1;
        }
    };
    reply.close_fd();
    match output.strip_prefix(SET_MAGIC) {
        Some(b"ok\n") => 0,
        Some(answer) if answer.starts_with(b"error\n") => {
            let message = String::from_utf8_lossy(&answer[b"error\n".len()..]);
            io.errln(&format!("{NAME}: {}", message.trim_end()));
            1
        }
        _ => {
            io.errln(&format!(
                "{NAME}: the app cannot set clipboard images; update the TermuxPP app"
            ));
            1
        }
    }
}

#[cfg(test)]
mod tests {
    use crate::testing::{run_with, FakeTransport};

    const PNG: &[u8] = b"\x89PNG\r\n\x1a\n\0\0\0\rIHDR\0\xff\n";

    #[test]
    fn image_bytes_reach_the_app_untouched() {
        let transport = FakeTransport::replying("\0TPPSET1\nok\n");
        let outcome = run_with("clipboard-set", &["-i"], PNG, &transport, &[]);
        assert_eq!(outcome.status, 0);
        assert!(outcome.stdout.is_empty());
        assert!(outcome.stderr.is_empty());
        let calls = transport.calls();
        assert_eq!(calls[0].method, "Clipboard");
        assert_eq!(
            calls[0].args,
            ["--es", "api_version", "5", "--ez", "set", "true"]
        );
        assert_eq!(calls[0].stdin, PNG);
    }

    #[test]
    fn a_type_is_passed_on_and_implies_an_image() {
        let transport = FakeTransport::replying("\0TPPSET1\nok\n");
        let outcome = run_with(
            "clipboard-set",
            &["-t", "image/svg+xml"],
            b"<svg/>",
            &transport,
            &[],
        );
        assert_eq!(outcome.status, 0);
        assert_eq!(
            transport.calls()[0].args,
            [
                "--es",
                "api_version",
                "5",
                "--ez",
                "set",
                "true",
                "--es",
                "mime_type",
                "image/svg+xml"
            ]
        );
    }

    #[test]
    fn the_apps_refusal_and_old_apps_are_errors() {
        for (reply, message) in [
            (
                "\0TPPSET1\nerror\nthe data is image/png, not image/jpeg\n",
                "tpp clipboard set: the data is image/png, not image/jpeg\n",
            ),
            (
                "some clipboard text",
                "tpp clipboard set: the app cannot set clipboard images; update the TermuxPP app\n",
            ),
        ] {
            let transport = FakeTransport::replying(reply);
            let outcome = run_with("clipboard-set", &["-i"], PNG, &transport, &[]);
            assert_eq!(outcome.status, 1);
            assert!(outcome.stdout.is_empty());
            assert_eq!(String::from_utf8_lossy(&outcome.stderr), message);
        }
    }

    #[test]
    fn empty_input_and_operands_never_reach_the_app() {
        let transport = FakeTransport::replying("\0TPPSET1\nok\n");
        let empty = run_with("clipboard-set", &["-i"], b"", &transport, &[]);
        assert_eq!(empty.status, 1);
        assert_eq!(
            String::from_utf8_lossy(&empty.stderr),
            "tpp clipboard set: no image data on standard input\n"
        );
        let operand = run_with("clipboard-set", &["-i", "file.png"], PNG, &transport, &[]);
        assert_eq!(operand.status, 1);
        assert!(transport.calls().is_empty());
    }

    #[test]
    fn text_is_unchanged() {
        let transport = FakeTransport::replying("");
        let outcome = run_with("clipboard-set", &["a", "b"], b"", &transport, &[]);
        assert_eq!(outcome.status, 0);
        let calls = transport.calls();
        assert_eq!(
            calls[0].args,
            ["-e", "api_version", "2", "--ez", "set", "true"]
        );
        assert_eq!(calls[0].stdin, b"a b");
    }
}
