//! The direct way to the app: the native transport hands the `am` command line
//! to the app's direct server instead of running `am`, and goes on with `am`
//! when the server is absent (an older app), refuses, or does not answer (a
//! frozen app). The server here is a stand-in on a real abstract unix socket
//! with a name of its own (`TPP_API_DIRECT_SOCKET`), so the tests can run in
//! parallel and need no app.

#![cfg(any(target_os = "linux", target_os = "android"))]

mod common;

use common::plugin::*;
use std::io::{Read, Write};
#[cfg(target_os = "android")]
use std::os::android::net::SocketAddrExt;
#[cfg(not(target_os = "android"))]
use std::os::linux::net::SocketAddrExt;
use std::os::unix::net::{SocketAddr, UnixListener, UnixStream};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::mpsc;
use std::thread;
use std::time::Duration;
use tpp_api::{Call, Env};

static COUNTER: AtomicUsize = AtomicUsize::new(0);

fn unique_name() -> String {
    format!(
        "tpp-api-test://direct-{}-{}",
        std::process::id(),
        COUNTER.fetch_add(1, Ordering::SeqCst)
    )
}

/// How the stand-in server answers.
#[derive(Clone, Copy)]
enum Mode {
    /// status 0, then the plugin connects to the sockets of the call
    Accept,
    /// status 1: the app refused
    Refuse,
    /// reads the request and never answers
    Hang,
}

/// The arguments of one request, as the app's server reads them.
fn read_request(c: &mut UnixStream) -> Vec<String> {
    let mut len = [0u8; 4];
    c.read_exact(&mut len).unwrap();
    let mut body = vec![0u8; u32::from_be_bytes(len) as usize];
    c.read_exact(&mut body).unwrap();
    assert_eq!(body.last(), Some(&0), "arguments are NUL terminated");
    body[..body.len() - 1]
        .split(|b| *b == 0)
        .map(|a| String::from_utf8(a.to_vec()).unwrap())
        .collect()
}

/// Serve one request; the argument vector goes to the receiver.
fn serve(name: &str, mode: Mode) -> mpsc::Receiver<Vec<String>> {
    let listener = UnixListener::bind_addr(&SocketAddr::from_abstract_name(name).unwrap()).unwrap();
    let (tx, rx) = mpsc::channel();
    thread::spawn(move || {
        let (mut c, _) = listener.accept().unwrap();
        let argv = read_request(&mut c);
        let _ = tx.send(argv.clone());
        match mode {
            Mode::Refuse => {
                c.write_all(b"\x01nope").unwrap();
            }
            Mode::Accept => {
                c.write_all(&[0]).unwrap();
                let extra = |n: &str| {
                    let i = argv.iter().position(|a| a == n).unwrap();
                    argv[i + 1].clone()
                };
                let mut reply = connect(&extra("socket_output")).unwrap();
                let stdin = connect(&extra("socket_input")).unwrap();
                let mut input = Vec::new();
                (&stdin).read_to_end(&mut input).unwrap();
                reply.write_all(b"direct:").unwrap();
                reply.write_all(&input).unwrap();
            }
            Mode::Hang => thread::sleep(Duration::from_secs(5)),
        }
    });
    rx
}

fn env_for(am: Option<&FakeAm>, name: &str) -> Env {
    let mut env = match am {
        Some(am) => am.env(),
        None => {
            let mut e = Env::empty();
            e.set("TPP_API_AM", "/nonexistent/tpp-api-test/am");
            e
        }
    };
    env.set("TPP_API_DIRECT_SOCKET", name);
    env.set("TPP_API_DIRECT_TIMEOUT_MS", "300");
    env
}

#[test]
fn the_direct_server_takes_the_call_without_am() {
    let name = unique_name();
    let requests = serve(&name, Mode::Accept);
    // no am at all: the call can only succeed through the direct socket
    let done = call_native(
        Call::new("Echo").es("text", "a b"),
        Box::new(std::io::Cursor::new(b"in".to_vec())),
        env_for(None, &name),
    );
    assert!(done.result.is_ok(), "{:?}", done.result);
    assert_eq!(done.out, b"direct:in");
    let argv = requests.recv().unwrap();
    assert_eq!(
        &argv[..4],
        ["broadcast", "--user", "0", "-n"].map(String::from)
    );
    assert_eq!(argv[4], tpp_api::native::RECEIVER);
    assert!(argv.windows(2).any(|w| w == ["api_method", "Echo"]));
    // a value with blanks stays one argument
    assert!(argv.windows(3).any(|w| w == ["--es", "text", "a b"]));
}

#[test]
fn a_refusal_falls_back_to_am() {
    let am = match FakeAm::new("direct-refused", "exit 0") {
        Some(am) => am,
        None => return,
    };
    let name = unique_name();
    let requests = serve(&name, Mode::Refuse);
    let plugin = spawn_plugin(&am.argv, |c| {
        let mut reply = connect(&c.reply_socket).unwrap();
        let _ = connect(&c.stdin_socket).unwrap();
        reply.write_all(b"via am").unwrap();
    });
    let done = call_native(
        Call::new("Echo"),
        Box::new(std::io::empty()),
        env_for(Some(&am), &name),
    );
    assert!(done.result.is_ok(), "{:?}", done.result);
    assert_eq!(done.out, b"via am");
    plugin.join().unwrap();
    assert!(requests.recv().is_ok(), "the direct server was asked first");
}

#[test]
fn a_server_that_never_answers_falls_back_to_am() {
    let am = match FakeAm::new("direct-hung", "exit 0") {
        Some(am) => am,
        None => return,
    };
    let name = unique_name();
    let _requests = serve(&name, Mode::Hang);
    let plugin = spawn_plugin(&am.argv, |c| {
        let mut reply = connect(&c.reply_socket).unwrap();
        let _ = connect(&c.stdin_socket).unwrap();
        reply.write_all(b"via am").unwrap();
    });
    let started = std::time::Instant::now();
    let done = call_native(
        Call::new("Echo"),
        Box::new(std::io::empty()),
        env_for(Some(&am), &name),
    );
    assert!(done.result.is_ok(), "{:?}", done.result);
    assert_eq!(done.out, b"via am");
    assert!(started.elapsed() < Duration::from_secs(4));
    plugin.join().unwrap();
}

#[test]
fn without_a_server_am_is_used() {
    let am = match FakeAm::new("direct-absent", "exit 0") {
        Some(am) => am,
        None => return,
    };
    let plugin = spawn_plugin(&am.argv, |c| {
        let mut reply = connect(&c.reply_socket).unwrap();
        let _ = connect(&c.stdin_socket).unwrap();
        reply.write_all(b"via am").unwrap();
    });
    let done = call_native(
        Call::new("Echo"),
        Box::new(std::io::empty()),
        env_for(Some(&am), &unique_name()),
    );
    assert!(done.result.is_ok(), "{:?}", done.result);
    assert_eq!(done.out, b"via am");
    plugin.join().unwrap();
}

#[test]
fn tpp_api_direct_0_skips_the_server() {
    let am = match FakeAm::new("direct-off", "exit 0") {
        Some(am) => am,
        None => return,
    };
    let name = unique_name();
    let requests = serve(&name, Mode::Accept);
    let plugin = spawn_plugin(&am.argv, |c| {
        let mut reply = connect(&c.reply_socket).unwrap();
        let _ = connect(&c.stdin_socket).unwrap();
        reply.write_all(b"via am").unwrap();
    });
    let mut env = env_for(Some(&am), &name);
    env.set("TPP_API_DIRECT", "0");
    let done = call_native(Call::new("Echo"), Box::new(std::io::empty()), env);
    assert!(done.result.is_ok(), "{:?}", done.result);
    assert_eq!(done.out, b"via am");
    plugin.join().unwrap();
    assert!(
        requests.recv_timeout(Duration::from_millis(200)).is_err(),
        "the direct server must not be contacted"
    );
}
