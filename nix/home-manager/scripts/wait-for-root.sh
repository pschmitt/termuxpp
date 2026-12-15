# Inlined into native boot scripts (Android's /system/bin/sh): wait until
# `su` works. Root can come late after boot, from an exploit run by another
# boot script (boot scripts start in parallel). Gives up after
# WAIT_FOR_ROOT_SECONDS (default 600).
wait_for_root() {
  waited=0
  while [ "$(su -c 'id -u' 2>/dev/null)" != 0 ]
  do
    if [ "$waited" -ge "${WAIT_FOR_ROOT_SECONDS:-600}" ]
    then
      echo "No root after ${waited}s." >&2
      return 1
    fi
    sleep 10
    waited=$((waited + 10))
  done
  [ "$waited" -eq 0 ] || echo "Root after ${waited}s."
}
