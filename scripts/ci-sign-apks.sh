#!/usr/bin/env bash
# CI: sign every APK in a directory, in place, with the rotated release key (see sign-apks.sh).
#
# Usage: ci-sign-apks.sh DIR
# Environment (GitHub Actions secrets; all required, there is no fallback to the test key):
#   TERMUXPP_RELEASE_KEYSTORE_B64       base64 of the PKCS12 keystore
#   TERMUXPP_RELEASE_KEYSTORE_PASSWORD  store and key password
#   TERMUXPP_RELEASE_KEY_ALIAS          key alias
# The key material is written to 0600 files in a 0700 directory below RUNNER_TEMP and removed on exit.

set -Eeuo pipefail

# SHA-256 of the new signing certificate: the v3.1 signer of every published APK must be this one.
EXPECTED_SHA256="318e83efde162e677d06bcc747e2d430b40091d60f03e6ec6711dc08118e983e"

work=""

main() {
  local dir=${1:?Usage: ci-sign-apks.sh DIR}
  local var
  for var in TERMUXPP_RELEASE_KEYSTORE_B64 TERMUXPP_RELEASE_KEYSTORE_PASSWORD TERMUXPP_RELEASE_KEY_ALIAS
  do
    if [[ -z ${!var:-} ]]
    then
      echo "::error::$var is not set: refusing to publish APKs without the release signing key" >&2
      return 1
    fi
  done

  local repo apks
  repo="$(cd "$(dirname "$0")/.." && pwd)"
  shopt -s nullglob
  apks=("$dir"/*.apk)
  shopt -u nullglob
  [[ ${#apks[@]} -gt 0 ]] || { echo "No APKs in $dir" >&2; return 1; }

  umask 077
  work="$(mktemp -d "${RUNNER_TEMP:-${TMPDIR:-/tmp}}/signing.XXXXXX")"
  trap 'rm -rf "$work"' EXIT
  printf '%s' "$TERMUXPP_RELEASE_KEYSTORE_B64" | base64 -d > "$work/release.p12"
  printf '%s' "$TERMUXPP_RELEASE_KEYSTORE_PASSWORD" > "$work/pass"

  local signer
  signer="${APKSIGNER:-${ANDROID_HOME:?ANDROID_HOME is not set}/build-tools/36.0.0/apksigner}"
  APKSIGNER="$signer" "$repo/scripts/sign-apks.sh" \
    --keystore "$work/release.p12" --pass-file "$work/pass" \
    --alias "$TERMUXPP_RELEASE_KEY_ALIAS" --lineage "$repo/signing/termuxpp.lineage" \
    --expect-sha256 "$EXPECTED_SHA256" --out "$work/signed" "${apks[@]}"
  mv -f "$work"/signed/*.apk "$dir/"
}

main "$@"
