{
  fenix,
  lib,
  makeRustPlatform,
}:
let
  toolchain = fenix.combine [
    fenix.minimal.cargo
    fenix.minimal.rustc
    fenix.targets.wasm32-wasip1.latest.rust-std
  ];
  rustPlatform = makeRustPlatform {
    cargo = toolchain;
    rustc = toolchain;
  };
  target = "wasm32-wasip1";
in
rustPlatform.buildRustPackage {
  pname = "zellij-termuxpp";
  version = (lib.importTOML ./Cargo.toml).package.version;
  src = lib.fileset.toSource {
    root = ./.;
    fileset = lib.fileset.unions [
      ./Cargo.toml
      ./Cargo.lock
      ./src
    ];
  };
  cargoLock.lockFile = ./Cargo.lock;

  # Build scripts run on the host. The plugin itself runs in Zellij's WASI host.
  buildPhase = ''
    runHook preBuild
    cargo build --offline --locked --release --target ${target}
    runHook postBuild
  '';
  doCheck = false;
  installPhase = ''
    runHook preInstall
    install -Dm644 target/${target}/release/zellij-termuxpp.wasm "$out/share/zellij/plugins/zellij-termuxpp.wasm"
    runHook postInstall
  '';

  meta = {
    description = "Zellij tab controls for the TermuxPP Android terminal";
    license = lib.licenses.gpl3Only;
    platforms = [
      "aarch64-linux"
      "x86_64-linux"
    ];
  };
}
