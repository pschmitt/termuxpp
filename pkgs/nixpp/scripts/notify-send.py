"""Send desktop-style notifications through TermuxPP's Android notification API."""

import argparse
import json
import os
from pathlib import Path
import secrets
import shlex
import shutil
import subprocess
import sys
import tempfile

PRIORITIES = {"low": "low", "normal": "default", "critical": "high"}
ICONS = {
    "dialog-error": "error",
    "dialog-information": "info",
    "dialog-warning": "warning",
    "dialog-question": "help",
    # kitty's well-known icon names (OSC 99), as TermuxPP's terminal notifications map them.
    "warn": "warning",
    "question": "help",
    "help": "help_outline",
    "file-manager": "folder",
    "system-monitor": "memory",
    "text-editor": "edit",
}
# Android notifications show at most three buttons.
MAX_ACTIONS = 3


def action_command(fifo, text):
    """The guest shell command a button runs: hand TEXT to the waiting notify-send, if it still waits.

    TEXT is "A" and an action name, "C" for the dismissal or "T" for a tap without a default action.
    """
    return f"[ -p {shlex.quote(fifo)} ] && printf '%s\\n' {shlex.quote(text)} > {shlex.quote(fifo)}"


def wait_for(fifo):
    """Wait for the first line a button, a tap or the dismissal writes to FIFO."""
    with open(fifo, encoding="utf-8") as reader:
        return reader.readline().rstrip("\n")


def main():
    parser = argparse.ArgumentParser(description="Show an Android notification.", add_help=False)
    parser.add_argument("-a", "--app-name")
    parser.add_argument("-u", "--urgency", choices=PRIORITIES, default="normal")
    parser.add_argument("-t", "--expire-time", type=int, default=-1, metavar="MS")
    parser.add_argument("-i", "--icon", metavar="NAME_OR_IMAGE")
    parser.add_argument("-c", "--category")
    parser.add_argument("-h", "--hint", action="append", default=[], metavar="TYPE:NAME:VALUE")
    parser.add_argument("-p", "--print-id", action="store_true")
    parser.add_argument("-r", "--replace-id", type=int, metavar="ID")
    parser.add_argument("-e", "--transient", action="store_true")
    parser.add_argument("-A", "--action", action="append", default=[], metavar="[NAME=]TEXT")
    parser.add_argument("-w", "--wait", action="store_true")
    parser.add_argument("--help", "-?", action="help")
    parser.add_argument("-v", "--version", action="version", version="TermuxPP notify-send 1")
    parser.add_argument("summary")
    parser.add_argument("body", nargs="?", default="")
    args = parser.parse_args()

    if not -1 <= args.expire_time <= (2**31 - 1):
        parser.error("expire time must be -1, 0, or a positive number of milliseconds")
    if args.replace_id is not None and not 0 <= args.replace_id < 2**32:
        parser.error("replacement ID must be a non-negative 32-bit integer")

    defaults = json.loads(os.environ["TERMUXPP_NOTIFY_TIMEOUTS"])
    timeout = 0
    if args.urgency != "critical":
        timeout = defaults[args.urgency] if args.expire_time == -1 else args.expire_time
        if args.transient and args.expire_time == -1 and timeout == 0:
            timeout = 7000
    notification_id = args.replace_id or (1 + secrets.randbelow(2**31 - 1))
    command = [
        os.environ["TERMUXPP_NOTIFICATION_API"], "Notification",
        "--es", "id", str(notification_id),
        "--es", "title", args.summary,
        "--es", "priority", PRIORITIES[args.urgency],
        "--es", "desktop-urgency", args.urgency,
        "--el", "timeout-ms", str(timeout),
    ]
    if args.app_name:
        command += ["--es", "app-name", args.app_name]
    if args.category:
        command += ["--es", "category", args.category.split(",", 1)[0]]

    image = None
    for hint in args.hint:
        try:
            hint_type, name, value = hint.split(":", 2)
        except ValueError:
            parser.error("hint must have the form TYPE:NAME:VALUE")
        if not hint_type or not name:
            parser.error("hint type and name are required")
        if hint_type == "string" and name in ("image-path", "image_path"):
            image = value
        if hint_type == "boolean" and name == "suppress-sound" and value.lower() in ("true", "1"):
            command += ["--ez", "silent", "true"]
        if hint_type == "string" and name == "sound-name":
            command += ["--ez", "silent", "true"] if value == "silent" else ["--ez", "sound", "true"]
        if hint_type in ("int", "int32", "uint32", "byte") and name == "value":
            try:
                command += ["--ei", "progress", str(max(0, min(100, int(value))))]
            except ValueError:
                parser.error("hint value must be an integer")

    if args.icon:
        icon = Path(args.icon).expanduser()
        if icon.is_file() or "/" in args.icon:
            image = str(icon)
        else:
            name = ICONS.get(args.icon, args.icon.replace("-", "_"))
            command += ["--es", "icon", name]

    if image:
        try:
            path = Path(image).expanduser().resolve(strict=True)
            if not path.is_file():
                parser.error("icon path must point to a file")
            android_path = subprocess.check_output(
                [os.environ["TERMUXPP_ANDROID_PATH"], path], text=True
            ).removesuffix("\n")
        except (OSError, subprocess.CalledProcessError) as error:
            parser.error(f"cannot resolve icon path: {error}")
        command += ["--es", "large-icon-path", android_path]

    actions = []
    for spec in args.action:
        name, _, text = spec.partition("=")
        if not text:
            name, text = spec, spec
        actions.append((name, text))
    if len([text for name, text in actions if name != "default"]) > MAX_ACTIONS:
        parser.error(f"at most {MAX_ACTIONS} actions besides default can be shown")

    # Like libnotify's notify-send, actions and --wait block until an action is chosen or the
    # notification closes. The buttons, the tap and the dismissal run guest commands that write to a FIFO.
    wait_dir = None
    if actions or args.wait:
        wait_dir = tempfile.mkdtemp(prefix="notify-send.", dir=os.environ.get("XDG_RUNTIME_DIR"))
        fifo = os.path.join(wait_dir, "reply")
        os.mkfifo(fifo, 0o600)
        command += ["--es", "action_context", "guest", "--es", "on_delete_action", action_command(fifo, "C")]
        button = 0
        for name, text in actions:
            if name == "default":
                command += ["--es", "action", action_command(fifo, "A" + name)]
                continue
            button += 1
            command += ["--es", f"button_text_{button}", text, "--es", f"button_action_{button}",
                        action_command(fifo, "A" + name)]
        if not any(name == "default" for name, _ in actions):
            command += ["--es", "action", action_command(fifo, "T")]

    try:
        result = subprocess.run(command, input=args.body.encode(), check=False)
        if result.returncode != 0:
            return result.returncode
        if args.print_id:
            print(notification_id, flush=True)
        if wait_dir:
            chosen = wait_for(os.path.join(wait_dir, "reply"))
            if chosen.startswith("A"):
                print(chosen[1:], flush=True)
            # A button does not remove the notification by itself.
            subprocess.run([os.environ["TERMUXPP_NOTIFICATION_API"], "NotificationRemove",
                            "--es", "id", str(notification_id)], check=False, stdout=subprocess.DEVNULL)
        return 0
    except KeyboardInterrupt:
        return 130
    finally:
        if wait_dir:
            shutil.rmtree(wait_dir, ignore_errors=True)


if __name__ == "__main__":
    sys.exit(main())
