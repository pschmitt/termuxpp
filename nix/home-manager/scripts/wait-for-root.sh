# Inlined into native boot scripts (Android's /system/bin/sh): find the
# device's root su and check that it works. On a device where root comes late
# after boot (an exploit run by another boot script; boot scripts start in
# parallel), wait up to WAIT_FOR_ROOT_SECONDS for it (nixpp.boot.rootWait,
# default 0: no wait).

# Root frameworks put su in different places (as for the guest's su): Magisk
# mounts it into /debug_ramdisk, /sbin or a bin directory such as /product/bin,
# which the native PATH lacks; KernelSU and APatch hook /system/bin/su in the
# kernel without a file, so the fallback lets PATH resolve it.
su() {
  for candidate in /debug_ramdisk/su /sbin/su /product/bin/su /system/bin/su /system/xbin/su
  do
    [ -e "$candidate" ] && { "$candidate" "$@"; return; }
  done
  command su "$@"
}

wait_for_root() {
  waited=0
  while [ "$(su -c 'id -u' 2>/dev/null)" != 0 ]
  do
    if [ "$waited" -ge "${WAIT_FOR_ROOT_SECONDS:-0}" ]
    then
      if [ "$waited" -eq 0 ]
      then
        echo "No root: su did not answer." >&2
      else
        echo "No root after ${waited}s." >&2
      fi
      return 1
    fi
    sleep 10
    waited=$((waited + 10))
  done
  [ "$waited" -eq 0 ] || echo "Root after ${waited}s."
}
