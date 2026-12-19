#!/usr/bin/env python3
"""Remote acceptance journeys on a named disposable Android TV emulator."""
import importlib.util
import json
import os
from pathlib import Path
import re
import sys
import subprocess

spec = importlib.util.spec_from_file_location("tv_return", Path(__file__).with_name("test-tv-app-return.py"))
tv = importlib.util.module_from_spec(spec)
spec.loader.exec_module(tv)
A = tv.FIXTURE_ROW
B = "TV Pilot Second Fixture"
EVIDENCE = Path(os.environ.get("PILOT_EVIDENCE", "build/tv-evidence"))
PILOT_ACTIVITY = tv.PILOT + "/.HomeScreen"


def snapshot():
    nodes = list(tv.window_nodes())
    labels = [n.get("text") or n.get("content-desc") for n in nodes if n.get("package") == tv.PILOT
              and (n.get("text") or n.get("content-desc"))]
    focus = [n.get("content-desc") for n in nodes if n.get("package") == tv.PILOT
             and n.get("focused") == "true" and n.get("content-desc")]
    return labels, focus


def observe(name, predicate):
    state = tv.wait_for(snapshot, predicate, name)
    report = {"case": name, "visible": state[0], "selected": state[1], "activity": tv.resumed_activity()}
    assert report["activity"] == PILOT_ACTIVITY, report
    print(json.dumps(report), flush=True)
    (EVIDENCE / (name + ".json")).write_text(json.dumps(report, indent=2) + "\n")
    return state


def capture(name):
    with (EVIDENCE / (name + ".png")).open("wb") as image:
        subprocess.run(["adb", "exec-out", "screencap", "-p"], stdout=image, check=True, timeout=30)


def profile_rows():
    nodes = list(tv.window_nodes())
    rows = []
    selected = None
    for node in nodes:
        if node.get("package") == tv.PILOT and node.get("focusable") == "true":
            texts = [child.get("text") for child in node.iter("node") if child.get("text")]
            if texts:
                rows.append(texts[0])
        if node.get("package") == tv.PILOT and node.get("selected") == "true" and node.get("text"):
            selected = node.get("text")
    return rows, selected


PROFILE_ORDER = [
    "Edit on your phone",
    "Theme",
    "Mode",
    "Font",
    "Tile corners",
    "Tile shadow",
    "Tile labels",
    "Rest screen now",
    "Ambient timer",
    "Ambient display",
    "Export transfer file",
    "Preview transfer file",
    "Export with file picker",
    "Preview with file picker",
    "Undo last change",
    "Reset to default layout",
]


def seek_profile_action(label):
    for _ in range(25):
        rows, selected = tv.wait_for(
            profile_rows,
            lambda state: state[1] is not None and bool(state[0]),
            "selected profile action",
        )
        if selected == label:
            return
        if label in rows and selected in rows:
            distance = rows.index(label) - rows.index(selected)
            key = "KEYCODE_DPAD_DOWN" if distance > 0 else "KEYCODE_DPAD_UP"
            tv.adb("shell", "input", "keyevent", *([key] * abs(distance)))
            tv.wait_for(screen, lambda current: current["selected"] == [label], label)
            return
        want = PROFILE_ORDER.index(label) if label in PROFILE_ORDER else len(PROFILE_ORDER)
        have = PROFILE_ORDER.index(selected) if selected in PROFILE_ORDER else len(PROFILE_ORDER)
        key = "KEYCODE_DPAD_UP" if want < have else "KEYCODE_DPAD_DOWN"
        step = max(1, min(abs(want - have) - 1, 5))
        tv.adb("shell", "input", "keyevent", *([key] * step))
    raise AssertionError(f"Could not focus profile row {label!r}")


def has_profile_action(label):
    seek_profile_action("Reset to default layout")
    rows, _ = profile_rows()
    return label in rows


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


def hold_and_release(name):
    if int(tv.adb("shell", "getprop", "ro.build.version.sdk")) >= 36:
        # Recent TV images use a PC keyboard. Inject the Android remote key directly.
        with subprocess.Popen(["adb", "shell", "input", "dpad", "keyevent", "--duration", "60000",
                               "KEYCODE_DPAD_CENTER"]) as key:
            observe(name, move_mode)
            assert key.poll() is None, "Hold ended before the move-mode observation"
            assert key.wait(timeout=100) == 0
        return
    # The TV AVD keyboard uses qwerty.kl, which maps scan code 232 to DPAD_CENTER.
    tv.adb("emu", "event", "send", "1:232:1", "0:0:0")
    try:
        observe(name, move_mode)
        tv.adb("emu", "event", "send", "1:232:2", "0:0:0", "1:232:2", "0:0:0")
    finally:
        tv.adb("emu", "event", "send", "1:232:0", "0:0:0")


def move_mode(state):
    return any(x.startswith("Moving " + A) for x in state[0]) and state[1] == [A]


def reorder():
    tv.adb("shell", "logcat", "-b", "events", "-c")
    restart()
    profiles_menu()
    export()  # Create the transfer folder through the same action used on a TV.
    push_profile(json.dumps({"version": 1, "home": {"order": [ID_A, ID_B]}}))
    preview("legacy-order-seed", lambda s: any(f"1. {A}" in line for line in s["visible"]))
    applies()
    tv.wait_for(tv.resumed_activity, lambda a: a == PILOT_ACTIVITY, "legacy file applied")
    tv.seek_home_tile(A)
    observe("01-before", lambda s: order(s, A, B) and s[1] == [A])
    capture("mirror-lumen-grid")
    hold_and_release("02-held")
    observe("03-released", move_mode)
    tv.press("KEYCODE_DPAD_RIGHT")
    observe("04-moved", lambda s: move_mode(s) and order(s, B, A))
    tv.press("KEYCODE_BACK")
    observe("05-cancel", lambda s: order(s, A, B) and s[1] == [A] and not move_mode(s))
    hold_and_release("06-held-again")
    tv.press("KEYCODE_DPAD_RIGHT")
    observe("07-before-save", lambda s: move_mode(s) and order(s, B, A))
    tv.press("KEYCODE_DPAD_CENTER")
    observe("08-saved", lambda s: order(s, B, A) and s[1] == [A] and not move_mode(s))
    restart()
    tv.seek_home_tile(A)
    observe("09-reopened", lambda s: order(s, B, A) and s[1] == [A])
    assert launch_count() == 0
    tv.press("KEYCODE_DPAD_CENTER")
    tv.wait_for(tv.fixture_has_input_focus, bool, "fixture screen has input focus")
    tv.press("KEYCODE_BACK")
    observe("10-return", lambda s: order(s, B, A) and s[1] == [A])
    assert launch_count() == 1
    (EVIDENCE / "launch-count.txt").write_text("Before short OK: 0\nAfter short OK and Back: 1\n")


PROFILE_ACTIVITY = tv.PILOT + "/.ProfileScreen"
ID_A = tv.FIXTURE + "/" + tv.FIXTURE + ".FixtureScreen"
ID_B = tv.FIXTURE + "/" + tv.FIXTURE + ".SecondFixture"


def screen():
    nodes = list(tv.window_nodes())
    return {
        "visible": [n.get("text") for n in nodes if n.get("text") and n.get("package") == tv.PILOT],
        "focused": [n.get("text") for n in nodes if n.get("focused") == "true" and n.get("text")],
        "selected": [n.get("text") for n in nodes if n.get("selected") == "true" and n.get("text")],
    }


def profile_case(name, predicate):
    state = tv.wait_for(screen, predicate, name)
    state["activity"] = tv.resumed_activity()
    assert state["activity"] == PROFILE_ACTIVITY
    print(name, json.dumps(state), flush=True)
    (EVIDENCE / (name + ".json")).write_text(json.dumps(state, indent=2) + "\n")
    return state


def profiles_menu(columns=3):
    tv.seek_home_tile("Layout profile", columns=columns)
    tv.press("KEYCODE_DPAD_CENTER")
    profile_case("profile-menu", lambda s: s["selected"] == ["Theme"])


def choose(label):
    seek_profile_action(label)
    tv.press("KEYCODE_DPAD_CENTER")


def pull(name):
    return tv.adb("exec-out", "run-as", tv.PILOT, "cat", name)


def push_profile(content):
    subprocess.run(["adb", "shell", "-T", f"run-as {tv.PILOT} sh -c 'cat > files/import.tmp && mv files/import.tmp files/layout-import.json'"],
                   input=content.encode("utf-8"), check=True, timeout=60)


def export():
    choose("Export transfer file")
    profile_case("exported", lambda s: "Exported layout-export.json" in s["visible"])
    return json.loads(pull("files/layout-export.json"))


def preview(name, expected):
    choose("Preview transfer file")
    return profile_case(name, lambda s: expected(s) and [t.lower() for t in s["focused"]] == ["cancel"])


def applies():
    tv.press("KEYCODE_DPAD_RIGHT")
    profile_case("apply-focused", lambda s: [t.lower() for t in s["focused"]] == ["apply"])
    tv.press("KEYCODE_DPAD_CENTER")


def profiles():
    restart()
    profiles_menu()
    before = export()
    (EVIDENCE / "layout-export.json").write_text(json.dumps(before, indent=2) + "\n")
    saved = pull("shared_prefs/layout.xml")
    ids = before["home"]["order"]
    assert ids.index(ID_B) < ids.index(ID_A)
    missing = "com.example.absent/com.example.absent.Entry"
    edited = {
        "version": 1,
        "home": {"order": [ID_A, ID_B, missing]},
        "appearance": {"theme": "hearth", "colorMode": "light", "layout": "list", "railPosition": "right"},
    }
    content = json.dumps(edited, indent=2)
    (EVIDENCE / "layout-edited.json").write_text(content + "\n")
    push_profile(content)

    def full_preview(s):
        return any(
            f"1. {A}" in t and f"2. {B}" in t
            and "Theme: Lumen -> Hearth" in t
            and "Mode: Dark -> Light" in t
            and "Layout: Grid -> List" in t
            and "Rail: Left -> Right" in t
            for t in s["visible"]
        )

    preview("11-preview", full_preview)
    assert saved == pull("shared_prefs/layout.xml")
    tv.press("KEYCODE_DPAD_LEFT")
    profile_case("see-on-home-focused", lambda s: [t.lower() for t in s["focused"]] == ["see on home"])
    tv.press("KEYCODE_DPAD_CENTER")
    profile_case("full-home-preview", lambda s: any("Preview only." in t for t in s["visible"]))
    capture("mirror-hearth-light-preview")
    tv.press("KEYCODE_DPAD_CENTER")
    profile_case("preview-blocks-launch", lambda s: any("Preview only." in t for t in s["visible"]))
    assert saved == pull("shared_prefs/layout.xml")
    tv.press("KEYCODE_BACK")
    profile_case("back-to-review", lambda s: [t.lower() for t in s["focused"]] == ["see on home"])
    tv.press("KEYCODE_DPAD_RIGHT")
    profile_case("back-to-cancel", lambda s: [t.lower() for t in s["focused"]] == ["cancel"])
    tv.press("KEYCODE_DPAD_CENTER")
    profile_case("12-canceled", lambda s: "Preview layout" not in s["visible"] and bool(s["selected"]))
    assert saved == pull("shared_prefs/layout.xml")
    preview("13-before-apply", full_preview)
    applies()
    tv.wait_for(tv.resumed_activity, lambda a: a == PILOT_ACTIVITY, "applied layout on Home")
    restart()
    tv.seek_home_tile(B, columns=1)
    observe("14-applied", lambda s: order(s, A, B) and s[1] == [B])
    capture("mirror-hearth-light-list")
    profiles_menu(columns=1)
    after = export()
    assert after["home"]["order"] == [ID_A, ID_B, missing] + [i for i in ids if i not in (ID_A, ID_B)]
    app_after = after["appearance"]
    assert (after["version"], app_after["theme"], app_after["colorMode"], app_after["layout"]) == (1, "hearth", "light", "list")
    assert app_after["railPosition"] == "right"
    applied = pull("shared_prefs/layout.xml")
    for name, bad in [("truncated", '{"version":1,"home":{"order":['),
                      ("version", '{"version":5,"home":{"order":[]}}'),
                      ("bad-escape", r'{"ver\sion":1,"home":{"order":[]}}'),
                      ("duplicate", json.dumps({"version": 1, "home": {"order": [ID_A, ID_A]}}))]:
        push_profile(bad)
        choose("Preview transfer file")
        profile_case("invalid-" + name, lambda s: any(t.startswith("Profile error:") for t in s["visible"]))
        assert applied == pull("shared_prefs/layout.xml")

    push_profile(content)
    preview("15-before-catalog-change", lambda s: any(f"1. {A}" in t and f"2. {B}" in t for t in s["visible"]))
    tv.adb("uninstall", tv.FIXTURE)
    try:
        applies()
        profile_case("16-refreshed-preview", lambda s:
                     "Apps or profile changed. Review again." in s["visible"]
                     and [t.lower() for t in s["focused"]] == ["cancel"]
                     and any(ID_A in t and ID_B in t for t in s["visible"])
                     and all(A not in t and B not in t for t in s["visible"]))
        tv.press("KEYCODE_BACK")
        assert applied == pull("shared_prefs/layout.xml")
    finally:
        tv.adb("install", "test-fixture/build/outputs/apk/debug/test-fixture-debug.apk")

    restart()
    profiles_menu()
    choose("Undo last change")
    tv.wait_for(tv.resumed_activity, lambda a: a == PILOT_ACTIVITY, "restored layout on Home")
    restart()
    tv.seek_home_tile(A)
    observe("17-undo-reopened", lambda s: order(s, B, A) and s[1] == [A])
    profiles_menu()
    assert export() == before
    assert not has_profile_action("Undo last change")

    # Couch quick-settings journey: Theme/Mode toggles -> Export -> Diff Preview -> Apply -> Undo.
    seek_profile_action("Theme")
    tv.press("KEYCODE_DPAD_CENTER")
    profile_case("18-theme-hearth", lambda s: "Theme set to Hearth." in s["visible"]
                 and "Hearth" in s["visible"])
    assert has_profile_action("Undo last change")
    seek_profile_action("Theme")
    tv.press("KEYCODE_DPAD_LEFT")
    profile_case("19-theme-back-to-start", lambda s: "Theme set to Lumen." in s["visible"]
                 and "Lumen" in s["visible"])
    assert not has_profile_action("Undo last change")
    seek_profile_action("Theme")
    tv.press("KEYCODE_DPAD_LEFT")
    profile_case("20-theme-wrap-filament", lambda s: "Theme set to Filament." in s["visible"]
                 and "Filament" in s["visible"])
    tv.press("KEYCODE_DPAD_RIGHT")
    profile_case("21-theme-wrap-lumen", lambda s: "Theme set to Lumen." in s["visible"])
    tv.press("KEYCODE_DPAD_RIGHT")
    profile_case("22-theme-hearth-again", lambda s: "Theme set to Hearth." in s["visible"])
    seek_profile_action("Mode")
    tv.press("KEYCODE_DPAD_CENTER")
    profile_case("23-mode-light", lambda s: "Mode set to Light." in s["visible"] and "Light" in s["visible"])
    capture("mirror-profile-hearth-light")
    quick_exported = export()
    assert (quick_exported["appearance"]["theme"], quick_exported["appearance"]["colorMode"]) == ("hearth", "light"), quick_exported

    glade_dark = json.loads(json.dumps(quick_exported))
    glade_dark["appearance"].update({"theme": "glade", "colorMode": "dark"})
    push_profile(json.dumps(glade_dark, indent=2))
    preview("24-diff-preview", lambda s: any(
        "Theme: Hearth -> Glade" in t and "Mode: Light -> Dark" in t and "Unchanged:" in t
        for t in s["visible"]
    ))
    applies()
    tv.wait_for(tv.resumed_activity, lambda a: a == PILOT_ACTIVITY, "applied glade dark on Home")
    profiles_menu()
    profile_case("25-glade-active", lambda s: "Glade" in s["visible"] and "Dark" in s["visible"])
    choose("Undo last change")
    tv.wait_for(tv.resumed_activity, lambda a: a == PILOT_ACTIVITY, "undid glade dark to hearth light")
    profiles_menu()
    restored_quick = export()
    assert (restored_quick["appearance"]["theme"], restored_quick["appearance"]["colorMode"]) == ("hearth", "light"), restored_quick
    assert not has_profile_action("Undo last change")

    # Return to default Lumen Dark so subsequent test suites start cleanly.
    seek_profile_action("Theme")
    tv.press("KEYCODE_DPAD_LEFT")
    profile_case("26-restore-lumen", lambda s: "Theme set to Lumen." in s["visible"])
    seek_profile_action("Mode")
    tv.press("KEYCODE_DPAD_RIGHT")
    profile_case("27-restore-dark", lambda s: "Mode set to Dark." in s["visible"])
    tv.press("KEYCODE_BACK")
    tv.wait_for(tv.resumed_activity, lambda a: a == PILOT_ACTIVITY, "returned to Home before restart")
    restart()
    observe("28-settings", lambda s: s[1] == [tv.SETTINGS_ROW])
    print("Complete exported order, appearance quick settings, diff preview and Undo verified.", flush=True)


def main():
    serial = os.environ.get("ANDROID_SERIAL", "")
    avd = os.environ["PILOT_TEST_AVD"]
    assert re.fullmatch("emulator-[0-9]+", serial) and tv.adb("emu", "avd", "name").splitlines()[0] == avd
    EVIDENCE.mkdir(parents=True, exist_ok=True)
    print(serial, avd, tv.adb("shell", "getprop", "ro.build.fingerprint"), flush=True)
    if sys.argv[1:] != ["--profiles-only"]:
        reorder()
    if sys.argv[1:] != ["--reorder-only"]:
        profiles()


if __name__ == "__main__":
    main()
