#!/usr/bin/env python3
"""Exercise pull-based Profile Sync across two emulator identities (tvName set and unset)."""
import importlib.util
import json
import os
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import subprocess
import threading
import time

spec = importlib.util.spec_from_file_location("layout", Path(__file__).with_name("test-tv-layout.py"))
layout = importlib.util.module_from_spec(spec)
spec.loader.exec_module(layout)
tv = layout.tv

SYNC_ROW_IDS = {
    "Sync source": f"{tv.PILOT}:id/profile_sync_source",
    "Sync now": f"{tv.PILOT}:id/profile_sync_now",
    "Review update": f"{tv.PILOT}:id/profile_sync_review",
    "Unsynced changes on this TV": f"{tv.PILOT}:id/profile_sync_unsynced",
    "Mode": f"{tv.PILOT}:id/profile_sync_mode",
    "Check every": f"{tv.PILOT}:id/profile_sync_interval",
    "Pause sync": f"{tv.PILOT}:id/profile_sync_pause",
    "Disconnect": f"{tv.PILOT}:id/profile_sync_disconnect",
}


class SyncFeed(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, format, *args):
        return

    def do_GET(self):
        self.server.requests.append((self.path, self.headers.get("If-None-Match")))
        assert self.path == "/fleet.json", self.path
        etag = self.server.etag
        if etag and self.headers.get("If-None-Match") == etag:
            self.send_response(304)
            self.send_header("ETag", etag)
            self.send_header("Content-Length", "0")
            self.send_header("Connection", "close")
            self.end_headers()
            return
        body = self.server.body.encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        if etag:
            self.send_header("ETag", etag)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Connection", "close")
        self.end_headers()
        self.wfile.write(body)


def push_sync_seed(payload: dict):
    data = json.dumps(payload).encode("utf-8")
    subprocess.run(
        [
            "adb",
            "shell",
            "-T",
            f"run-as {tv.PILOT} sh -c 'cat > files/debug-sync-seed.tmp && mv files/debug-sync-seed.tmp files/debug-sync-seed.json'",
        ],
        input=data,
        check=True,
        timeout=30,
    )


def is_layout_profile_tile(label):
    return label == "Layout profile" or (label is not None and label.startswith("Layout profile, "))


def is_control_tile(label):
    return label in (tv.SETTINGS_ROW, tv.ALL_APPS_ROW) or is_layout_profile_tile(label)


def open_profiles_menu(columns=3):
    labels, selected = tv.wait_for(tv.home_snapshot, lambda state: state[1] is not None, "focused Home tile")
    right_rail = bool(labels) and not is_control_tile(labels[0])
    if not is_layout_profile_tile(selected):
        if not is_control_tile(selected):
            apps = [label for label in labels if not is_control_tile(label)]
            index = apps.index(selected)
            if right_rail:
                steps = min(columns - index % columns, len(apps) - index)
                tv.adb("shell", "input", "keyevent", *(["KEYCODE_DPAD_RIGHT"] * steps))
            else:
                steps = index % columns + 1
                tv.adb("shell", "input", "keyevent", *(["KEYCODE_DPAD_LEFT"] * steps))
            tv.wait_for(tv.selected_row, lambda value: value == tv.SETTINGS_ROW, "Device settings focus")
            selected = tv.SETTINGS_ROW
        delta = 2 if selected == tv.SETTINGS_ROW else 1
        tv.adb("shell", "input", "keyevent", *(["KEYCODE_DPAD_DOWN"] * delta))
        tv.wait_for(tv.selected_row, is_layout_profile_tile, "Layout profile")
    tv.press("KEYCODE_DPAD_CENTER")
    layout.profile_case("profile-menu", lambda s: s["selected"] == ["Theme"])


def focus_row_by_id(resource_id: str):
    # Rows below (or above) the ScrollView fold are absent from the dump, so walk until one appears.
    key = "KEYCODE_DPAD_DOWN"
    previous = None
    stalled = 0
    for _ in range(60):
        nodes = [n for n in tv.window_nodes() if n.get("package") == tv.PILOT]
        focused = next(
            ((n.get("resource-id"), n.get("content-desc")) for n in nodes if n.get("focused") == "true"),
            None,
        )
        if focused and focused[0] == resource_id:
            return
        visible_ids = [n.get("resource-id") for n in nodes if n.get("focusable") == "true" and n.get("resource-id")]
        if focused and resource_id in visible_ids and focused[0] in visible_ids:
            delta = visible_ids.index(resource_id) - visible_ids.index(focused[0])
            step = "KEYCODE_DPAD_DOWN" if delta > 0 else "KEYCODE_DPAD_UP"
            tv.adb("shell", "input", "keyevent", *([step] * abs(delta)))
        else:
            # Focus that stops moving means the end of the list; search the other way.
            stalled = stalled + 1 if focused == previous else 0
            if stalled >= 3:
                key = "KEYCODE_DPAD_UP" if key == "KEYCODE_DPAD_DOWN" else "KEYCODE_DPAD_DOWN"
                stalled = 0
            tv.press(key)
        previous = focused
    raise AssertionError(f"Could not focus row {resource_id}")


def press_sync_now(server):
    focus_row_by_id(SYNC_ROW_IDS["Sync now"])
    before = len(server.requests)
    # Sync now ignores presses within 10 seconds of the previous manual pull, so press again if needed.
    for _ in range(3):
        tv.press("KEYCODE_DPAD_CENTER")
        deadline = time.monotonic() + 12
        while time.monotonic() < deadline:
            if len(server.requests) > before:
                return
            time.sleep(0.5)
    raise AssertionError(f"Sync now did not reach the feed: {server.requests!r}")


def click_dialog_button(label: str):
    # Long labels make AlertDialog stack its buttons vertically, so try both axes.
    for direction in ("RIGHT", "LEFT", "UP", "DOWN"):
        for _ in range(4):
            focused = [t.lower() for t in layout.screen()["focused"]]
            if label.lower() in focused:
                tv.press("KEYCODE_DPAD_CENTER")
                return
            tv.press(f"KEYCODE_DPAD_{direction}")
    raise AssertionError(f"Could not focus dialog button {label!r}")


def fleet_doc(revision: str, office_order: list[str], office_theme: str = "hearth") -> str:
    return json.dumps(
        {
            "version": 1,
            "meta": {"name": "household", "revision": revision},
            "home": {
                "order": [layout.ID_A, layout.ID_B],
                "hidden": [],
            },
            "appearance": {
                "theme": "lumen",
                "colorMode": "dark",
                "layout": "grid",
                "railPosition": "left",
            },
            "panels": [],
            "devices": [
                {
                    "id": "office",
                    "match": {"tvName": "office"},
                    "set": {
                        "home": {"order": office_order},
                        "appearance": {
                            "theme": office_theme,
                            "layout": "list",
                        },
                    },
                }
            ],
        },
        indent=2,
    )


def run(server):
    url = f"http://10.0.2.2:{server.server_port}/fleet.json"

    # Identity 1: tvName="office" matches the office overlay (B before A, list layout, hearth theme).
    server.body = fleet_doc("2026-12-18.1", [layout.ID_B, layout.ID_A], office_theme="hearth")
    server.etag = '"rev-1"'
    push_sync_seed(
        {
            "enabled": True,
            "mode": "auto",
            "intervalMinutes": 15,
            "clearLedger": True,
            "tvName": "office",
            "source": {"kind": "http", "url": url},
            "pullNow": True,
        }
    )
    layout.restart()
    layout.observe(
        "sync-first-staged-home-hint",
        lambda s: any("Update waiting" in text for text in s[0]),
    )
    open_profiles_menu()
    focus_row_by_id(SYNC_ROW_IDS["Review update"])
    tv.press("KEYCODE_DPAD_CENTER")
    layout.profile_case(
        "sync-first-review-office",
        lambda s: any("Profile: household" in line for line in s["visible"])
        and any("This TV: office" in line for line in s["visible"]),
    )
    click_dialog_button("Apply")
    layout.observe(
        "sync-office-applied",
        lambda s: layout.order(s, layout.B, layout.A),
    )

    # Clean commit 2 auto-applies without staging and swaps office order to A before B.
    server.body = fleet_doc("2026-12-18.2", [layout.ID_A, layout.ID_B], office_theme="hearth")
    server.etag = '"rev-2"'
    open_profiles_menu(columns=1)
    press_sync_now(server)
    layout.profile_case(
        "sync-auto-applied-status",
        lambda s: any("2026-12-18.2" in line for line in s["visible"])
        and "Review update" not in s["visible"],
    )

    # Couch edit while Profile Sync is On creates an unsynced override; conflicting remote stages 3 choices.
    layout.seek_profile_action("Theme")
    tv.press("KEYCODE_DPAD_RIGHT")
    layout.profile_case(
        "sync-unsynced-saved",
        lambda s: "Theme set to Glade. Saved on this TV (unsynced)." in s["visible"],
    )
    focus_row_by_id(SYNC_ROW_IDS["Unsynced changes on this TV"])
    layout.profile_case(
        "sync-unsynced-row-visible",
        lambda s: "Unsynced changes on this TV" in s["visible"],
    )
    # The remote theme must differ from both the applied Hearth and the couch Glade to conflict.
    server.body = fleet_doc("2026-12-18.3", [layout.ID_A, layout.ID_B], office_theme="filament")
    server.etag = '"rev-3"'
    press_sync_now(server)
    focus_row_by_id(SYNC_ROW_IDS["Review update"])
    layout.profile_case(
        "sync-conflict-staged",
        lambda s: "Review update" in s["visible"],
    )
    tv.press("KEYCODE_DPAD_CENTER")
    layout.profile_case(
        "sync-conflict-choices",
        # Dialog buttons are upper-cased by the platform theme.
        lambda s: {"use the repo version", "keep my changes on top", "not now"}
        <= {line.lower() for line in s["visible"]},
    )
    click_dialog_button("Use the repo version")
    layout.observe(
        "sync-conflict-resolved-home",
        lambda s: layout.order(s, layout.A, layout.B),
    )

    # Identity 2: tvName unset falls back to the base profile (grid layout, lumen theme).
    push_sync_seed(
        {
            "enabled": True,
            "mode": "auto",
            "intervalMinutes": 15,
            "clearLedger": True,
            "tvName": None,
            "source": {"kind": "http", "url": url},
            "pullNow": True,
        }
    )
    layout.restart()
    layout.observe(
        "sync-unset-staged-home-hint",
        lambda s: any("Update waiting" in text for text in s[0]),
    )
    open_profiles_menu()
    focus_row_by_id(SYNC_ROW_IDS["Review update"])
    tv.press("KEYCODE_DPAD_CENTER")
    layout.profile_case(
        "sync-unset-review-base",
        lambda s: any("This TV: base profile" in line for line in s["visible"]),
    )
    click_dialog_button("Apply")
    layout.observe(
        "sync-base-applied",
        lambda s: layout.order(s, layout.A, layout.B),
    )

    # Disconnect cleanly and restore the default profile for later journeys.
    open_profiles_menu()
    focus_row_by_id(SYNC_ROW_IDS["Disconnect"])
    tv.press("KEYCODE_DPAD_CENTER")
    click_dialog_button("Disconnect")
    layout.profile_case(
        "sync-disconnected",
        lambda s: "Profile Sync disconnected. Home layout unchanged." in s["visible"],
    )
    focus_row_by_id(SYNC_ROW_IDS["Sync source"])
    # Other rows also read "Not set", so check the source row itself.
    tv.wait_for(
        tv.focused_node,
        lambda node: node == (SYNC_ROW_IDS["Sync source"], "Sync source: Not set"),
        "cleared sync source",
    )
    layout.seek_profile_action("Reset to default layout")
    tv.press("KEYCODE_DPAD_CENTER")
    layout.profile_case("sync-reset-review", lambda s: [t.lower() for t in s["focused"]] == ["cancel"])
    layout.applies()
    tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "reset applied")


if __name__ == "__main__":
    assert tv.adb("emu", "avd", "name").splitlines()[0] == os.environ["PILOT_TEST_AVD"]
    with ThreadingHTTPServer(("127.0.0.1", 0), SyncFeed) as server:
        server.requests = []
        server.body = "{}"
        server.etag = None
        threading.Thread(target=server.serve_forever, daemon=True).start()
        try:
            run(server)
        finally:
            server.shutdown()
