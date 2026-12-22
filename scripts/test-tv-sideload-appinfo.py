#!/usr/bin/env python3
"""Exercise sideloaded app discovery, hybrid suppression, icon plates, v3 shown profiles, and system App info on an AVD."""
import importlib.util
import json
import os
import subprocess
import sys
import time
from pathlib import Path

spec = importlib.util.spec_from_file_location("helpers", Path(__file__).with_name("tv_emulator_helpers.py"))
hidden = importlib.util.module_from_spec(spec)
spec.loader.exec_module(hidden)
layout = hidden
tv = hidden.tv

SIDELOAD_PKG = "com.georgebuilds.tvhome.sideloadfixture"
SIDELOAD_ACTIVITY = f"{SIDELOAD_PKG}/.SideloadFixtureScreen"
SIDELOAD_ID = f"{SIDELOAD_PKG}/{SIDELOAD_PKG}.SideloadFixtureScreen"
SIDELOAD_LABEL = "TV Pilot Sideload Fixture"
SIDELOAD_APP_DESC = f"{SIDELOAD_LABEL} · Standard app"
SIDELOAD_SCREEN = "TV Pilot Sideload Fixture is open"
HYBRID_LABEL = "TV Pilot Hybrid Phone Entry"
SIDELOAD_APK = "test-sideload-fixture/build/outputs/apk/debug/test-sideload-fixture-debug.apk"


def sideload_has_input_focus():
    if not any(
        node.get("package") == SIDELOAD_PKG and node.get("text") == SIDELOAD_SCREEN
        for node in tv.window_nodes()
    ):
        return False
    return any(
        "mCurrentFocus=" in line and f"{SIDELOAD_PKG}/" in line
        for line in tv.adb("shell", "dumpsys", "window").splitlines()
    )


def app_info_foreground():
    activity = tv.resumed_activity()
    if not activity or activity.startswith(f"{tv.PILOT}/") or activity.startswith(f"{SIDELOAD_PKG}/"):
        return None
    texts = [node.get("text") for node in tv.window_nodes() if node.get("text")]
    if SIDELOAD_LABEL in texts:
        return activity
    return None


def hold_and_release_label(name, label):
    def moving_label(state):
        return any(x.startswith(f"Moving {label}") for x in state[0]) and state[1] == [label]

    if int(tv.adb("shell", "getprop", "ro.build.version.sdk")) >= 36:
        with subprocess.Popen([
            "adb", "shell", "input", "dpad", "keyevent", "--duration", "60000", "KEYCODE_DPAD_CENTER",
        ]) as key:
            layout.observe(name, moving_label)
            assert key.poll() is None, "Hold ended before move-mode observation"
            assert key.wait(timeout=100) == 0
        return
    tv.adb("emu", "event", "send", "1:232:1", "0:0:0")
    try:
        layout.observe(name, moving_label)
        tv.adb("emu", "event", "send", "1:232:2", "0:0:0", "1:232:2", "0:0:0")
    finally:
        tv.adb("emu", "event", "send", "1:232:0", "0:0:0")


def run():
    layout.EVIDENCE.mkdir(parents=True, exist_ok=True)
    tv.adb("install", "-r", SIDELOAD_APK)

    failure = None
    try:
        # 1. Seed a clean v3 profile (no shown entries, no hidden entries) and verify fresh Home hides standard/hybrid apps cleanly.
        layout.restart()
        layout.profiles_menu()
        layout.export()
        seed = {"version": 1, "home": {"order": [layout.ID_A, layout.ID_B], "hidden": []}}
        layout.push_profile(json.dumps(seed))
        layout.preview("sideload-00-seed", lambda s: any(f"1. {layout.A}" in t and f"2. {layout.B}" in t for t in s["visible"]))
        layout.applies()
        tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "seeded home")
        layout.restart()
        layout.observe(
            "sideload-01-clean-home",
            lambda s: layout.order(s, layout.A, layout.B)
            and s[1] == [tv.SETTINGS_ROW]
            and SIDELOAD_LABEL not in s[0]
            and HYBRID_LABEL not in s[0]
            and all("hidden" not in t for t in s[0]),
        )

        # 2. Open All apps: verify hybrid phone alias is suppressed and sideload fixture has Standard badge + ○ Hidden.
        hidden.open_all_apps_from_home()
        state = hidden.seek_all_apps(SIDELOAD_APP_DESC)
        assert HYBRID_LABEL not in state["descs"] and HYBRID_LABEL not in state["texts"], state
        assert "Standard" in state["texts"], state
        assert f"{SIDELOAD_LABEL}: ○ Hidden" in state["descs"], state
        assert f"{SIDELOAD_LABEL}: App info" in state["descs"], state
        layout.capture("all-apps-sideload-three-col")

        # 3. Launch sideload fixture from APP column, verify window focus, Back restores exact row in APP column.
        tv.press("KEYCODE_DPAD_CENTER")
        tv.wait_for(tv.resumed_activity, lambda a: a == SIDELOAD_ACTIVITY, "sideload fixture resumed")
        tv.wait_for(sideload_has_input_focus, bool, "sideload fixture window focus")
        tv.press("KEYCODE_BACK")
        hidden.wait_all_apps("sideload-02-back-to-app-col", lambda s: s["focused"] == SIDELOAD_APP_DESC)

        # 4. Step Right to VISIBILITY, press OK to promote to Home, Back to Home, verify icon-plate tile appears.
        tv.press("KEYCODE_DPAD_RIGHT")
        hidden.wait_all_apps("sideload-03-vis-col", lambda s: s["focused"] == f"{SIDELOAD_LABEL}: ○ Hidden")
        tv.press("KEYCODE_DPAD_CENTER")
        hidden.wait_all_apps(
            "sideload-04-promoted",
            lambda s: s["focused"] == f"{SIDELOAD_LABEL}: ✓ On Home"
            and s["status"] == f"{SIDELOAD_LABEL} shown on Home.",
        )
        tv.press("KEYCODE_BACK")
        layout.observe("sideload-05-home-back", lambda s: s[1] == [tv.ALL_APPS_ROW])
        tv.seek_home_tile(SIDELOAD_LABEL)
        layout.observe(
            "sideload-06-home-promoted-focused",
            lambda s: s[1] == [SIDELOAD_LABEL]
            and SIDELOAD_LABEL in s[0]
            and HYBRID_LABEL not in s[0]
            and all("hidden" not in t for t in s[0]),
        )
        layout.capture("home-sideload-icon-plate")

        # 5. Move promoted sideload fixture into slot 1 via Hold-OK reorder and verify order persists across restart.
        # First seed it at slot 2 right after fixture A so one LEFT move deterministically puts it before fixture A.
        layout.profiles_menu()
        exported_promoted = layout.export()
        assert exported_promoted.get("home", {}).get("shown") == [SIDELOAD_ID], exported_promoted
        reseed = json.loads(json.dumps(exported_promoted))
        reseed.setdefault("home", {})["order"] = [layout.ID_A, SIDELOAD_ID, layout.ID_B]
        layout.push_profile(json.dumps(reseed, indent=2))
        layout.preview(
            "sideload-07-order-seed",
            lambda s: any(f"1. {layout.A}" in t and f"2. {SIDELOAD_LABEL}" in t for t in s["visible"]),
        )
        layout.applies()
        tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "reseeded order on Home")
        tv.seek_home_tile(SIDELOAD_LABEL)
        layout.observe("sideload-08-before-move", lambda s: layout.order(s, layout.A, SIDELOAD_LABEL) and s[1] == [SIDELOAD_LABEL])
        hold_and_release_label("sideload-09-held", SIDELOAD_LABEL)
        tv.press("KEYCODE_DPAD_LEFT")
        layout.observe(
            "sideload-10-moved",
            lambda s: any(x.startswith(f"Moving {SIDELOAD_LABEL}") for x in s[0])
            and layout.order(s, SIDELOAD_LABEL, layout.A),
        )
        tv.press("KEYCODE_DPAD_CENTER")
        layout.observe(
            "sideload-11-saved-move",
            lambda s: layout.order(s, SIDELOAD_LABEL, layout.A)
            and s[1] == [SIDELOAD_LABEL]
            and all(not x.startswith("Moving ") for x in s[0]),
        )
        layout.restart()
        tv.seek_home_tile(SIDELOAD_LABEL)
        layout.observe("sideload-12-move-persisted", lambda s: layout.order(s, SIDELOAD_LABEL, layout.A) and s[1] == [SIDELOAD_LABEL])

        # 6. Export v3 JSON -> verify shown array -> import JSON omitting shown -> verify diff Review -> Apply -> Undo restores slot!
        layout.profiles_menu()
        exported = layout.export()
        assert exported.get("home", {}).get("shown") == [SIDELOAD_ID], exported
        assert exported["home"]["order"].index(SIDELOAD_ID) < exported["home"]["order"].index(layout.ID_A), exported
        without_shown = json.loads(json.dumps(exported))
        without_shown.get("home", {}).pop("shown", None)
        layout.push_profile(json.dumps(without_shown, indent=2))
        layout.preview(
            "sideload-13-omit-shown-preview",
            lambda s: any(
                "• Shown apps: 1 -> 0" in t and f"Hide on Home: {SIDELOAD_LABEL}" in t
                for t in s["visible"]
            ),
        )
        layout.applies()
        tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "applied omit-shown profile")
        layout.observe(
            "sideload-14-removed-from-home",
            lambda s: SIDELOAD_LABEL not in s[0] and layout.A in s[0],
        )
        layout.profiles_menu()
        layout.choose("Undo last change")
        tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "undid omit-shown profile")
        layout.observe(
            "sideload-15-undo-restored-slot",
            lambda s: layout.order(s, SIDELOAD_LABEL, layout.A),
        )

        # 7. Press KEYCODE_MENU on focused sideload tile on Home -> verify system App info -> Back restores exact Home focus.
        tv.seek_home_tile(SIDELOAD_LABEL)
        tv.press("KEYCODE_MENU")
        info_act = tv.wait_for(app_info_foreground, bool, "system App info from Home KEYCODE_MENU")
        print("Home KEYCODE_MENU opened App info:", info_act, flush=True)
        tv.press("KEYCODE_BACK")
        layout.observe("sideload-16-home-menu-return", lambda s: s[1] == [SIDELOAD_LABEL])

        # 8. Open All apps, step Right twice to APP_INFO, press OK -> system App info -> Back restores exact (row, APP_INFO).
        hidden.open_all_apps_from_home()
        hidden.seek_all_apps(SIDELOAD_APP_DESC)
        tv.press("KEYCODE_DPAD_RIGHT")
        hidden.wait_all_apps("sideload-17-vis-col", lambda s: s["focused"] == f"{SIDELOAD_LABEL}: ✓ On Home")
        tv.press("KEYCODE_DPAD_RIGHT")
        info_state = hidden.wait_all_apps("sideload-18-info-col", lambda s: s["focused"] == f"{SIDELOAD_LABEL}: App info")
        pos_before_uninstall, total_before_uninstall = hidden.parse_counter(info_state["counter"])

        tv.press("KEYCODE_DPAD_CENTER")
        info_act2 = tv.wait_for(app_info_foreground, bool, "system App info from All apps APP_INFO column")
        print("All apps APP_INFO column opened App info:", info_act2, flush=True)
        tv.press("KEYCODE_BACK")
        hidden.wait_all_apps("sideload-19-back-to-info-col", lambda s: s["focused"] == f"{SIDELOAD_LABEL}: App info")

        # 9. Uninstall while inside App info -> return to All apps without crash, fixture gone, focus clamped to neighbor in APP_INFO.
        tv.press("KEYCODE_DPAD_CENTER")
        tv.wait_for(app_info_foreground, bool, "system App info before uninstall")
        tv.adb("uninstall", SIDELOAD_PKG)
        # Android TV Settings auto-finishes AppManagementActivity asynchronously when its target package is uninstalled.
        # Wait for automatic return first so we never send a spurious Back to AllAppsScreen.
        deadline = time.monotonic() + 10.0
        while time.monotonic() < deadline and tv.resumed_activity() != hidden.ALL_APPS_ACTIVITY:
            time.sleep(0.5)
        if tv.resumed_activity() != hidden.ALL_APPS_ACTIVITY:
            tv.press("KEYCODE_BACK")
        expected_pos = min(pos_before_uninstall, total_before_uninstall - 1)
        expected_total = total_before_uninstall - 1
        hidden.wait_all_apps(
            "sideload-20-uninstalled-neighbor-clamp",
            lambda s: s["focused"] is not None
            and s["focused"].endswith(": App info")
            and SIDELOAD_LABEL not in s["focused"]
            and SIDELOAD_APP_DESC not in s["descs"]
            and hidden.parse_counter(s["counter"]) == (expected_pos, expected_total),
        )
        print(
            "Sideload discovery, hybrid suppression, icon-plate tile, v3 shown round-trip, "
            "Menu/App info launch, and uninstall neighbor clamp verified.",
            flush=True,
        )
    except BaseException as error:
        failure = error
        raise
    finally:
        try:
            tv.adb("install", "-r", SIDELOAD_APK)
            # Reinstall the fixture, but leave the UI alone if a hierarchy read may still be running.
            if not isinstance(failure, tv.HierarchyCleanupUnconfirmed):
                # Reset layout back to clean default so downstream suites start cleanly.
                layout.restart()
                layout.profiles_menu()
                layout.choose("Reset to default layout")
                layout.profile_case("sideload-cleanup-reset", lambda s: [t.lower() for t in s["focused"]] == ["cancel"])
                layout.applies()
                tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "clean reset after sideload suite")
        except Exception as cleanup_error:
            if failure is None:
                raise
            print(f"Sideload cleanup failed: {cleanup_error}", file=sys.stderr)


if __name__ == "__main__":
    assert tv.adb("emu", "avd", "name").splitlines()[0] == os.environ["PILOT_TEST_AVD"]
    run()
