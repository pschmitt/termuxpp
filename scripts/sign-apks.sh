#!/usr/bin/env bash
# Sign TermuxPP APKs with the rotated release key (APK Signature Scheme v3 key rotation).
#
# Every APK is signed with the old signer (the repository's public test key,
# app/testkey_untrusted.jks) as the v1/v2/v3.0 signer and with the new key as the next
# signer through the lineage, which becomes the v3.1 signer for Android 13 (API 33) and
# newer. Older releases keep seeing the old certificate, newer ones the new one, and an
# installed app signed with the old key updates in place (see docs/en/signing.md).
#
# Usage: sign-apks.sh --keystore FILE --pass-file FILE --alias ALIAS --lineage FILE
#                     --out DIR [--rotation-min-sdk N] [--expect-sha256 HEX] APK...
#
# --pass-file holds the store and key password of the new keystore (the same one).
# --expect-sha256 pins the new certificate digest (default: the newest one of the lineage).
# The signed APKs get the same file names in DIR. The APKSIGNER environment variable
# names the apksigner to use (default: apksigner on PATH, else the newest build-tools).
# Passwords are only passed as file:, never on the command line or printed.

set -Eeuo pipefail

# Scratch directory (0700) for the old key's password file; removed on every exit.
work=""

# The old signer is upstream Termux's public test key; its password is public as well.
OLD_KEYSTORE_REL="app/testkey_untrusted.jks"
OLD_ALIAS="alias"
OLD_PASSWORD="xrj45yWGLbsO7W0v"

# Rotation only applies to Android 13 (API 33) and newer: v3.1 signing blocks.
DEFAULT_ROTATION_MIN_SDK=33

usage() {
  cat >&2 <<EOF
Usage: ${0##*/} --keystore FILE --pass-file FILE --alias ALIAS --lineage FILE --out DIR
                [--rotation-min-sdk N] [--expect-sha256 HEX] APK...
EOF
}

die() {
  echo "${0##*/}: $*" >&2
  exit 1
}

find_apksigner() {
  if [[ -n ${APKSIGNER:-} ]]
  then
    echo "$APKSIGNER"
    return
  fi
  if command -v apksigner >/dev/null 2>&1
  then
    command -v apksigner
    return
  fi
  local sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
  local candidate
  if [[ -n $sdk ]]
  then
    candidate="$(find "$sdk/build-tools" -maxdepth 2 -name apksigner 2>/dev/null | sort -V | tail -n 1)"
    if [[ -n $candidate ]]
    then
      echo "$candidate"
      return
    fi
  fi
  die "apksigner not found (set APKSIGNER, or ANDROID_HOME with build-tools)"
}

# SHA-256 digest of the v3.1 signer of an APK, from `apksigner verify -v --print-certs` output.
v31_signer_digest() {
  local report=$1
  # Without a v3.1 block (or with it unverified) there is nothing to print.
  grep -q '^Verified using v3\.1 scheme.*: true$' <<<"$report" || return 1
  # The rotated signer has the highest minSdkVersion of the signers listed. The line reads
  # "Signer (minSdkVersion=33, ...) certificate SHA-256 digest: ..." (apksigner 36 and older) or
  # "V3.1 Signer: (minSdkVersion=33, ...) certificate SHA-256 digest: ..." (apksigner 37).
  sed -En 's/^(V[0-9.]+ )?Signer:? \(minSdkVersion=([0-9]+)[^)]*\) certificate SHA-256 digest: ([0-9a-f]+)$/\2 \3/p' <<<"$report" |
    sort -n | tail -n 1 | cut -d ' ' -f 2
}

main() {
  local keystore="" pass_file="" alias="" lineage="" out=""
  local rotation_min_sdk=$DEFAULT_ROTATION_MIN_SDK expect=""
  local apks=()

  while [[ $# -gt 0 ]]
  do
    case $1 in
      --keystore) keystore=${2:?}; shift 2 ;;
      --pass-file) pass_file=${2:?}; shift 2 ;;
      --alias) alias=${2:?}; shift 2 ;;
      --lineage) lineage=${2:?}; shift 2 ;;
      --out) out=${2:?}; shift 2 ;;
      --rotation-min-sdk) rotation_min_sdk=${2:?}; shift 2 ;;
      --expect-sha256) expect=${2:?}; shift 2 ;;
      -h|--help) usage; return 0 ;;
      --) shift; apks+=("$@"); break ;;
      -*) usage; die "unknown option: $1" ;;
      *) apks+=("$1"); shift ;;
    esac
  done

  if [[ -z $keystore || -z $pass_file || -z $alias || -z $lineage || -z $out || ${#apks[@]} -eq 0 ]]
  then
    usage
    return 2
  fi
  [[ -f $keystore ]] || die "keystore not found: $keystore"
  [[ -s $pass_file ]] || die "password file missing or empty: $pass_file"
  [[ -f $lineage ]] || die "lineage not found: $lineage"
  expect=${expect,,}

  local apksigner repo
  apksigner="$(find_apksigner)"
  repo="$(cd "$(dirname "$0")/.." && pwd)"
  [[ -f $repo/$OLD_KEYSTORE_REL ]] || die "old keystore not found: $repo/$OLD_KEYSTORE_REL"

  umask 077
  work="$(mktemp -d "${TMPDIR:-/tmp}/sign-apks.XXXXXX")"
  trap 'rm -rf "$work"' EXIT
  printf '%s' "$OLD_PASSWORD" > "$work/old-pass"

  # The new certificate is the newest one of the lineage unless pinned.
  if [[ -z $expect ]]
  then
    expect="$("$apksigner" lineage --in "$lineage" --print-certs |
      sed -n 's/^.*certificate SHA-256 digest: \([0-9a-f]*\)$/\1/p' | tail -n 1)"
    [[ -n $expect ]] || die "cannot read the newest certificate of $lineage"
  fi

  mkdir -p "$out"
  local apk name signed report digest
  for apk in "${apks[@]}"
  do
    [[ -f $apk ]] || die "APK not found: $apk"
    name="$(basename "$apk")"
    signed="$out/$name"
    [[ "$(realpath "$apk")" != "$(realpath -m "$signed")" ]] || die "--out must not be the directory of $apk"

    # apksigner aligns the archive itself (4 byte, 16 KiB for native libraries): no zipalign.
    # v4 stays off: nothing here installs incrementally.
    # apksigner warns once per unsigned META-INF entry (hundreds); keep the log for failures only.
    "$apksigner" sign \
      --ks "$repo/$OLD_KEYSTORE_REL" --ks-key-alias "$OLD_ALIAS" --ks-pass "file:$work/old-pass" \
      --next-signer \
      --ks "$keystore" --ks-type PKCS12 --ks-key-alias "$alias" --ks-pass "file:$pass_file" \
      --lineage "$lineage" \
      --rotation-min-sdk-version "$rotation_min_sdk" \
      --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
      --v4-signing-enabled false \
      --out "$signed" "$apk" 2> "$work/log" || { cat "$work/log" >&2; die "$name: signing failed"; }
    rm -f "$signed.idsig"

    report="$("$apksigner" verify -v --print-certs "$signed" 2> "$work/log")" ||
      { cat "$work/log" >&2; die "$name: verification failed"; }
    digest="$(v31_signer_digest "$report")" || { rm -f "$signed"; die "$name: no verified v3.1 signing block"; }
    [[ $digest == "$expect" ]] || { rm -f "$signed"; die "$name: v3.1 signer is $digest, expected $expect"; }
    echo "signed $name (v3.1 signer $digest)"
  done
}

main "$@"
