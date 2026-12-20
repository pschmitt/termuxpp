final: prev:
let
  flakeComma = prev.comma.overrideAttrs (old: {
    nativeBuildInputs = (old.nativeBuildInputs or [ ]) ++ [ final.makeWrapper ];
    postFixup = (old.postFixup or "") + ''
      for program in comma ,; do
        wrapProgram "$out/bin/$program" --unset NIX_PATH
      done
    '';
  });
in
{
  # A channel is not available in the managed guest. Keep comma on the
  # pinned flake registry even when other tools export a NIX_PATH entry.
  comma = flakeComma;
  # The guest cannot reliably allocate LuaJIT executable memory at startup.
  #
  # `self` must point at the overridden interpreter: luajit derives `pkgs`/`withPackages` (which
  # neovim's runtime Lua environment, and therefore the linked libluajit, come from) from its
  # `self` argument, which otherwise stays the stock JIT-enabled luajit.
  neovim-unwrapped =
    let
      luajitNoJit = prev.luajit.override {
        enableJIT = false;
        self = luajitNoJit;
      };
    in
    prev.neovim-unwrapped.override {
      luajit = luajitNoJit;
    };
  # Android denies the app the netlink dump behind psutil.net_if_addrs(), and openstacksdk calls it
  # (localhost_supports_ipv6) before every request: the openstack CLI failed with PermissionError.
  # Wrapping the function keeps working whatever its body looks like in a newer release; the grep
  # fails the build when it is gone, instead of silently not applying.
  pythonPackagesExtensions = prev.pythonPackagesExtensions ++ [
    (_pyFinal: pyPrev: {
      openstacksdk = pyPrev.openstacksdk.overridePythonAttrs (old: {
        postPatch = (old.postPatch or "") + ''
          grep -q '^def localhost_supports_ipv6' openstack/cloud/_utils.py
          cat >> openstack/cloud/_utils.py <<'PY'


          _termuxpp_localhost_supports_ipv6 = localhost_supports_ipv6


          def localhost_supports_ipv6():
              try:
                  return _termuxpp_localhost_supports_ipv6()
              except PermissionError:
                  return False
          PY
        '';
      });
    })
  ];
  iputils = prev.iputils.overrideAttrs (old: {
    mesonFlags = old.mesonFlags ++ [ "-DUSE_CAP=false" ];
  });
}
