//! `tpp version` and `tpp --version`: the tpp of the Nix guest (inner) and
//! the one the app ships (outer), whichever of them runs.
//!
//! A build knows itself from build time: `TPP_BUILD_FLAVOR` (`guest` for the
//! Nix package, `app` for the APK's) and `TPP_SOURCE_VERSION`, the digest of
//! the tpp sources that pkgs/nixpp/tpp.nix and app/tpp-native.gradle compute
//! alike. The other side is read from files:
//!
//! - the app's: `PREFIX/share/tpp/source-version` and `app-version` (the app's
//!   version name), seen from the guest under `/outer` or `/android`;
//! - the guest's: the runtime's `current-system`, whose `sw/bin/tpp` wrapper
//!   runs a tpp package with `share/tpp/source-version` next to its binary.
//!
//! `TPP_APP_PREFIX` and `TPP_GUEST_RUNTIME` override where they are looked for.

use std::fs;
use std::path::{Path, PathBuf};

use tpp_session::json::Value;

const APP_DATA: &str = "/data/data/dev.pschmitt.termux";

/// One tpp: what is known about it.
#[derive(Default, Debug, PartialEq)]
struct Side {
    /// The app's version name (`1.0.0+ecea636`), for the app's tpp.
    app_version: Option<String>,
    /// The digest of the tpp sources it was built from.
    source: Option<String>,
    /// Whether this is the tpp that runs.
    running: bool,
}

fn read_trimmed(path: &Path) -> Option<String> {
    let text = fs::read_to_string(path).ok()?;
    let text = text.trim();
    (!text.is_empty()).then(|| text.to_owned())
}

/// What this binary is: `guest`, `app`, or `None` for a development build.
fn flavor() -> Option<&'static str> {
    option_env!("TPP_BUILD_FLAVOR").filter(|f| !f.is_empty())
}

fn own_source() -> Option<String> {
    option_env!("TPP_SOURCE_VERSION")
        .filter(|v| !v.is_empty())
        .map(str::to_owned)
}

/// The app's prefix as this tpp sees it.
fn app_prefixes() -> Vec<PathBuf> {
    if let Some(p) = std::env::var_os("TPP_APP_PREFIX").filter(|p| !p.is_empty()) {
        return vec![PathBuf::from(p)];
    }
    if flavor() == Some("guest") {
        vec![
            PathBuf::from("/outer"),
            PathBuf::from(format!("/android{APP_DATA}/files/usr")),
        ]
    } else {
        // Run through Android's linker (tpp --outer), the binary's own
        // directory says nothing: the app's prefix, also as the guest sees it.
        vec![
            crate::ctx::prefix(),
            PathBuf::from(format!("{APP_DATA}/files/usr")),
            PathBuf::from(format!("/android{APP_DATA}/files/usr")),
        ]
    }
}

fn app_side() -> Side {
    for prefix in app_prefixes() {
        let share = prefix.join("share/tpp");
        let side = Side {
            app_version: read_trimmed(&share.join("app-version")),
            source: read_trimmed(&share.join("source-version")),
            running: false,
        };
        if side.source.is_some() || side.app_version.is_some() {
            return side;
        }
    }
    Side::default()
}

/// The store path of the tpp package a guest `tpp` wrapper runs.
fn wrapped_tpp(wrapper: &str) -> Option<&str> {
    wrapper
        .split(|c: char| c.is_whitespace() || c == '"' || c == '\'')
        .find_map(|word| {
            let package = word.strip_suffix("/bin/tpp")?;
            let name = package.strip_prefix("/nix/store/")?;
            // 32 hash characters, a dash, then the package name.
            (name.len() > 33 && !name.contains('/') && name[33..].starts_with("tpp-"))
                .then_some(package)
        })
}

/// The guest's tpp, read from the outside (the app's side).
fn guest_side() -> Side {
    let runtimes = match std::env::var_os("TPP_GUEST_RUNTIME").filter(|p| !p.is_empty()) {
        Some(runtime) => vec![PathBuf::from(runtime)],
        // On Android, or (tpp --outer) inside the guest, which sees it under /android.
        None => ["", "/android"]
            .iter()
            .map(|top| {
                PathBuf::from(format!(
                    "{top}{APP_DATA}/files/home/.local/share/termuxpp-nix"
                ))
            })
            .collect(),
    };
    let source = runtimes.iter().find_map(|runtime| guest_source(runtime));
    Side {
        source,
        ..Side::default()
    }
}

/// The guest tpp's source digest, read from the runtime directory.
fn guest_source(runtime: &Path) -> Option<String> {
    let root = runtime.join("root");
    read_trimmed(&runtime.join("current-system")).and_then(|system| {
        let wrapper =
            fs::read_to_string(root.join("nix/store").join(&system).join("sw/bin/tpp")).ok()?;
        let package = wrapped_tpp(&wrapper)?;
        read_trimmed(
            &root
                .join(package.trim_start_matches('/'))
                .join("share/tpp/source-version"),
        )
    })
}

fn short(source: &Option<String>) -> String {
    source
        .as_deref()
        .map_or("unknown".to_owned(), |s| s.chars().take(12).collect())
}

fn json(side: &Side) -> Value {
    let mut fields = Vec::new();
    if let Some(v) = &side.app_version {
        fields.push(("app_version".to_owned(), Value::string(v)));
    }
    fields.push((
        "source".to_owned(),
        side.source.as_deref().map_or(Value::Null, Value::string),
    ));
    fields.push(("running".to_owned(), Value::Bool(side.running)));
    Value::Object(fields)
}

/// The two sides, the running one filled in from build time.
fn sides() -> (Side, Side) {
    let (mut guest, mut app) = match flavor() {
        Some("guest") => (Side::default(), app_side()),
        _ => (guest_side(), app_side()),
    };
    match flavor() {
        Some("guest") => {
            guest.source = own_source();
            guest.running = true;
        }
        Some(_) => {
            // The app's own tpp: its build time knows the source, the file the
            // version name.
            app.source = own_source().or(app.source);
            app.running = true;
        }
        None => {}
    }
    (guest, app)
}

pub fn run(json_output: bool) -> i32 {
    let (guest, app) = sides();
    let same = match (&guest.source, &app.source) {
        (Some(g), Some(a)) => Some(g == a),
        _ => None,
    };
    if json_output {
        let value = Value::Object(vec![
            ("guest".to_owned(), json(&guest)),
            ("app".to_owned(), json(&app)),
            (
                "same_build".to_owned(),
                same.map_or(Value::Null, Value::Bool),
            ),
        ]);
        return crate::cli::render_json(&value);
    }
    let running = |side: &Side| if side.running { "  (this tpp)" } else { "" };
    let mut text = String::new();
    if flavor().is_none() {
        text.push_str(&format!(
            "tpp      development build, source {}\n",
            short(&own_source())
        ));
    }
    text.push_str(&format!(
        "guest    tpp source {}{}\n",
        short(&guest.source),
        running(&guest)
    ));
    text.push_str(&format!(
        "app      TermuxPP {}, tpp source {}{}\n",
        app.app_version.as_deref().unwrap_or("unknown"),
        short(&app.source),
        running(&app)
    ));
    if same == Some(false) {
        text.push_str(
            "The guest's tpp and the app's are different builds: nixpp upgrade, or update the app.\n",
        );
    }
    crate::cli::write_out(text.as_bytes());
    0
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn finds_the_tpp_package_a_wrapper_runs() {
        let wrapper = "#!/bin/bash\nexport TPP_API_AM=/nix/store/aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa-termux-am/bin/am\n\
            exec /nix/store/bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb-tpp-0.1.0/bin/tpp \"$@\"\n";
        assert_eq!(
            wrapped_tpp(wrapper),
            Some("/nix/store/bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb-tpp-0.1.0")
        );
        assert_eq!(wrapped_tpp("exec /usr/bin/tpp"), None);
    }

    #[test]
    fn reads_the_guest_from_its_runtime() {
        let dir = std::env::temp_dir().join(format!("tpp-version-{}", std::process::id()));
        let system = "cccccccccccccccccccccccccccccccc-termuxpp-system-p11";
        let package = "/nix/store/dddddddddddddddddddddddddddddddd-tpp-0.1.0";
        let root = dir.join("root");
        fs::create_dir_all(root.join("nix/store").join(system).join("sw/bin")).unwrap();
        fs::create_dir_all(root.join(&package[1..]).join("share/tpp")).unwrap();
        fs::write(dir.join("current-system"), format!("{system}\n")).unwrap();
        fs::write(
            root.join("nix/store").join(system).join("sw/bin/tpp"),
            format!("exec {package}/bin/tpp \"$@\"\n"),
        )
        .unwrap();
        fs::write(
            root.join(&package[1..]).join("share/tpp/source-version"),
            "abc123\n",
        )
        .unwrap();
        std::env::set_var("TPP_GUEST_RUNTIME", &dir);
        let side = guest_side();
        std::env::remove_var("TPP_GUEST_RUNTIME");
        let _ = fs::remove_dir_all(&dir);
        assert_eq!(side.source.as_deref(), Some("abc123"));
    }
}
