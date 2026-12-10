# Timers

TermuxPP runs commands on a schedule without Tasker, cron or a daemon in the shell: it reads
`NAME.timer` files, arms an Android alarm (or job) for each, wakes the device when one is due and
runs its command in the background. Use it for periodic syncs, cleanups or reminders.

## Where timers live

- `~/.config/termuxpp/timers/NAME.timer`
- `~/.config/termuxpp/cron/NAME.timer` (an alias; for a name in both, `timers/` wins)

With the Nix guest ready, the guest's home comes first and its timers run in the guest (through
`nixpp login`); timers in the native home run with the native shell. Links into `/nix/store` work,
so Home Manager can install timers with `xdg.configFile`.

A file (or its directory) that the group or others may write is refused, like a file that is not
valid. The app notices new, changed and removed files while it runs; otherwise run
`tpp timers reload`.

## The file

INI syntax, in the spirit of a systemd timer and its service. Keys and section names ignore case,
`#` and `;` start comments, and a line ending in `\` continues on the next one.

```ini
[Timer]
Description=Pull the notes
Schedule=every 30m
Persistent=true

[Conditions]
Network=unmetered

[Exec]
Command=git -C ~/notes pull --rebase
Timeout=5m
```

### [Timer]

| Key | Default | Meaning |
| --- | --- | --- |
| `Schedule=` | | When it runs: any of the syntaxes below, told apart by their form. |
| `Cron=`, `OnCalendar=`, `Every=` | | The same, in one syntax only. A timer has exactly one of the four keys. |
| `Persistent=` | `false` | Make up for times missed while the phone was off or the app was not running: run once as soon as possible, however many were missed. Without it, a run that is less than 10 minutes late (a delayed alarm, an app restart) still happens; older ones are skipped. |
| `Exact=` | `true` | `true`: an exact alarm that wakes the device even in Doze. `false`: Android may batch it with other alarms, which saves battery. |
| `Enabled=` | `true` | `false` keeps the file but never runs it on its own; `tpp timers run` still does. |
| `Description=` | | Free text. |

### Schedules

- **cron**: five fields, minute (0-59), hour (0-23), day of month (1-31), month (1-12 or
  `jan`-`dec`), day of week (0-7 or `sun`-`sat`, 0 and 7 are Sunday). Each is `*`, a value, a
  range `1-5`, a list `1,15`, or a step `*/15` or `10-50/10`. As in cron, if both day fields are
  restricted, a day matching either runs. Macros: `@hourly`, `@daily` (`@midnight`), `@weekly`,
  `@monthly`, `@yearly` (`@annually`). `@reboot` is not supported.
- **every**: `every DURATION` after the previous run, like `every 15m`, `every 1h30m`,
  `every 2 hours`, `every 1d`; at least a minute. A first run comes one interval after the timer
  was first seen. An interval that passed while the phone was off runs as soon as possible,
  whatever `Persistent=` says.
- **OnCalendar** (a subset of systemd's): `[WEEKDAYS] [[YEAR-]MONTH-DAY] [HOUR:MINUTE[:SECOND]]`,
  for example `Mon..Fri 08:30`, `Sat,Sun 10:00`, `*-*-01 04:00`, `12-24 18:00`, `*:0/15`
  (every quarter hour), `2027-06-01 09:00`. Numbers are `*`, a value, a list `1,15`, a range
  `1..5` or a repetition `0/15`; a missing time is midnight, missing seconds are 0. The shorthands
  `minutely`, `hourly`, `daily`, `weekly`, `monthly`, `quarterly`, `semiannually` and `yearly`
  work. Time zones, `~` (last days of the month) and other extensions are not supported.

Times are in Android's time zone, which can differ from the shell's (the Nix guest often runs in
UTC: check `tpp timers`, which shows the next run in Android's time). On the day the clocks go
forward a time that does not exist is skipped; on the day they go back a repeated time runs once.
A timer runs at most about once a minute, and Android delivers exact alarms in Doze at most every
few minutes per app.

### [Conditions]

All optional. With any of them the timer becomes a JobScheduler job: from its due time on,
Android runs it once the conditions hold (possibly much later), so it must not run more often
than every 15 minutes.

| Key | Values |
| --- | --- |
| `Network=` | `any`, `unmetered` (Wi-Fi and the like), `not-roaming`, `cellular` |
| `Charging=` | `true` or `false` |
| `BatteryNotLow=` | `true` or `false` |
| `StorageNotLow=` | `true` or `false` |
| `Idle=` | `true`: only while the device is not in use |

### [Exec]

| Key | Default | Meaning |
| --- | --- | --- |
| `Command=` | | The command, run with `sh -c` in the home directory. Required. |
| `Timeout=` | `10m` | Stop it after this long (up to `24h`); it then exits with 124. |
| `Overlap=` | `skip` | `skip`: a run that is due while the previous one is still going is skipped. `parallel`: it runs anyway. |
| `WakeLock=` | `true` | Keep the device awake until the command ends (or the timeout passes). |
| `Environment=` | | `NAME=VALUE`, may repeat. |

The command also gets:

| Variable | Value |
| --- | --- |
| `TPP_TIMER_NAME` | The timer's name |
| `TPP_TIMER_FILE` | Its file, relative to the home |
| `TPP_TIMER_TRIGGER` | `schedule`, `catch-up` (a missed time made up for) or `manual` |
| `TPP_TIMER_SCHEDULED` | The time it was due, like `2026-12-11T03:00+01:00` |
| `TPP_TIMER_LAST_EXIT` | The exit status of the previous run, empty before the first |

## Running and checking timers

```sh
tpp timers                # list them: schedule, next run, how the last run went
tpp timers --json         # the same with all details
tpp timers run NAME       # run one now (the schedule stays as it is)
tpp timers log NAME       # the output of its last runs (-n LINES, default 50)
tpp timers reload         # read the files again and rearm everything
```

The app keeps the state (last and next runs) and the output of each timer's recent runs (up to
256 KiB) in its private data directory, not in the home. Invalid files show up in
`tpp timers list` with the line and the reason.

Alarms and jobs are rearmed when the app starts, after a reboot or an app update, when the clock or
the time zone changes, and after every run. Android removes an app's alarms when it is force
stopped; they come back the next time the app starts.

## Examples

A nightly cleanup of the Nix store, made up for in the morning if the phone was off:

```ini
[Timer]
Schedule=Mon..Sun 03:30
Persistent=true

[Conditions]
Charging=true

[Exec]
Command=nixpp gc
Timeout=1h
```

A reminder at 9:00 on weekdays:

```ini
[Timer]
Cron=0 9 * * 1-5

[Exec]
Command=tpp notification send --title "Standup" --content "In 15 minutes"
```
