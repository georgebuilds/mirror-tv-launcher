#!/usr/bin/env python3
"""Remote acceptance journeys on a named disposable Android TV emulator."""
import importlib.util
import json
import os
from pathlib import Path
import re
import sys
import time

spec = importlib.util.spec_from_file_location("tv_return", Path(__file__).with_name("test-tv-app-return.py"))
tv = importlib.util.module_from_spec(spec)
spec.loader.exec_module(tv)
A = tv.FIXTURE_ROW
B = "TV Pilot Second Fixture"
EVIDENCE = Path(os.environ.get("PILOT_EVIDENCE", "build/tv-evidence"))
PILOT_ACTIVITY = tv.PILOT + "/.HomeScreen"


def snapshot():
    nodes = list(tv.window_nodes())
    labels = [n.get("text") for n in nodes if n.get("package") == tv.PILOT and n.get("text")]
    focus = [n.get("text") for n in nodes if n.get("selected") == "true" and n.get("text")]
    return labels, focus


def observe(name, predicate):
    state = tv.wait_for(snapshot, predicate, name)
    report = {"case": name, "visible": state[0], "selected": state[1], "activity": tv.resumed_activity()}
    assert report["activity"] == PILOT_ACTIVITY, report
    print(json.dumps(report), flush=True)
    (EVIDENCE / (name + ".json")).write_text(json.dumps(report, indent=2) + "\n")
    return state


def seek(label):
    current = tv.selected_row()
    if current == label:
        return
    for _ in range(80):
        tv.press("KEYCODE_DPAD_DOWN")
        after = tv.selected_row()
        if after == label:
            return
        if after == current:
            break
        current = after
    raise AssertionError(f"Could not reach {label!r}, stopped at {current!r}")


def launch_count():
    events = tv.adb("logcat", "-b", "events", "-d", "-v", "brief")
    lines = [line for line in events.splitlines()
             if re.search(r"/(?:wm|am)_(?:create_activity|new_intent)\(", line)
             and tv.FIXTURE + "/.FixtureScreen" in line]
    print("fixture launch events:", lines, flush=True)
    return len(lines)


def restart():
    tv.adb("shell", "am", "force-stop", tv.PILOT)
    tv.adb("shell", "am", "start", "-W", "-n", PILOT_ACTIVITY)
    tv.wait_for(tv.selected_row, lambda x: x == tv.SETTINGS_ROW, "settings selected on restart")


def order(state, first, second):
    labels, _ = state
    return first in labels and second in labels and labels.index(first) < labels.index(second)


def ok_held():
    # Linux KEY_SELECT (353) maps to Android DPAD_CENTER on the generic emulator keyboard.
    tv.adb("emu", "event", "send", "1:353:1", "0:0:0")


def ok_release():
    tv.adb("emu", "event", "send", "1:353:0", "0:0:0")


def move_mode(state):
    return any(x.startswith("Move " + A) for x in state[0]) and state[1] == [A]


def reorder():
    tv.adb("shell", "logcat", "-b", "events", "-c")
    restart()
    seek(B)
    tv.press("KEYCODE_DPAD_UP")
    observe("01-before", lambda s: order(s, A, B) and s[1] == [A])
    ok_held()
    try:
        observe("02-held", move_mode)
        tv.adb("emu", "event", "send", "1:353:2", "0:0:0", "1:353:2", "0:0:0")
    finally:
        ok_release()
    observe("03-released", move_mode)
    tv.press("KEYCODE_DPAD_DOWN")
    observe("04-moved", lambda s: move_mode(s) and order(s, B, A))
    tv.press("KEYCODE_BACK")
    observe("05-cancel", lambda s: order(s, A, B) and s[1] == [A] and not move_mode(s))
    ok_held()
    try:
        observe("06-held-again", move_mode)
    finally:
        ok_release()
    tv.press("KEYCODE_DPAD_DOWN")
    observe("07-before-save", lambda s: move_mode(s) and order(s, B, A))
    tv.press("KEYCODE_DPAD_CENTER")
    observe("08-saved", lambda s: order(s, B, A) and s[1] == [A] and not move_mode(s))
    restart()
    seek(A)
    observe("09-reopened", lambda s: order(s, B, A) and s[1] == [A])
    assert launch_count() == 0
    tv.press("KEYCODE_DPAD_CENTER")
    tv.wait_for(tv.fixture_has_input_focus, bool, "fixture screen has input focus")
    tv.press("KEYCODE_BACK")
    observe("10-return", lambda s: order(s, B, A) and s[1] == [A])
    assert launch_count() == 1
    (EVIDENCE / "launch-count.txt").write_text("Before short OK: 0\nAfter short OK and Back: 1\n")


def main():
    serial = os.environ.get("ANDROID_SERIAL", "")
    avd = os.environ["PILOT_TEST_AVD"]
    assert re.fullmatch("emulator-[0-9]+", serial) and tv.adb("emu", "avd", "name").splitlines()[0] == avd
    EVIDENCE.mkdir(parents=True, exist_ok=True)
    print(serial, avd, tv.adb("shell", "getprop", "ro.build.fingerprint"), flush=True)
    reorder()


if __name__ == "__main__":
    main()
