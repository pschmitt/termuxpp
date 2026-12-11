# Runtime compatibility fixes

The guest runs glibc programs under TermuxPP's launcher, which translates
syscalls with seccomp and SIGSYS. A few packages need targeted fixes for this
runtime. They live in [`nix/overlay/`](../../nix/overlay) (`overlays.default`),
separate from the native Android/Bionic packages. Keep future runtime-specific
package fixes there.

## Overlay

- Neovim is built with LuaJIT's JIT disabled (see the
  [runtime gate](nix-activation.md#runtime-gate)): executable-memory
  allocation in the guest made JIT-enabled startup intermittently fail. A
  test-only upstream patch waits for asynchronous Tree-sitter work without
  changing production parsing.
- `iputils` is built without capability setup (`-DUSE_CAP=false`), which
  failed with `prctl: Operation not permitted` in SSH-launched sessions.
- `comma` runs without `NIX_PATH`, so it stays on the flake registry.

A generated Nixpkgs facade with an explicitly locked local input supplies the
pinned registry and `<nixpkgs>`, so `nix shell nixpkgs#iputils` and
`nix-shell -p iputils` select the same Android-aware variant. Explicit
upstream URLs or another registry bypass this overlay and are not covered by
the compatibility guarantee.

## Signal stacks

The launcher's SIGSYS handler needs 17-25 KiB for its path buffers, more than
a goroutine stack or Rust's ~16 KiB alternate signal stacks hold; threaded
programs such as `eza`, `ripgrep`, `fd`, `bat`, `rbw` and `zoxide` crashed on
it. The launcher therefore installs the handler with `SA_ONSTACK`, so the
kernel's signal frame lands on the thread's alternate stack, and does the
handler's own work on a stack of its own
([`launcher-sigsys-onstack.patch`](../../pkgs/nixpp/launcher-sigsys-onstack.patch),
[`launcher-handler-stack.patch`](../../pkgs/nixpp/launcher-handler-stack.patch)).
Programs need no preload or wrapper for it. Version probes (`rg --version`)
passed even when real use crashed, so the
[runtime gate](nix-activation.md#runtime-gate) runs real listings, searches
and renders of these programs.

The glibc `nixpp` executable reserves its own main-thread alternate signal
stack at startup (`pkgs/nixpp/source/src/signal_stack.rs`): 128 KiB plus the
kernel's minimum signal-frame requirement, rounded to pages, with a lower guard
page. The mapping remains allocated until exit. It is embedded in the Rust
binary, not a wrapper or inherited preload; the Android/Bionic controller is
unchanged. Production guest commands are single-threaded. Any future guest
worker thread needs an equivalent reservation. The launcher does not enforce a
global minimum.

## Acceptance check

Run `python3 -I nix/home-manager/scripts/check-eza.py` inside the activated
guest for 60 real listings covering threads, long/icon/tree/Git output and
symlinks. It creates and removes its own fixture. Linux builds and
configuration assertions do not replace this Android acceptance check.
