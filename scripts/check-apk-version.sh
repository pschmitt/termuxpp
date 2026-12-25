#!/usr/bin/env bash
# Fails unless every APK carries the versionCode of the checked-out commit (version-code.sh), as read
# from the built file with aapt2.

set -euo pipefail

usage() {
  echo "Usage: $(basename "$0") APK..."
}

find_aapt2() {
  local -a candidates
  mapfile -t candidates < <(printf '%s\n' "${ANDROID_HOME:?}"/build-tools/*/aapt2 | sort -V)
  echo "${candidates[-1]}"
}

# A tag on a commit that is behind the published "latest" build is no update for those who have it.
warn_if_behind_latest() {
  [[ "${GITHUB_REF_TYPE:-}" == tag ]] || return 0

  local behind
  behind="$(git rev-list --count HEAD..refs/tags/latest 2>/dev/null || echo 0)"
  if (( behind > 0 ))
  then
    echo "::warning::This tag is $behind commits behind the latest build, which has a higher versionCode" >&2
  fi
}

main() {
  if [[ $# -lt 1 ]]
  then
    usage >&2
    return 2
  fi

  local want aapt2
  want="$("$(dirname "${BASH_SOURCE[0]}")/version-code.sh")"
  aapt2="$(find_aapt2)"

  local apk badging code rc=0
  for apk in "$@"
  do
    badging="$("$aapt2" dump badging "$apk" | sed -n '/^package:/p')"
    code="$(sed -n "s/.* versionCode='\([^']*\)'.*/\1/p" <<< "$badging")"

    if [[ "$code" != "$want" ]]
    then
      echo "::error::$apk: expected versionCode $want, got ${code:-none}" >&2
      rc=1
    else
      echo "$apk: versionCode $code"
    fi
  done

  warn_if_behind_latest
  return "$rc"
}

main "$@"
