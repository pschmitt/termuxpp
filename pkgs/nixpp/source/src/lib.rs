//! nixpp: declarative Android guest system manager and native journaled controller.
//!
//! One executable plays several roles:
//!
//! * the guest CLI (`prepare`, `build`, `rebuild`, `switch`, `check`,
//!   `list-generations`, `rollback`, `recover`) which talks to the controller
//!   over a Unix socket,
//! * the native controller (`serve` and the direct `controller` operations)
//!   which owns the system state, the activation journal and all locks,
//! * `init` and `resume`, which prepare the isolated runtime.

pub(crate) mod app_cgroup;
mod archive;
mod archive_push;
pub mod bootstrap;
pub mod cli;
pub mod controller;
mod enroll;
pub mod error;
pub mod fsutil;
mod gc;
pub mod guest;
mod lease;
pub(crate) mod native_update;
pub mod notify;
mod outer;
mod outer_remote;
pub(crate) mod prefix_update;
pub mod preload;
pub mod progress;
pub mod provision;
pub mod runner;
pub(crate) mod runtime_apk;
pub mod runtime_dir;
pub mod server;
pub mod services;
mod setup;
#[cfg(all(target_os = "linux", target_env = "gnu"))]
pub mod signal_stack;
pub mod store;
pub mod ui;
pub mod upgrade_events;
mod upgrade_lease;
pub(crate) mod watch;

#[cfg(test)]
mod testutil;
