#!/usr/bin/env python3
"""Exercise the pilot and its fixture on one connected Android TV."""

import re
import subprocess
import time
import xml.etree.ElementTree as ET

PILOT = "com.georgebuilds.tvhome.pilot"
FIXTURE = "com.georgebuilds.tvhome.fixture"
FIXTURE_ROW = "TV Pilot Return Fixture"
FIXTURE_SCREEN = "TV Pilot Return Fixture is open"
SETTINGS_ROW = "Device settings"
DUMP = "/data/local/tmp/tvhome-app-return.xml"


def adb(*args):
    return subprocess.check_output(["adb", *args], text=True, timeout=300 if args[0] == "install" else 90).strip()


def press(key):
    adb("shell", "input", "keyevent", key)


def resumed_activity():
    activities = adb("shell", "dumpsys", "activity", "activities")
    for line in activities.splitlines():
        if re.search(r"\b(?:mResumedActivity|topResumedActivity|ResumedActivity):", line):
            match = re.search(r"\bu\d+ (\S+/\S+)", line)
            if match:
                return match[1]
    return None


def wait_for(read, matches, description):
    observed = None
    deadline = time.monotonic() + 30
    while time.monotonic() < deadline:
        observed = read()
        if matches(observed):
            return observed
        time.sleep(0.5)
    raise AssertionError(f"Expected {description}. Last observation: {observed!r}")


def window_nodes():
    try:
        adb("shell", "rm", "-f", DUMP)
        adb("shell", "uiautomator", "dump", DUMP)
        window = ET.fromstring(adb("exec-out", "cat", DUMP))
    except (ET.ParseError, subprocess.CalledProcessError):
        return ()
    return window.iter("node")


def selected_row():
    for node in window_nodes():
        if (node.get("package"), node.get("class"), node.get("focused")) != (
            PILOT, "android.widget.ListView", "true"
        ):
            continue
        # ListView owns input focus and exposes its active D-pad row as selected.
        rows = [row.get("text") for row in node.iter("node")
                if row.get("selected") == "true" and row.get("text")]
        if len(rows) == 1:
            return rows[0]
    return None


def fixture_has_input_focus():
    if not any(node.get("package") == FIXTURE and node.get("text") == FIXTURE_SCREEN
               for node in window_nodes()):
        return False
    return any("mCurrentFocus=" in line and f"{FIXTURE}/" in line
               for line in adb("shell", "dumpsys", "window").splitlines())


def main():
    adb("install", "-r", "app/build/outputs/apk/debug/app-debug.apk")
    adb("install", "-r", "test-fixture/build/outputs/apk/debug/test-fixture-debug.apk")
    adb("shell", "am", "force-stop", FIXTURE)
    adb("shell", "am", "force-stop", PILOT)
    adb("shell", "am", "start", "-W", "-n", f"{PILOT}/.HomeScreen")
    api = adb("shell", "getprop", "ro.build.version.sdk")
    pilot_activity = f"{PILOT}/.HomeScreen"
    fixture_activity = f"{FIXTURE}/.FixtureScreen"
    foreground = wait_for(resumed_activity, lambda value: value == pilot_activity, pilot_activity)
    row = wait_for(selected_row, lambda value: value == SETTINGS_ROW, SETTINGS_ROW)
    print(f"API {api}: initial foreground {foreground}; focused ListView selected {row!r}.")

    for count in range(1, 31):
        press("KEYCODE_DPAD_DOWN")
        previous = row
        row = wait_for(selected_row, lambda value: value and value != previous,
                       f"a different selected row after Down #{count} from {previous!r}")
        if row == FIXTURE_ROW:
            break
    else:
        raise AssertionError(f"Fixture row was not reached in 30 Down presses. Last row: {row!r}")
    print(f"API {api}: {count} Down press(es) moved selection to {row!r} in the focused ListView.")

    press("KEYCODE_DPAD_CENTER")
    foreground = wait_for(resumed_activity, lambda value: value == fixture_activity, fixture_activity)
    wait_for(fixture_has_input_focus, bool, "the rendered fixture screen with window input focus")
    print(f"API {api}: Center resumed {foreground}; its screen was rendered and its window had input focus.")

    press("KEYCODE_BACK")
    foreground = wait_for(resumed_activity, lambda value: value == pilot_activity, pilot_activity)
    wait_for(selected_row, lambda value: value == row, row)
    # A second dump checks selection after the asynchronous catalog refresh.
    confirmed_row = selected_row()
    if confirmed_row != row or resumed_activity() != pilot_activity:
        raise AssertionError(f"Selection did not persist after return. Observed row: {confirmed_row!r}")
    print(f"API {api}: one Back resumed {foreground}; focused ListView selected {confirmed_row!r}"
          " in two dumps without further navigation.")


if __name__ == "__main__":
    main()
