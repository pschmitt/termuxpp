//! `XDG_RUNTIME_DIR` for a nixpp that was not started from a terminal session.
//!
//! The launcher sets it for the sessions of the app. A command over SSH, a
//! boot script or an intent may come without it, and then the tools that nixpp
//! starts fail: an `ssh_config` that names `${XDG_RUNTIME_DIR}` is an error for
//! ssh when the variable is not set, which made every builder unreachable.

use std::ffi::OsStr;
use std::path::{Path, PathBuf};

/// The directory to set: the guest's own, when `current` says nothing.
fn fallback(current: Option<&OsStr>, base: &Path, uid: u32) -> Option<PathBuf> {
    if current.is_some_and(|value| !value.is_empty()) {
        return None;
    }
    let directory = base.join(uid.to_string());
    directory.is_dir().then_some(directory)
}

/// Set `XDG_RUNTIME_DIR` to `/run/user/<uid>` if it is missing and that
/// directory exists. Call before any thread starts.
pub fn ensure() {
    // SAFETY: getuid has no preconditions and cannot fail.
    let uid = unsafe { libc::getuid() };
    let current = std::env::var_os("XDG_RUNTIME_DIR");
    if let Some(directory) = fallback(current.as_deref(), Path::new("/run/user"), uid) {
        // SAFETY: called at the start of main, before any other thread exists.
        unsafe { std::env::set_var("XDG_RUNTIME_DIR", directory) };
    }
}

#[cfg(test)]
mod tests {
    use super::fallback;
    use std::ffi::OsStr;

    #[test]
    fn only_a_missing_value_is_replaced_and_only_by_an_existing_directory() {
        let base = std::env::temp_dir().join(format!("nixpp-runtime-dir-{}", std::process::id()));
        let own = base.join("10889");
        std::fs::create_dir_all(&own).unwrap();
        assert_eq!(fallback(None, &base, 10889), Some(own.clone()));
        assert_eq!(fallback(Some(OsStr::new("")), &base, 10889), Some(own));
        assert_eq!(fallback(Some(OsStr::new("/mine")), &base, 10889), None);
        assert_eq!(fallback(None, &base, 10890), None);
        std::fs::remove_dir_all(&base).unwrap();
    }
}
