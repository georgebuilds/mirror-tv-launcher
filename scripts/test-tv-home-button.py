#!/usr/bin/env python3
"""Exercise Home-button onboarding and hardware-style Home events on one disposable CI TV image."""
import importlib.util
import json
import os
import re
import subprocess
import time
from pathlib import Path

spec = importlib.util.spec_from_file_location("tv", Path(__file__).with_name("test-tv-app-return.py"))
tv = importlib.util.module_from_spec(spec)
spec.loader.exec_module(tv)

service = tv.PILOT + "/.HomeButtonService"
home = tv.PILOT + "/.HomeScreen"
profile = tv.PILOT + "/.ProfileScreen"
fixture = tv.FIXTURE + "/.FixtureScreen"
SETUP_PRIMARY_ID = tv.SETUP_IDS[0]
SETUP_SKIP_ID = tv.SETUP_IDS[1]
HOME_BUTTON_MENU_MAX_STEPS = 25

VIEW_LINE_RE = re.compile(
    r"\{[0-9a-fA-F]+\s+([VIG])\S+\s+(\S+)\s+[^}]*\s+(?:app|com\.georgebuilds\.tvhome\.pilot):id/([A-Za-z0-9_]+)(?:\s+[^}]*)?\}"
)


def parse_top_activity_views(dump_text, activity_component):
    """Parse view visibility and focus from `dumpsys activity top` without invoking UiAutomation."""
    lines = dump_text.splitlines()
    marker = f"ACTIVITY {activity_component} "
    activity_starts = [idx for idx, line in enumerate(lines) if line.lstrip().startswith(marker)]
    if not activity_starts:
        return {}
    start = activity_starts[-1]
    vh_index = None
    vh_indent = 0
    for idx in range(start + 1, len(lines)):
        stripped = lines[idx].strip()
        if stripped.startswith("ACTIVITY "):
            break
        if stripped == "View Hierarchy:":
            vh_index = idx
            vh_indent = len(lines[idx]) - len(lines[idx].lstrip(" "))
            break
    if vh_index is None:
        return {}
    views = {}
    for line in lines[vh_index + 1 :]:
        if line.strip() and (len(line) - len(line.lstrip(" "))) <= vh_indent:
            break
        match = VIEW_LINE_RE.search(line)
        if match:
            visibility, state_flags, view_id = match.groups()
            views[view_id] = (visibility, "F" in state_flags)
    return views


def top_activity_views(activity_component):
    return parse_top_activity_views(tv.adb("shell", "dumpsys", "activity", "top"), activity_component)


def foreground(activity):
    tv.adb("shell", "am", "start", "-n", activity)
    tv.wait_for(tv.resumed_activity, lambda value: value == activity, activity)


def restart_home():
    tv.adb("shell", "am", "force-stop", tv.PILOT)
    tv.adb("shell", "am", "start", "-W", "-n", home)
    tv.wait_for(tv.resumed_activity, lambda value: value == home, home)
    tv.wait_for(tv.selected_row, lambda value: value == tv.SETTINGS_ROW, "Device settings focus on launch")


def setup_card_ids():
    return {
        node.get("resource-id")
        for node in tv.window_nodes()
        if node.get("package") == tv.PILOT and node.get("resource-id") in tv.SETUP_IDS
    }


def check_menu(status, open_settings=True):
    foreground(home)
    tv.seek_home_tile("Layout profile")
    tv.press("KEYCODE_DPAD_CENTER")
    tv.wait_for(tv.resumed_activity, lambda value: value == profile, "profile menu")

    label = f"Home button override · {status} · Open Accessibility settings"
    if status == "On":
        # Avoid uiautomator dump while verifying live AccessibilityService binding,
        # because UiAutomation suppresses active AccessibilityServices during a dump.
        tv.wait_for(service_running, bool, "OS service binding on profile menu")
        tv.wait_for(
            lambda: top_activity_views(profile),
            lambda views: views.get("home_button_row_on", (None, False))[0] == "V",
            "On status row in Layout profile",
        )
        for _ in range(HOME_BUTTON_MENU_MAX_STEPS):
            if top_activity_views(profile).get("home_button_row_on") == ("V", True):
                break
            tv.press("KEYCODE_DPAD_DOWN")
        else:
            raise AssertionError(f"Could not focus {label} via dumpsys activity top")
    else:
        def selected():
            return next((node.get("text") for node in tv.window_nodes()
                         if node.get("selected") == "true" and node.get("text")), None)

        for _ in range(HOME_BUTTON_MENU_MAX_STEPS):
            if selected() == label:
                break
            tv.press("KEYCODE_DPAD_DOWN")
        else:
            raise AssertionError(f"Could not focus {label}")
    if not open_settings:
        print(f"Remote confirmed {label} in Layout profile.", flush=True)
        return
    action = "android.settings.ACCESSIBILITY_SETTINGS"
    component = tv.adb("shell", "cmd", "package", "resolve-activity", "--brief", "-a", action).splitlines()[-1]
    if "/" not in component:
        component = "com.android.tv.settings/.system.AccessibilityActivity"
    tv.press("KEYCODE_DPAD_CENTER")
    tv.wait_for(tv.resumed_activity, lambda value: value and value.startswith(component.split("/")[0] + "/"),
                "TV accessibility settings")
    print(f"Remote reached {label}; settings handler: {component}", flush=True)


def remote_home(api):
    if api == 26:
        # qwerty.kl maps the emulator keyboard's scan code 102 to Android HOME.
        tv.adb("emu", "event", "send", "1:102:1", "0:0:0")
        time.sleep(0.1)
        tv.adb("emu", "event", "send", "1:102:0", "0:0:0")
        return
    # Recent images emulate a PC keyboard. Use a Linux virtual input device
    # with Generic.kl's Home scan code so the event traverses Android's input filter.
    commands = [
        {"command": "register", "name": "Test TV remote", "vid": 1, "pid": 1, "bus": "usb",
         "configuration": [{"type": "UI_SET_EVBIT", "data": ["EV_KEY"]},
                           {"type": "UI_SET_KEYBIT", "data": ["KEY_HOMEPAGE"]}]},
        {"command": "delay", "duration": 1500},
        {"command": "inject", "events": [1, 172, 1, 0, 0, 0]},
        {"command": "delay", "duration": 100},
        {"command": "inject", "events": [1, 172, 0, 0, 0, 0]},
        {"command": "delay", "duration": 250},
    ]
    script = "\n".join(json.dumps({"id": 1, **cmd}) for cmd in commands)
    subprocess.run(["adb", "shell", "uinput", "-"], input=script, text=True, check=True, timeout=15)


def setting(key):
    return tv.adb("shell", "settings", "get", "secure", key)


def restore(key, previous):
    if previous == "null":
        tv.adb("shell", "settings", "delete", "secure", key)
    else:
        tv.adb("shell", "settings", "put", "secure", key, previous)


def service_running():
    dump = tv.adb("shell", "dumpsys", "activity", "services", service)
    # Android 8 also prints its last ANR record, even with a component filter.
    # Only the starred entry under active services belongs to the live binding.
    return any(line.lstrip().startswith("* ServiceRecord{") and service in line for line in dump.splitlines())


def main():
    if not os.environ.get("PILOT_TEST_AVD") or not os.environ.get("ANDROID_SERIAL", "").startswith("emulator-"):
        raise SystemExit("Run on a disposable TV AVD with ANDROID_SERIAL and PILOT_TEST_AVD set.")
    if os.environ["PILOT_TEST_AVD"] != tv.adb("emu", "avd", "name").splitlines()[0]:
        raise SystemExit("Selected emulator differs from PILOT_TEST_AVD")

    services = setting("enabled_accessibility_services")
    master = setting("accessibility_enabled")
    if services not in ("null", ""):
        raise AssertionError("Expected a fresh image without enabled services")

    # A fresh TV image can report device_provisioned=1 while TV setup is incomplete.
    # WindowManager suppresses native Home until setup finishes.
    api = int(tv.adb("shell", "getprop", "ro.build.version.sdk"))
    tv.adb("shell", "settings", "put", "secure", "tv_user_setup_complete", "1")

    foreground(fixture)
    remote_home(api)
    stock = tv.wait_for(tv.resumed_activity, lambda value: value and value != fixture, "native Home")
    if stock == home:
        raise AssertionError("This image already defaults to Mirror")
    print(f"API {api} virtual remote Home with service off resumed {stock}", flush=True)

    # Fresh launch keeps Device settings focused and exposes the optional Home-setup card above the rail.
    restart_home()
    tv.wait_for(setup_card_ids, lambda ids: set(tv.SETUP_IDS).issubset(ids), "setup card actions on fresh launch")
    tv.press("KEYCODE_DPAD_UP")
    tv.wait_for(tv.focused_node, lambda item: item is not None and item[0] == SETUP_PRIMARY_ID, "setup primary focus")
    tv.press("KEYCODE_DPAD_RIGHT")
    tv.wait_for(tv.focused_node, lambda item: item is not None and item[0] == SETUP_SKIP_ID, "setup skip focus")
    tv.press("KEYCODE_DPAD_LEFT")
    tv.wait_for(tv.focused_node, lambda item: item is not None and item[0] == SETUP_PRIMARY_ID, "return to primary focus")
    tv.press("KEYCODE_DPAD_DOWN")
    tv.wait_for(tv.selected_row, lambda value: value == tv.SETTINGS_ROW, "Down returns to Device settings")
    tv.press("KEYCODE_DPAD_UP")
    tv.wait_for(tv.focused_node, lambda item: item is not None and item[0] == SETUP_PRIMARY_ID, "re-enter setup card")
    tv.press("KEYCODE_BACK")
    tv.wait_for(setup_card_ids, lambda ids: not ids, "Back dismisses card for this visit")
    tv.wait_for(tv.selected_row, lambda value: value == tv.SETTINGS_ROW, "Back restores Device settings")
    # Relaunch so the setup card is actively visible again before verifying live service bind removes it.
    restart_home()
    tv.wait_for(setup_card_ids, lambda ids: set(tv.SETUP_IDS).issubset(ids), "setup card returns after visit-only Back")
    tv.wait_for(
        lambda: top_activity_views(home),
        lambda views: views.get("home_setup_card", (None, False))[0] == "V"
        and views.get("home_setup_primary", (None, False))[0] == "V"
        and views.get("home_setup_skip", (None, False))[0] == "V",
        "setup card visible in dumpsys activity top before bind",
    )
    print("Setup card D-pad navigation and visit-only Back dismissal verified.", flush=True)

    # Opt in while the service's system Settings page is foreground, then reopen
    # Mirror and launch the fixture by D-pad as a TV user would after opting in.
    check_menu("Off")
    try:
        tv.adb("shell", "settings", "put", "secure", "enabled_accessibility_services", service)
        tv.adb("shell", "settings", "put", "secure", "accessibility_enabled", "1")
        tv.wait_for(service_running, bool, "OS service binding")
        foreground(home)
        # Observe the live HomeScreen hierarchy via dumpsys activity top so UiAutomation
        # does not temporarily unbind HomeButtonService while asserting card removal.
        tv.wait_for(
            lambda: top_activity_views(home),
            lambda views: views.get("home_setup_card", (None, False))[0] == "G"
            and "home_setup_primary" not in views
            and "home_setup_skip" not in views,
            "setup card removed once service binds",
        )
        assert service_running(), "HomeButtonService must remain bound while checking card removal"
        check_menu("On")
        foreground(home)
        tv.seek_home_tile(tv.FIXTURE_ROW)
        tv.press("KEYCODE_DPAD_CENTER")
        tv.wait_for(tv.fixture_has_input_focus, bool, "fixture input focus with service on")
        tv.wait_for(service_running, bool, "service after UI inspection")
        remote_home(api)
        tv.wait_for(tv.resumed_activity, lambda value: value == home, "Mirror after remote Home")
        tv.wait_for(tv.selected_row, lambda value: value == tv.FIXTURE_ROW, "restored fixture tile")
        print("Enabled service cleared setup card, returned from fixture to Mirror, and restored focus.", flush=True)
    finally:
        restore("enabled_accessibility_services", services)
        restore("accessibility_enabled", master)

    tv.wait_for(service_running, lambda active: not active, "OS unbinding")
    restart_home()
    tv.wait_for(
        tv.home_tiles,
        lambda tiles: any(node.get("content-desc") == tv.FIXTURE_ROW for node in tiles),
        "catalog refreshed after revocation restart",
    )
    assert not setup_card_ids(), "Revoked FOSS service must not renew automatic setup prompts"
    assert top_activity_views(home).get("home_setup_card", (None, False))[0] == "G"
    check_menu("Off", open_settings=False)
    foreground(fixture)
    remote_home(api)
    tv.wait_for(tv.resumed_activity, lambda value: value == stock, "native Home after disable")
    print(f"Revocation retired automatic prompt, cleared On status, and Home after disable resumed {stock}")


if __name__ == "__main__":
    main()
