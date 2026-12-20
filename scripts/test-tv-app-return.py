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
ALL_APPS_ROW = "All apps"
SETUP_IDS = (
    f"{PILOT}:id/home_setup_primary",
    f"{PILOT}:id/home_setup_skip",
)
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


def home_tiles():
    return [node for node in window_nodes()
            if node.get("package") == PILOT and node.get("focusable") == "true"
            and node.get("content-desc") and node.get("resource-id") not in SETUP_IDS]


def focused_node():
    for node in window_nodes():
        if node.get("package") == PILOT and node.get("focused") == "true":
            return node.get("resource-id"), node.get("content-desc")
    return None


def home_tile_label(node):
    label = node.get("content-desc")
    # Sync status is appended to the profile rail control's accessibility description.
    return "Layout profile" if label.startswith("Layout profile, ") else label


def selected_row():
    return next((home_tile_label(node) for node in home_tiles()
                 if node.get("focused") == "true"), None)


def home_snapshot():
    tiles = home_tiles()
    labels = [home_tile_label(node) for node in tiles]
    selected = next((home_tile_label(node) for node in tiles if node.get("focused") == "true"), None)
    return labels, selected


def seek_home_tile(target, columns=3):
    controls = (SETTINGS_ROW, ALL_APPS_ROW, "Layout profile")
    labels, selected = wait_for(home_snapshot, lambda state: state[1] is not None, "focused Home tile")
    # HomeView adds children in physical left-to-right order on both rail sides.
    right_rail = bool(labels) and labels[0] not in controls
    if selected == target:
        return

    def send(key, count):
        if count:
            adb("shell", "input", "keyevent", *([f"KEYCODE_DPAD_{key}"] * count))

    if target in controls:
        if selected not in controls:
            apps = [label for label in labels if label not in controls]
            index = apps.index(selected)
            if right_rail:
                send("RIGHT", min(columns - index % columns, len(apps) - index))
            else:
                send("LEFT", index % columns + 1)
            wait_for(selected_row, lambda value: value == SETTINGS_ROW, "Device settings focus")
            selected = SETTINGS_ROW
        delta = controls.index(target) - controls.index(selected)
        if delta > 0:
            send("DOWN", delta)
        elif delta < 0:
            send("UP", -delta)
        wait_for(selected_row, lambda value: value == target, target)
        return

    if selected in controls:
        populated, _ = wait_for(home_snapshot, lambda state: any(label not in controls for label in state[0]), "installed apps")
        press("KEYCODE_DPAD_LEFT" if populated[0] not in controls else "KEYCODE_DPAD_RIGHT")

    def focused_app():
        labels, selected = wait_for(home_snapshot, lambda state: state[1] not in (*controls, None), "app focus")
        return [label for label in labels if label not in controls], selected

    apps, selected = focused_app()
    send("LEFT", apps.index(selected) % columns)
    apps, selected = focused_app()
    # Scan to the first page without relying on an installed app's name.
    for _ in range(100):
        press("KEYCODE_DPAD_UP")
        focused = wait_for(focused_node, lambda item: item is not None, "focus after UP")
        if focused[0] in SETUP_IDS:
            press("KEYCODE_DPAD_DOWN")
            wait_for(selected_row, lambda value: value not in (*controls, None), "app focus after leaving setup card")
            break
        new_apps, new_selected = focused_app()
        if (apps, selected) == (new_apps, new_selected):
            break
        apps, selected = new_apps, new_selected

    for _ in range(100):
        apps, selected = focused_app()
        current_row = apps.index(selected) // columns
        if target in apps:
            goal = apps.index(target)
            delta = goal // columns - current_row
            send("DOWN" if delta >= 0 else "UP", abs(delta))
            send("RIGHT", goal % columns)
            wait_for(selected_row, lambda value: value == target, target)
            return
        send("DOWN", (len(apps) - 1) // columns - current_row + 1)
        next_apps, _ = focused_app()
        if next_apps == apps:
            break
    raise AssertionError(f"Could not reach {target!r} with the D-pad.")


def fixture_has_input_focus():
    if not any(node.get("package") == FIXTURE and node.get("text") == FIXTURE_SCREEN
               for node in window_nodes()):
        return False
    return any("mCurrentFocus=" in line and f"{FIXTURE}/" in line
               for line in adb("shell", "dumpsys", "window").splitlines())


def main():
    adb("install", "-r", "app/build/outputs/apk/foss/debug/app-foss-debug.apk")
    adb("install", "-r", "test-fixture/build/outputs/apk/debug/test-fixture-debug.apk")
    adb("shell", "am", "force-stop", FIXTURE)
    adb("shell", "am", "force-stop", PILOT)
    adb("shell", "am", "start", "-W", "-n", f"{PILOT}/.HomeScreen")
    api = adb("shell", "getprop", "ro.build.version.sdk")
    pilot_activity = f"{PILOT}/.HomeScreen"
    fixture_activity = f"{FIXTURE}/.FixtureScreen"
    foreground = wait_for(resumed_activity, lambda value: value == pilot_activity, pilot_activity)
    row = wait_for(selected_row, lambda value: value == SETTINGS_ROW, SETTINGS_ROW)
    print(f"API {api}: {foreground} focused {row!r}.")
    seek_home_tile(FIXTURE_ROW)
    row = FIXTURE_ROW
    print(f"API {api}: remote navigation reached {row!r}.")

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
    print(f"API {api}: one Back resumed {foreground}; focused {confirmed_row!r}"
          " in two dumps without further navigation.")


if __name__ == "__main__":
    main()
