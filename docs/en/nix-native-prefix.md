# Native prefix, bootstrap tools and launcher

The app's native prefix (`/data/data/dev.pschmitt.termux/files/usr`) is the
slim outer environment: TermuxPP's own files only, no Termux packages, no
bash, no dpkg or APT. Everything else lives in the Nix guest. Native scripts
run under Android's `/system/bin/sh` (`bin/sh` links to it), with
`/system/bin` on `PATH` for tools such as `pm`. The system module
`nix/system/termuxpp.nix` declares what a generation ships.

| Path | Owner |
| --- | --- |
| `bin/nixpp` | nixpp (the generation's `native/nixpp`, `system.nativeNixpp`) |
| `bin/nixpp-setup`, `bin/rbw`, `bin/rbw-agent`, `share/nixpp/*`, `share/licenses/rbw/LICENSE`, `etc/nixpp/setup.conf` | nixpp prefix sync (`system.nativePrefix`) |
| `bin/tpp` (link into the APK), `share/tpp/*`, the three tpp completions, `libexec/termux-api*`, `libexec/termux-callback`, `etc/termux/termux.env`, `var/lib/tpp/*` | the app |
| `etc/tls/cert.pem`, `bin/sh` | the bootstrap |

The bootstrap itself is described in [Custom AArch64 bootstrap](aarch64-bootstrap.md).

## How it stays current

Nothing in the prefix needs a reinstall or `apt`. After a switch, nixpp's
daemon installs the generation's `native/nixpp`, `native/launcher` (after a
smoke test, alone and under the current launcher), `bootstrap/{busybox,nix}`
(`system.bootstrapTools`, the seed's static tools) and the
`native/prefix.json` files. A prefix file is replaced only if it is absent,
identical, or unchanged since nixpp last installed it (record:
`$PREFIX/var/lib/nixpp/prefix-install.json`); the bootstrap's first copy is
kept as `<file>.nixpp.bak`, and a file changed by hand is left alone and
logged. The daemon's log is `/run/nixpp-runtime/system-control.log` in the
guest. A prefix file in `system.nativePrefix` must work without bash: give
scripts a `#!/system/bin/sh` shebang.

`tpp --outer ARGS` in the guest runs the APK's native `tpp` (what `bin/tpp`
links to): the single tpp to update is the app's.

## Launcher updates

A generation ships the guest's seccomp launcher as `native/launcher`
(`system.nativeLauncher`); after a switch the daemon replaces
`runtime/launcher` with it. Every running guest process carries a seccomp
filter that exempts the launcher's syscall stub by address and survives
`execve`, so a new launcher is started under the old filter on every exec. Its
stub must therefore sit where the runtime's original launcher had it:
`system.launcherStub` per host (default `0x1000005690`), built with
`launcher.withStub`. For a newly enrolled host whose runtime differs, read the
address with `nm` on the runtime's launcher (`allow_start`) before shipping a
launcher.

The daemon installs a candidate only after it ran busybox on its own and when
exec'd under the current launcher; otherwise it logs "kept the current
launcher". A launcher with a moved stub kills every new process with SIGSYS
("invalid system call") while the daemon and existing sessions keep running.
