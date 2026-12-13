#!/usr/bin/env python3
"""Exercise a hardware-style Home event on one disposable CI TV image."""
import importlib.util
import os
from pathlib import Path

spec = importlib.util.spec_from_file_location("tv", Path(__file__).with_name("test-tv-app-return.py"))
tv = importlib.util.module_from_spec(spec)
spec.loader.exec_module(tv)

if not os.environ.get("PILOT_TEST_AVD") or not os.environ.get("ANDROID_SERIAL", "").startswith("emulator-"):
    raise SystemExit("Run on a disposable TV AVD with ANDROID_SERIAL and PILOT_TEST_AVD set.")
if os.environ["PILOT_TEST_AVD"] != tv.adb("emu", "avd", "name").splitlines()[0]:
    raise SystemExit("Selected emulator differs from PILOT_TEST_AVD")

service = tv.PILOT + "/.HomeButtonService"
home = tv.PILOT + "/.HomeScreen"
fixture = tv.FIXTURE + "/.FixtureScreen"


def foreground(activity):
    tv.adb("shell", "am", "start", "-W", "-n", activity)
    tv.wait_for(tv.resumed_activity, lambda value: value == activity, activity)


def check_menu(status):
    foreground(home)
    tv.seek_home_tile("Layout profile")
    tv.press("KEYCODE_DPAD_CENTER")
    tv.wait_for(tv.resumed_activity, lambda value: value == tv.PILOT + "/.ProfileScreen", "profile menu")

    def selected():
        return next((node.get("text") for node in tv.window_nodes()
                     if node.get("selected") == "true" and node.get("text")), None)

    label = f"Home button override · {status} · Open Accessibility settings"
    for _ in range(8):
        if selected() == label:
            break
        tv.press("KEYCODE_DPAD_DOWN")
    else:
        raise AssertionError(f"Could not focus {label}")
    action = "android.settings.ACCESSIBILITY_SETTINGS"
    component = tv.adb("shell", "cmd", "package", "resolve-activity", "--brief", "-a", action).splitlines()[-1]
    if "/" in component:
        tv.press("KEYCODE_DPAD_CENTER")
        tv.wait_for(tv.resumed_activity, lambda value: value and value.startswith(component.split("/")[0] + "/"),
                    "TV accessibility settings")
    print(f"Remote reached {label}; settings handler: {component}", flush=True)


def remote_home(scan_code):
    reply = tv.adb("emu", "event", "send", f"1:{scan_code}:1", "0:0:0", f"1:{scan_code}:0", "0:0:0")
    if "OK" not in reply:
        raise AssertionError(reply)


def setting(key):
    return tv.adb("shell", "settings", "get", "secure", key)


def restore(key, previous):
    if previous == "null":
        tv.adb("shell", "settings", "delete", "secure", key)
    else:
        tv.adb("shell", "settings", "put", "secure", key, previous)


def binding():
    return tv.adb("shell", "dumpsys", "activity", "services", service)


services = setting("enabled_accessibility_services")
master = setting("accessibility_enabled")
if services not in ("null", ""):
    raise AssertionError("Expected a fresh image without enabled services")

check_menu("Off")
foreground(fixture)
# Emulator keyboard maps Home through the guest key layout. Confirm the route
# with the service off before reusing the same scan code with the service on.
for code in (102, 172):
    remote_home(code)
    try:
        stock = tv.wait_for(tv.resumed_activity, lambda value: value and value != fixture, "native Home")
        break
    except AssertionError:
        continue
else:
    raise AssertionError("Neither emulator Home scan code left the fixture")
if stock == home:
    raise AssertionError("This image already defaults to Mirror")
print(f"Home scan code {code} with service off resumed {stock}", flush=True)

try:
    tv.adb("shell", "settings", "put", "secure", "enabled_accessibility_services", service)
    tv.adb("shell", "settings", "put", "secure", "accessibility_enabled", "1")
    tv.wait_for(binding, lambda value: "ServiceRecord" in value and "app=ProcessRecord" in value, "OS service binding")
    check_menu("On")
    foreground(home)
    tv.seek_home_tile(tv.FIXTURE_ROW)
    tv.press("KEYCODE_DPAD_CENTER")
    tv.wait_for(tv.fixture_has_input_focus, bool, "fixture input focus with service on")
    tv.wait_for(binding, lambda value: "app=ProcessRecord" in value, "service after UI inspection")
    remote_home(code)
    tv.wait_for(tv.resumed_activity, lambda value: value == home, "Mirror after remote Home")
    tv.wait_for(tv.selected_row, lambda value: value == tv.FIXTURE_ROW, "restored fixture tile")
    print("Enabled service returned from fixture to Mirror and restored focus.", flush=True)
finally:
    restore("enabled_accessibility_services", services)
    restore("accessibility_enabled", master)

tv.wait_for(binding, lambda value: "ServiceRecord" not in value, "OS unbinding")
foreground(fixture)
remote_home(code)
tv.wait_for(tv.resumed_activity, lambda value: value == stock, "native Home after disable")
print(f"Home after disable resumed {stock}")
