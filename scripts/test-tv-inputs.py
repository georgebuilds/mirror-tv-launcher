#!/usr/bin/env python3
"""End-to-end Android TV emulator journey for Hardware TV Inputs on Home, All apps, and v3 custom labels."""
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import time

spec_layout = importlib.util.spec_from_file_location("layout", Path(__file__).with_name("test-tv-layout.py"))
layout = importlib.util.module_from_spec(spec_layout)
spec_layout.loader.exec_module(layout)
tv = layout.tv

spec_hidden = importlib.util.spec_from_file_location("hidden", Path(__file__).with_name("test-tv-hidden-apps.py"))
hidden = importlib.util.module_from_spec(spec_hidden)
spec_hidden.loader.exec_module(hidden)

spec_lan = importlib.util.spec_from_file_location("lan", Path(__file__).with_name("test-tv-lan-transfer.py"))
lan = importlib.util.module_from_spec(spec_lan)
spec_lan.loader.exec_module(lan)

FIXTURE_INPUTS_FILE = "files/debug-tv-inputs.json"
INPUT_FIXTURE_ACTIVITY = tv.FIXTURE + "/.TvInputFixtureScreen"

RAW_HDMI1 = f"{tv.FIXTURE}/.Hdmi1/HW1"
RAW_HDMI2 = f"{tv.FIXTURE}/.Hdmi2/HW2"
RAW_TUNER = f"{tv.FIXTURE}/.Tuner/T0"

ID_HDMI1 = f"input:{RAW_HDMI1}"
ID_HDMI2 = f"input:{RAW_HDMI2}"
ID_TUNER = f"input:{RAW_TUNER}"
ID_ABSENT_INPUT = "input:com.oem/.Hdmi4/HW8"

DEBUG_FIXTURE_PAYLOAD = [
    {"id": RAW_HDMI1, "type": "hdmi", "label": "HDMI 1", "passthrough": True},
    {"id": RAW_HDMI2, "type": "hdmi", "label": "HDMI 2", "passthrough": True},
    {"id": RAW_TUNER, "type": "tuner", "label": "TV Tuner", "passthrough": False},
]


def push_debug_inputs(payload):
    content = json.dumps(payload, indent=2).encode("utf-8")
    subprocess.run(
        [
            "adb",
            "shell",
            "-T",
            f"run-as {tv.PILOT} sh -c 'cat > files/debug-tv-inputs.tmp && mv files/debug-tv-inputs.tmp {FIXTURE_INPUTS_FILE}'",
        ],
        input=content,
        check=True,
        timeout=60,
    )


def clear_debug_inputs():
    subprocess.run(
        ["adb", "shell", f"run-as {tv.PILOT} rm -f {FIXTURE_INPUTS_FILE} files/debug-tv-inputs.tmp"],
        check=False,
        timeout=30,
    )


def move_mode_for(tile_label):
    def predicate(state):
        return any(x.startswith("Moving " + tile_label) for x in state[0]) and state[1] == [tile_label]

    return predicate


def hold_and_release_tile(name, tile_label):
    predicate = move_mode_for(tile_label)
    if int(tv.adb("shell", "getprop", "ro.build.version.sdk")) >= 36:
        with subprocess.Popen(
            ["adb", "shell", "input", "dpad", "keyevent", "--duration", "12000", "KEYCODE_DPAD_CENTER"]
        ) as key:
            layout.observe(name, predicate)
            assert key.poll() is None, "Hold ended before the move-mode observation"
            assert key.wait(timeout=30) == 0
        return
    tv.adb("emu", "event", "send", "1:232:1", "0:0:0")
    try:
        layout.observe(name, predicate)
        tv.adb("emu", "event", "send", "1:232:2", "0:0:0", "1:232:2", "0:0:0")
    finally:
        tv.adb("emu", "event", "send", "1:232:0", "0:0:0")


def tv_input_fixture_has_focus(expected_substrings):
    texts = [
        node.get("text") or ""
        for node in tv.window_nodes()
        if node.get("package") == tv.FIXTURE and node.get("text")
    ]
    joined = "\n".join(texts)
    if "TV Input Fixture open" not in joined:
        return False
    if not all(sub in joined for sub in expected_substrings):
        return False
    return any(
        "mCurrentFocus=" in line and f"{tv.FIXTURE}/" in line
        for line in tv.adb("shell", "dumpsys", "window").splitlines()
    )


def launch_input_and_verify_return(tile_label, expected_substrings):
    tv.seek_home_tile(tile_label)
    tv.press("KEYCODE_DPAD_CENTER")
    tv.wait_for(tv.resumed_activity, lambda a: a == INPUT_FIXTURE_ACTIVITY, f"{tile_label} launched")
    tv.wait_for(
        lambda: tv_input_fixture_has_focus(expected_substrings),
        bool,
        f"{tile_label} fixture window rendered with {expected_substrings}",
    )
    tv.press("KEYCODE_BACK")
    tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, f"Back from {tile_label}")
    tv.wait_for(tv.selected_row, lambda v: v == tile_label, f"{tile_label} restored on Back")
    time.sleep(0.5)
    confirmed = tv.selected_row()
    assert confirmed == tile_label and tv.resumed_activity() == layout.PILOT_ACTIVITY, (
        f"Focus did not persist on {tile_label}: {confirmed!r}"
    )


def run():
    layout.EVIDENCE.mkdir(parents=True, exist_ok=True)
    try:
        # 1. Clean 0-input baseline: zero TV INPUTS header and baseline Home hint.
        clear_debug_inputs()
        layout.restart()
        layout.observe(
            "inputs-00-zero-home",
            lambda s: s[1] == [tv.SETTINGS_ROW] and "OK opens an app. Hold OK to move it. Menu opens App info." in s[0],
        )
        hidden.open_all_apps_from_home()
        zero_all_apps = hidden.wait_all_apps(
            "inputs-01-zero-all-apps",
            lambda s: s["focused"] is not None and "TV INPUTS" not in s["texts"] and "inputs" not in s["summary"],
        )
        assert "APPS" not in zero_all_apps["texts"], zero_all_apps
        tv.press("KEYCODE_BACK")
        tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "Back from zero-input All apps")

        # 2. Push debug-tv-inputs.json -> verify discovery on Home & All apps.
        push_debug_inputs(DEBUG_FIXTURE_PAYLOAD)
        layout.restart()
        layout.observe(
            "inputs-02-discovered-home",
            lambda s: s[1] == [tv.SETTINGS_ROW] and "OK opens an app or input. Hold OK to move it. Menu opens App info." in s[0],
        )
        hidden.open_all_apps_from_home()
        hidden.wait_all_apps(
            "inputs-03-all-apps-sections",
            lambda s: "TV INPUTS" in s["texts"]
            and "APPS" in s["texts"]
            and "3 inputs" in s["summary"]
            and "HDMI 1" in s["descs"]
            and "HDMI 2" in s["descs"]
            and "TV Tuner" in s["descs"],
        )
        tv.press("KEYCODE_BACK")
        tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "Back from populated All apps")

        # Seed deterministic order: [A, HDMI 1, HDMI 2, TV Tuner, B] so slots 0..4 are all on page 1.
        layout.profiles_menu()
        layout.export()
        seed = {
            "version": 1,
            "home": {
                "order": [layout.ID_A, ID_HDMI1, ID_HDMI2, ID_TUNER, layout.ID_B],
                "hidden": [],
            },
        }
        layout.push_profile(json.dumps(seed))
        layout.preview(
            "inputs-04-seed-preview",
            lambda s: any("1. " + layout.A in t and "2. HDMI 1" in t and "3. HDMI 2" in t for t in s["visible"]),
        )
        layout.applies()
        tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "seeded inputs order")
        layout.restart()
        layout.observe(
            "inputs-05-seeded-home",
            lambda s: layout.order(s, layout.A, "HDMI 1")
            and layout.order(s, "HDMI 1", "HDMI 2")
            and layout.order(s, "HDMI 2", "TV Tuner"),
        )

        # 3. Hold-OK move HDMI 1 to slot 1 -> Cancel -> Hold-OK -> Move -> Save -> Restart persists.
        tv.seek_home_tile("HDMI 1")
        hold_and_release_tile("inputs-06-held", "HDMI 1")
        tv.press("KEYCODE_DPAD_LEFT")
        layout.observe(
            "inputs-07-moved-draft",
            lambda s: move_mode_for("HDMI 1")(s) and layout.order(s, "HDMI 1", layout.A),
        )
        tv.press("KEYCODE_BACK")
        layout.observe(
            "inputs-08-move-canceled",
            lambda s: layout.order(s, layout.A, "HDMI 1") and s[1] == ["HDMI 1"] and not move_mode_for("HDMI 1")(s),
        )
        hold_and_release_tile("inputs-09-held-again", "HDMI 1")
        tv.press("KEYCODE_DPAD_LEFT")
        layout.observe(
            "inputs-10-before-save",
            lambda s: move_mode_for("HDMI 1")(s) and layout.order(s, "HDMI 1", layout.A),
        )
        tv.press("KEYCODE_DPAD_CENTER")
        layout.observe(
            "inputs-11-saved",
            lambda s: layout.order(s, "HDMI 1", layout.A) and s[1] == ["HDMI 1"] and not move_mode_for("HDMI 1")(s),
        )
        layout.restart()
        layout.observe("inputs-12-restarted-order", lambda s: layout.order(s, "HDMI 1", layout.A))

        # 4. Launch HDMI 1 (passthrough URI) & TV Tuner (Channels.CONTENT_URI + EXTRA_INPUT_ID), Back restores focus across 2 dumps.
        launch_input_and_verify_return("HDMI 1", ["content://android.media.tv/passthrough/"])
        launch_input_and_verify_return("TV Tuner", ["content://android.media.tv/channel", RAW_TUNER])

        # 5. All apps Hide HDMI 2 -> Home footer "· 1 hidden" -> launch hidden HDMI 2 -> Back restores row -> Undo restores slot.
        opened_all_apps = hidden.open_all_apps_from_home()
        baseline_hidden = hidden.parse_hidden_count(opened_all_apps["summary"]) or 0
        hidden.seek_all_apps("HDMI 2")
        tv.press("KEYCODE_DPAD_RIGHT")
        hidden.wait_all_apps("inputs-13-hdmi2-vis", lambda s: s["focused"] == "HDMI 2: ✓ On Home")
        tv.press("KEYCODE_DPAD_CENTER")
        hidden.wait_all_apps(
            "inputs-14-hdmi2-hidden",
            lambda s: s["focused"] == "HDMI 2: ○ Hidden"
            and s["status"] == "HDMI 2 hidden from Home."
            and hidden.parse_hidden_count(s["summary"]) == baseline_hidden + 1,
        )
        tv.press("KEYCODE_BACK")
        layout.observe(
            "inputs-15-home-hdmi2-hidden",
            lambda s: s[1] == [tv.ALL_APPS_ROW]
            and "HDMI 2" not in s[0]
            and "HDMI 1" in s[0]
            and any("· 1 hidden" in t for t in s[0]),
        )
        tv.press("KEYCODE_DPAD_CENTER")
        hidden.wait_all_apps("inputs-16-reopen-all-apps", lambda s: s["focused"] is not None)
        hidden.seek_all_apps("HDMI 2")
        hidden.wait_all_apps("inputs-17-hdmi2-still-hidden", lambda s: "HDMI 2: ○ Hidden" in s["descs"])
        tv.press("KEYCODE_DPAD_CENTER")
        tv.wait_for(tv.resumed_activity, lambda a: a == INPUT_FIXTURE_ACTIVITY, "hidden HDMI 2 launched")
        tv.wait_for(
            lambda: tv_input_fixture_has_focus(["content://android.media.tv/passthrough/"]),
            bool,
            "hidden HDMI 2 fixture window rendered",
        )
        tv.press("KEYCODE_BACK")
        hidden.wait_all_apps("inputs-18-back-to-hdmi2-row", lambda s: s["focused"] == "HDMI 2")
        tv.press("KEYCODE_BACK")
        tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "Back to Home before Undo")
        layout.profiles_menu()
        layout.choose("Undo last change")
        tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "Undo restored HDMI 2")
        layout.observe(
            "inputs-19-undo-restored-hdmi2",
            lambda s: layout.order(s, "HDMI 1", "HDMI 2") and all("hidden" not in t for t in s[0]),
        )

        # 6. Export v1 (verify "items" omitted) -> import v1 with custom labels via transfer file (Preview + See on Home + Cancel)
        #    and then via LAN profile transfer (Preview + Apply + Restart + Undo + re-export omits "items").
        layout.profiles_menu()
        exported = layout.export()
        assert "items" not in exported, f"Empty items must be omitted on export: {exported}"
        assert ID_HDMI1 in exported["home"]["order"] and ID_TUNER in exported["home"]["order"], exported

        edited_with_labels = dict(
            exported,
            items={
                ID_HDMI1: {"label": "PS5"},
                ID_TUNER: {"label": "Antenna TV"},
                ID_ABSENT_INPUT: {"label": "Retro"},
            },
        )
        layout.push_profile(json.dumps(edited_with_labels, indent=2))
        layout.preview(
            "inputs-20-labels-diff-preview",
            lambda s: any(
                "• Custom labels: 0 -> 3" in t
                and "Set label: HDMI 1 -> PS5" in t
                and "Set label: TV Tuner -> Antenna TV" in t
                and f"Set label (unavailable): {ID_ABSENT_INPUT} -> Retro" in t
                and "1. PS5 · HDMI 1" in t
                for t in s["visible"]
            ),
        )
        tv.press("KEYCODE_DPAD_LEFT")
        layout.profile_case("inputs-21-see-on-home-focus", lambda s: [t.lower() for t in s["focused"]] == ["see on home"])
        tv.press("KEYCODE_DPAD_CENTER")
        tv.wait_for(
            layout.snapshot,
            lambda s: any("Preview only." in t for t in s[0])
            and "PS5" in s[0]
            and "HDMI 1" in s[0]
            and "Antenna TV" in s[0]
            and "TV Tuner" in s[0],
            "inputs-22-see-on-home-labels",
        )
        tv.press("KEYCODE_BACK")
        layout.profile_case("inputs-23-back-to-review", lambda s: [t.lower() for t in s["focused"]] == ["see on home"])
        tv.press("KEYCODE_DPAD_RIGHT")
        layout.profile_case("inputs-24-back-to-cancel", lambda s: [t.lower() for t in s["focused"]] == ["cancel"])
        tv.press("KEYCODE_DPAD_CENTER")
        layout.profile_case(
            "inputs-25-canceled-file-preview",
            lambda s: "Preview layout" not in s["visible"] and bool(s["selected"]),
        )

        # Round-trip the custom labels profile through LAN profile transfer and Apply.
        layout.choose("Edit on your phone")
        bind_ip, port, code = lan.wait_for_lan_session()
        host_header = f"{bind_ip}:{port}"
        local_port = lan.adb_forward(port)
        try:
            status, _, profile_text = lan.request(
                local_port,
                host_header,
                "GET",
                "/profile.json",
                headers={"X-Mirror-Code": code},
            )
            assert status == 200, status
            lan_exported = json.loads(profile_text)
            assert "items" not in lan_exported, lan_exported
            lan_payload = dict(
                lan_exported,
                items={
                    ID_HDMI1: {"label": "PS5"},
                    ID_TUNER: {"label": "Antenna TV"},
                    ID_ABSENT_INPUT: {"label": "Retro"},
                },
            )
            status, _, ok_body = lan.request(
                local_port,
                host_header,
                "POST",
                "/profile.json",
                headers={"X-Mirror-Code": code, "Content-Type": "application/json"},
                body=json.dumps(lan_payload),
            )
            assert status == 200 and json.loads(ok_body)["ok"] is True, (status, ok_body)
            lan.assert_socket_closed(local_port, host_header)
        finally:
            lan.adb_forward_remove(local_port)

        layout.profile_case(
            "inputs-26-lan-labels-preview",
            lambda s: [t.lower() for t in s["focused"]] == ["cancel"]
            and any("• Custom labels: 0 -> 3" in t and "Set label: HDMI 1 -> PS5" in t for t in s["visible"]),
        )
        layout.applies()
        tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "applied LAN labels profile")
        layout.restart()
        layout.observe(
            "inputs-27-persisted-custom-labels",
            lambda s: "PS5" in s[0]
            and "HDMI 1" in s[0]
            and "Antenna TV" in s[0]
            and "TV Tuner" in s[0],
        )
        tv.seek_home_tile("PS5")
        layout.capture("mirror-tv-inputs-home")

        # Undo restores default labels and omits "labels" on subsequent export.
        layout.profiles_menu()
        layout.choose("Undo last change")
        tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "undid custom labels")
        layout.observe(
            "inputs-28-undo-default-labels",
            lambda s: "HDMI 1" in s[0] and "TV Tuner" in s[0] and "PS5" not in s[0],
        )
        layout.profiles_menu()
        after_undo_export = layout.export()
        assert "items" not in after_undo_export, after_undo_export
        tv.press("KEYCODE_BACK")
        tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "returned to Home after Undo export")
        print(
            "Hardware TV inputs discovery, Hold-OK reorder, ACTION_VIEW launch/return, All apps Hide/Show, custom labels, LAN transfer, and Undo verified.",
            flush=True,
        )
    finally:
        clear_debug_inputs()
        # Reset layout cleanly so subsequent emulator tests start with clean default profile and 0 inputs.
        try:
            layout.restart()
            layout.profiles_menu()
            layout.choose("Reset to default layout")
            layout.profile_case("inputs-cleanup-reset", lambda s: [t.lower() for t in s["focused"]] == ["cancel"])
            layout.applies()
            tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "cleanup reset applied")
        except Exception as exc:
            print(f"Warning during cleanup reset: {exc}", flush=True)


if __name__ == "__main__":
    assert tv.adb("emu", "avd", "name").splitlines()[0] == os.environ["PILOT_TEST_AVD"]
    run()
