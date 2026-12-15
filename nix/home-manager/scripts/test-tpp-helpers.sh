#!/usr/bin/env bash
set -euo pipefail

root=$(cd -- "$(dirname -- "$0")" && pwd)
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
export NIXPP_RUNTIME=$tmp TPP_PERMISSIONS_WAIT=0
mkdir -p "$tmp/bin"
printf '#!/usr/bin/env bash\nexit 0\n' > "$tmp/bin/tpp-am"
chmod +x "$tmp/bin/tpp-am"
export PATH="$tmp/bin:$PATH"
printf '{"phase":"UP_TO_DATE","installed":"abc","updated":%s}\n' "$(date +%s)" > "$tmp/update-status.json"
printf '{"updated":%s,"shizuku":"READY","runtime":{"android.permission.CAMERA":true},"special":{}}\n' "$(date +%s)" > "$tmp/permissions.json"

bash "$root/self-update.sh" status --json | jq -e '.phase == "UP_TO_DATE"' >/dev/null
bash "$root/self-update.sh" status | grep -q 'installed: abc'
bash "$root/self-update.sh" __complete sta | grep -qx status
bash "$root/setup-permissions.sh" status --no-root --no-shizuku --json | jq -e '.permissions[0].name == "CAMERA" and .permissions[0].state == "granted"' >/dev/null
bash "$root/setup-permissions.sh" __complete gr | grep -qx grant
bash "$root/self-update.sh" cancel --json | jq -e '.command == "cancel" and .exitCode == 0' >/dev/null
bash "$root/setup-permissions.sh" grant CAMERA --no-root --no-shizuku --json | jq -e '.command == "grant" and .exitCode == 0' >/dev/null
status=0
bash "$root/setup-permissions.sh" grant 2>"$tmp/grant-error" || status=$?
[[ $status == 2 ]]
grep -q -- '--all' "$tmp/grant-error"
status=0
bash "$root/app.sh" restart 2>"$tmp/restart-error" || status=$?
[[ $status == 2 ]]
grep -q -- '--yes' "$tmp/restart-error"
bash "$root/app.sh" restart --help | grep -q '^Usage: tpp app restart --yes$'
# A fake root su: answers the state query, records the grant commands and
# reflects them in the next state query.
cat > "$tmp/bin/su" <<'EOF_SU'
#!/usr/bin/env bash
[[ $1 == -c ]] || exit 1
case $2 in
  'id -u') echo 0 ;;
  *@@package*)
    listener=
    op=default
    [[ ! -e $NIXPP_RUNTIME/granted-listener ]] || listener='dev.pschmitt.termux/dev.pschmitt.termux.api.apis.NotificationListAPI$NotificationService'
    [[ ! -e $NIXPP_RUNTIME/granted-overlay ]] || op=allow
    printf '@@package\n  requested permissions:\n    android.permission.SYSTEM_ALERT_WINDOW\n  install permissions:\n@@idle\n'
    printf '@@op SYSTEM_ALERT_WINDOW\nSYSTEM_ALERT_WINDOW: %s\n@@listeners\n%s\n@@sdk\n30\n@@phantom\nnull\n' "$op" "$listener"
    ;;
  *)
    printf '%s\n' "$2" >> "$NIXPP_RUNTIME/su-commands"
    if [[ -e $NIXPP_RUNTIME/su-fail ]]
    then
      echo 'failed notification-access'
    elif [[ $2 == *allow_listener* ]]
    then
      touch "$NIXPP_RUNTIME/granted-listener"
    fi
    [[ $2 != *SYSTEM_ALERT_WINDOW* ]] || touch "$NIXPP_RUNTIME/granted-overlay"
    ;;
esac
EOF_SU
chmod +x "$tmp/bin/su"
bash "$root/setup-permissions.sh" grant notification-access overlay --no-shizuku 2>"$tmp/root-grant" >"$tmp/root-grant-out"
grep -q 'Granting via root' "$tmp/root-grant"
grep -q 'Granted via Root' "$tmp/root-grant-out"
grep -q "cmd notification allow_listener 'dev.pschmitt.termux/dev.pschmitt.termux.api.apis.NotificationListAPI\$NotificationService' 0" "$tmp/su-commands"
grep -q 'appops set --user 0 dev.pschmitt.termux SYSTEM_ALERT_WINDOW allow' "$tmp/su-commands"
# --no-root skips su: the app path asks Android (the fake tpp-am succeeds).
bash "$root/setup-permissions.sh" grant CAMERA --no-root --no-shizuku >"$tmp/app-grant" 2>&1
grep -q 'No root or Shizuku' "$tmp/app-grant"
# A failing backend falls back to Android's settings page (the fake tpp-am logs it).
cat > "$tmp/bin/tpp-am" <<'EOF_AM'
#!/usr/bin/env bash
printf '%s\n' "$*" >> "$NIXPP_RUNTIME/am-calls"
EOF_AM
rm -f "$tmp/granted-overlay" "$tmp/granted-listener"
touch "$tmp/su-fail"
bash "$root/setup-permissions.sh" grant notification-access --no-shizuku >"$tmp/fb-out" 2>"$tmp/fb-err" </dev/null || true
grep -q 'Opening the Android settings instead' "$tmp/fb-err"
grep -q 'start --user 0 -a android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS' "$tmp/am-calls"
rm -f "$tmp/bin/su"
printf 'tpp helper tests passed\n'

# vim: set ft=sh et ts=2 sw=2 :
