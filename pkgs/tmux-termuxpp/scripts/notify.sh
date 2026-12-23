#!/bin/sh
# Report tmux windows to TermuxPP terminals as a private OSC sequence that the app reads and never draws.
# Other terminals ignore the unknown sequence.
#
# Usage: notify.sh report [SESSION_ID]   report a session's windows (every session's without an ID)
#                                        to the clients attached to it
#        notify.sh select CLIENT_TTY SESSION_ID
#        notify.sh mirror TOKEN         print the reports for the client that has this token, until the
#                                       terminal closes (for connections that drop the sequence, like mosh)
#        notify.sh forget CLIENT_TTY    drop the token of a client that has gone

osc() {
  printf '\033]7769;tmux-windows;3;%s\007' "$2" 2>/dev/null > "$1" || :
}

# The terminals that mirror the reports for the client on terminal $1. A client's token is in the option
# @termuxpp-client-TOKEN (its terminal), the mirror's terminal in @termuxpp-mirror-TOKEN.
mirrors() {
  tmux show-options -g 2>/dev/null | awk -v tty="$1" '
    index($1, "@termuxpp-client-") == 1 && $2 == tty { wanted[substr($1, 18)] = 1 }
    index($1, "@termuxpp-mirror-") == 1 { mirror[substr($1, 18)] = $2 }
    END { for (token in wanted) if (token in mirror) print mirror[token] }'
}

# The first line of a report, H: the host name (what tmux-harnessd reports as its host), the ID of the
# session's active pane and that pane's current directory, tab-separated. The app uses it to open files
# that the terminal shows.
context() {
  host=$(cat /etc/hostname 2>/dev/null) || host=
  [ -n "$host" ] || host=$(hostname 2>/dev/null)
  pane=$(tmux display-message -p -t "$1" '#{pane_id}' 2>/dev/null)
  path=$(tmux display-message -p -t "$1" '#{pane_current_path}' 2>/dev/null)
  case $pane in %[0-9]*) ;; *) return 0 ;; esac
  [ -n "$host" ] || return 0
  printf 'H\t%s\t%s\t%s\n' "$host" "$pane" "$path"
}

# One line per window: ID, index, active flag, the active pane's command, the agent state and prompt, and
# the name, tab-separated. The agent state is the most urgent state of the window's panes (the most recently
# entered one among equals), with that pane's last prompt; both are empty without an agent. A pane's state
# is the one tmux-harnessd wrote (@harness_state, @harness_since, @harness_prompt), or, on a host without
# the daemon (or for a pane it does not know), the one tmux-agentbar wrote (@agb_state, @agb_prompt).
windows() {
  {
    tmux list-panes -s -t "$1" -F \
      'P	#{window_id}	#{?@harness_state,#{@harness_state},#{@agb_state}}	#{?@harness_state,#{?@harness_since,#{@harness_since},0},0}	#{?@harness_state,#{@harness_prompt},#{@agb_prompt}}'
    tmux list-windows -t "$1" -F \
      'W	#{window_id}	#{window_index}	#{window_active}	#{pane_current_command}	#{window_name}'
  } 2>/dev/null | awk -F '\t' '
    BEGIN {
      OFS = "\t"
      rank["idle"] = 1; rank["working"] = 2; rank["done"] = 3; rank["error"] = 4; rank["waiting"] = 5
    }
    $1 == "P" {
      prompt = $5
      for (i = 6; i <= NF; i++) prompt = prompt " " $i
      if (($3 in rank) && (rank[$3] > best[$2] + 0 || (rank[$3] == best[$2] + 0 && $4 + 0 > since[$2] + 0))) {
        best[$2] = rank[$3]; state[$2] = $3; since[$2] = $4; text[$2] = prompt
      }
      next
    }
    $1 == "W" {
      name = $6
      for (i = 7; i <= NF; i++) name = name " " $i
      print $2, $3, $4, $5, state[$2], text[$2], name
    }'
}

report_session() {
  payload=$({ context "$1"; windows "$1"; } | base64 | tr -d '\n')
  [ -n "$payload" ] || return 0
  tmux list-clients -t "$1" -F '#{client_tty}' 2>/dev/null | while IFS= read -r tty
  do
    [ -n "$tty" ] || continue
    osc "$tty" "$payload"
    mirrors "$tty" | while IFS= read -r mirror
    do
      osc "$mirror" "$payload"
    done
  done
}

mirror() {
  case $1 in '' | *[!A-Za-z0-9]*) echo "Invalid token" >&2; exit 2 ;; esac
  own=$(tty) || { echo "mirror needs a terminal" >&2; exit 2; }
  # A newer mirror of the same token may have taken over already.
  trap '[ "$(tmux show-options -gqv "@termuxpp-mirror-$1" 2>/dev/null)" != "$own" ] ||
    tmux set-option -guq "@termuxpp-mirror-$1"' EXIT
  trap 'exit 0' HUP INT TERM
  reported=
  while :
  do
    # Again after the tmux server was restarted, and once the client is there.
    if [ "$(tmux show-options -gqv "@termuxpp-mirror-$1" 2>/dev/null)" != "$own" ]
    then
      [ -z "$reported" ] || exit 0
      tmux set-option -g "@termuxpp-mirror-$1" "$own" 2>/dev/null || :
    fi
    client=$(tmux show-options -gqv "@termuxpp-client-$1" 2>/dev/null)
    if [ -n "$client" ] && [ -z "$reported" ]
    then
      session=$(tmux list-clients -F '#{client_tty} #{session_id}' 2>/dev/null |
        awk -v tty="$client" '$1 == tty { print $2; exit }')
      [ -z "$session" ] || { report_session "$session"; reported=1; }
    fi
    if [ -n "$reported" ]; then sleep 60 & else sleep 1 & fi
    wait $!
  done
}

case ${1:-} in
  select)
    option="@termuxpp-window-${2:?missing tmux client tty}"
    window=$(tmux show-options -gqv "$option")
    tmux set-option -guq "$option"
    case $window in
      '')
        # The select key without digits asks for a new window.
        tmux new-window -t "${3:?missing tmux session ID}:"
        exit
        ;;
      *[!0-9]*) exit 0 ;;
    esac
    # The after-select-window hook reports the resulting state.
    tmux select-window -t "${3:?missing tmux session ID}:@$window"
    ;;
  report)
    if [ -n "${2:-}" ]
    then
      report_session "$2"
    else
      tmux list-sessions -F '#{session_id}' 2>/dev/null | while IFS= read -r session
      do
        report_session "$session"
      done
    fi
    ;;
  mirror) mirror "${2:-}" ;;
  forget)
    tmux show-options -g | awk -v tty="${2:?missing tmux client tty}" \
      'index($1, "@termuxpp-client-") == 1 && $2 == tty { print $1 }' | while IFS= read -r option
    do
      tmux set-option -guq "$option"
    done
    ;;
  *)
    echo "Usage: $0 report [SESSION_ID] | select CLIENT_TTY SESSION_ID | mirror TOKEN | forget CLIENT_TTY" >&2
    exit 2
    ;;
esac
