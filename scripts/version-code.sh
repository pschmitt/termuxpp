#!/usr/bin/env bash
# Prints the Android versionCode of the checked-out commit: the number of commits up to it.
# The only place with this formula: the app's build script calls it, so builds of main, tagged
# releases share it. A later commit always installs over an earlier one, F-Droid offers it, and
# building a commit again gives the same code. main must never be rewritten to fewer commits.

set -euo pipefail

BASE=0
# The code every build had before it was counted; nothing may be published with it again.
OLD_CODE=1001

usage() {
  echo "Usage: $(basename "$0")"
}

main() {
  if [[ $# -ne 0 ]]
  then
    usage >&2
    return 2
  fi

  cd "$(dirname "${BASH_SOURCE[0]}")"

  # A shallow clone counts only the commits it has.
  if [[ "$(git rev-parse --is-shallow-repository)" != false ]]
  then
    echo "The versionCode needs the full git history (actions/checkout: fetch-depth: 0)" >&2
    return 1
  fi

  local code
  code=$((BASE + $(git rev-list --count HEAD)))

  # 2100000000 is the highest code Android stores accept.
  if (( code <= OLD_CODE || code > 2100000000 ))
  then
    echo "versionCode $code is out of range ($((OLD_CODE + 1)) to 2100000000)" >&2
    return 1
  fi

  echo "$code"
}

main "$@"
