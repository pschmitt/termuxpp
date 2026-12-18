# TermuxPP build recipes. The APK recipes are thin wrappers around `nix build`,
# followed by signing with the private release key outside the Nix store.
#
# Extra nix flags go after the recipe name, e.g. build remotely:
#   just apk-release --builders "ssh://worker x86_64-linux" --max-jobs 0
# Builds without rbw (workers, CI-like tests): SIGN=0 just apk-release
# leaves the unsigned APKs in result-release/.

nix := "nix"
# Flags for every nix invocation.
nix_flags := "--accept-flake-config -L"
# 1 signs the APKs with the release key (needs an unlocked rbw, or the
# TPP_SIGNING_* overrides below); 0 leaves what nix built.
sign := env("SIGN", "1")
# The signed APKs go to out/debug/ and out/release/.
out_dir := "out"
# The release key (rbw entry "TermuxPP Android Release Signing Keystore"): keystore
# attachment, password = the entry's password, alias = its custom field key_alias.
rbw_entry := env("TPP_RBW_ENTRY", "c319a15d-29ec-4250-b88b-b524015dd415")
rbw_keystore := env("TPP_RBW_KEYSTORE", "termuxpp-release.p12")
# Overrides, to sign with other key material instead of rbw: a keystore file,
# a file holding its password, the key alias and the lineage (APK v3 rotation from the old key).
lineage := env("TPP_SIGNING_LINEAGE", "signing/termuxpp.lineage")

# List the recipes.
default:
    @just --list

# Build the universal debug APK, signed into out/debug/ (SIGN=0: result/termuxpp-debug.apk, repository debug key).
apk *ARGS:
    {{ nix }} build {{ nix_flags }} .#apk {{ ARGS }}
    @just _sign result/termuxpp-debug.apk {{ out_dir }}/debug

# Build the five release APKs, signed into out/release/ (SIGN=0: unsigned, in result-release/).
apk-release *ARGS:
    {{ nix }} build {{ nix_flags }} .#apk-release --out-link result-release {{ ARGS }}
    @just _sign "result-release/*.apk" {{ out_dir }}/release

# Print the store path of an unsigned APK build (debug or release) without linking it.
apk-path TYPE="release" *ARGS:
    @{{ nix }} build {{ nix_flags }} .#{{ if TYPE == "release" { "apk-release" } else { "apk" } }} --no-link --print-out-paths {{ ARGS }}

# Regenerate nix/deps.json (Gradle dependencies of both build types); run on a worker.
update-deps *ARGS:
    {{ nix }} run {{ nix_flags }} .#update-deps {{ ARGS }}

# Install the arm64 APK on the device SERIAL: the release build (TYPE=release) or the debug one.
install SERIAL TYPE="release":
    #!/usr/bin/env bash
    set -euo pipefail
    case "{{ TYPE }}" in
        release) apk="{{ out_dir }}/release/termux-app_apt-android-7-release_arm64-v8a.apk" ;;
        debug) apk="{{ out_dir }}/debug/termuxpp-debug.apk" ;;
        *) echo "TYPE must be release or debug" >&2; exit 2 ;;
    esac
    [[ -f "$apk" ]] || { echo "$apk missing: run 'just apk-release' (or 'just apk') first" >&2; exit 1; }
    adb -s "{{ SERIAL }}" install -r "$apk"

# Sign APKs (a glob of built ones) into DIR with scripts/sign-apks.sh.
[private]
_sign APKS DIR:
    #!/usr/bin/env bash
    set -euo pipefail
    if [[ "{{ sign }}" == 0 ]]; then
        echo "SIGN=0: leaving the APKs unsigned"
        exit 0
    fi
    [[ -x scripts/sign-apks.sh ]] || { echo "scripts/sign-apks.sh is missing" >&2; exit 1; }
    keystore="${TPP_SIGNING_KEYSTORE:-}"
    pass_file="${TPP_SIGNING_PASS_FILE:-}"
    alias="${TPP_SIGNING_ALIAS:-}"
    # 0700 scratch space for the key material, removed on every exit.
    umask 077
    work="$(mktemp -d "${XDG_RUNTIME_DIR:-${TMPDIR:-/tmp}}/tpp-signing.XXXXXX")"
    trap 'rm -rf "$work"' EXIT
    if [[ -z "$keystore" ]]; then
        if ! rbw unlocked >/dev/null 2>&1; then
            echo "rbw is locked: run 'rbw unlock', or SIGN=0 to skip signing, or set TPP_SIGNING_KEYSTORE, TPP_SIGNING_PASS_FILE and TPP_SIGNING_ALIAS" >&2
            exit 1
        fi
        keystore="$work/release.p12"
        pass_file="$work/pass"
        rbw attachment get "{{ rbw_entry }}" --attachment "{{ rbw_keystore }}" --output "$keystore"
        rbw get "{{ rbw_entry }}" > "$pass_file"
        alias="$(rbw get --field key_alias "{{ rbw_entry }}")"
    fi
    mkdir -p "{{ DIR }}"
    rm -f "{{ DIR }}"/*.apk
    # The glob is expanded here on purpose: one argument per APK.
    # shellcheck disable=SC2086
    scripts/sign-apks.sh --keystore "$keystore" --pass-file "$pass_file" --alias "$alias" \
        --lineage "{{ lineage }}" --out "{{ DIR }}" {{ APKS }}
