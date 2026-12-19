#!/usr/bin/env python3
"""Exercise actual file review, Home lifecycle and LAN GETs on the disposable AVD."""
import importlib.util
import json
import os
import re
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import threading
import time

spec = importlib.util.spec_from_file_location("layout", Path(__file__).with_name("test-tv-layout.py"))
layout = importlib.util.module_from_spec(spec)
spec.loader.exec_module(layout)
tv = layout.tv
fixtures = Path("docs/knowledge/fixtures")


class Feed(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def do_GET(self):
        self.server.requests.append(self.path)
        assert self.path in ("/agenda.json", "/chips.json")
        assert not self.headers.get("Authorization")
        mode = self.server.mode
        if mode == "slow" and self.path == "/agenda.json":
            start = time.monotonic()
            self.send_response(200)
            self.send_header("Connection", "close")
            self.end_headers()
            try:
                for _ in range(120):
                    self.wfile.write(b" ")
                    time.sleep(.1)
            except OSError:
                self.server.closed_after = time.monotonic() - start
            return
        body = (fixtures / self.path[1:]).read_bytes()
        if self.path == "/agenda.json" and mode == "live":
            agenda = json.loads(body)
            for title in ("Sample project review", "Sample team update"):
                agenda["items"].append(dict(agenda["items"][0], title=title))
            body = json.dumps(agenda).encode()
        if mode == "invalid":
            body = b"[" if self.path == "/agenda.json" else b" " * 16385
        self.send_response(200 if mode != "offline" else 503)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


def key(direction):
    tv.press("KEYCODE_DPAD_" + direction)


def focus(label):
    tv.wait_for(tv.selected_row, lambda value: value == label, "focused " + label)


def assert_placement(side, placement="rail"):
    nodes = [node for node in tv.window_nodes() if node.get("package") == tv.PILOT]
    by_label = {n.get("text") or n.get("content-desc"): n for n in nodes}

    def bounds(label):
        return [int(x) for x in re.findall(r"\d+", by_label[label].get("bounds"))]

    settings, all_apps, control, app = (
        bounds(label) for label in (tv.SETTINGS_ROW, tv.ALL_APPS_ROW, "Layout profile", layout.B)
    )
    agenda, chips = (bounds(label) for label in ("Office agenda", "Office status"))
    assert settings[3] <= all_apps[1] < all_apps[3] <= control[1]
    assert control[2] <= app[0] if side == "left" else control[0] >= app[2]
    if placement == "rail":
        assert control[3] <= agenda[1] < agenda[3] <= chips[1]
        for panel in (agenda, chips):
            assert control[0] <= panel[0] < panel[2] <= control[2]
    else:
        assert max(agenda[3], chips[3]) <= settings[1]
    if placement == "rail":
        for node in nodes:
            if node.get("focusable") == "true":
                x, y, _, _ = map(int, re.findall(r"\d+", node.get("bounds")))
                assert not (control[0] <= x < control[2] and y >= control[3]), node.attrib
    assert by_label["Office agenda"].get("focusable") == by_label["Office status"].get("focusable") == "false"


def review(profile, name, expected):
    layout.push_profile(json.dumps(profile))
    layout.preview(name, lambda state: any(expected in line for line in state["visible"]))


def run(server):
    profile = {
        "version": 1,
        "home": {"order": [layout.ID_A, layout.ID_B]},
        "appearance": {
            "theme": "glade",
            "colorMode": "dark",
            "layout": "grid",
            "railPosition": "right",
            "panelPlacement": "rail",
        },
        "panels": [
            {
                "id": "office-agenda",
                "title": "Office agenda",
                "template": "agenda",
                "source": f"http://10.0.2.2:{server.server_port}/agenda.json",
                "refreshSeconds": 30,
            },
            {
                "id": "office-status",
                "title": "Office status",
                "template": "chips",
                "source": f"http://10.0.2.2:{server.server_port}/chips.json",
                "refreshSeconds": 30,
            },
        ],
    }
    layout.restart()
    layout.profiles_menu()
    review(profile, "panel-sources", profile["panels"][1]["source"])
    key("LEFT")
    key("CENTER")
    focus(layout.A)
    key("RIGHT")
    focus(layout.B)
    assert_placement("right")
    layout.capture("right-grid-preview")
    tv.press("KEYCODE_BACK")
    layout.profile_case("panel-back-to-review", lambda s: [t.lower() for t in s["focused"]] == ["see on home"])
    key("RIGHT")
    layout.profile_case("panel-back-to-cancel", lambda s: [t.lower() for t in s["focused"]] == ["cancel"])
    key("CENTER")
    layout.profile_case("panel-canceled", lambda s: "Preview layout" not in s["visible"] and bool(s["selected"]))
    assert not server.requests
    review(profile, "panel-apply", profile["panels"][0]["source"])
    layout.applies()
    layout.observe("live-panels", lambda s: s[1] == ["Layout profile"] and
                   any("Sample planning session" in x for x in s[0]) and any("Demo sensor" in x for x in s[0]))
    assert set(server.requests) == {"/agenda.json", "/chips.json"}
    assert_placement("right")
    labels, _ = layout.snapshot()
    remaining = sum(int(m[1]) for label in labels if (m := re.fullmatch(r"\+(\d+) more", label)))
    assert remaining + sum(label in labels for label in (
        "Sample planning session", "Sample project review", "Sample team update")) == 3, labels
    layout.capture("right-grid-live-panels")
    key("DOWN")
    focus("Layout profile")
    key("UP")
    focus(tv.ALL_APPS_ROW)
    key("UP")
    focus(tv.SETTINGS_ROW)
    key("LEFT")
    focus(layout.A)
    key("CENTER")
    tv.wait_for(tv.fixture_has_input_focus, bool, "fixture window")
    requests = list(server.requests)
    time.sleep(32)
    assert server.requests == requests
    server.mode = "invalid"
    tv.press("KEYCODE_BACK")
    layout.observe("cached-invalid-feeds", lambda s: s[1] == [layout.A] and
                   sum("Cached" in line for line in s[0]) == 2)
    tv.wait_for(lambda: set(server.requests[len(requests):]), lambda paths: paths == {"/agenda.json", "/chips.json"},
                "both invalid feeds received")
    layout.observe("cached-after-refresh", lambda s: s[1] == [layout.A] and
                   sum("Cached" in line for line in s[0]) == 2 and
                   "Sample planning session" in s[0] and any("Demo sensor" in line for line in s[0]))
    tv.seek_home_tile(tv.SETTINGS_ROW)
    key("CENTER")
    tv.wait_for(tv.resumed_activity, lambda a: a and a != layout.PILOT_ACTIVITY, "Settings opened")
    tv.wait_for(lambda: tv.adb("shell", "dumpsys", "window"), lambda w: any(
        "mCurrentFocus=" in line and tv.PILOT not in line and "/" in line for line in w.splitlines()), "Settings window")
    server.mode = "slow"
    tv.press("KEYCODE_BACK")
    focus(tv.SETTINGS_ROW)
    tv.wait_for(lambda: server.closed_after, lambda t: t is not None, "trickle feed deadline")
    assert 3 <= server.closed_after < 9, server.closed_after
    layout.profiles_menu()
    review({"version": 1, "home": {"order": []}}, "remove-panels", "Remove LAN panels")
    layout.applies()
    tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "profile committed before restart")
    layout.restart()
    after_removal = list(server.requests)
    time.sleep(32)
    assert server.requests == after_removal
    assert "Sample planning session" not in str(layout.snapshot())
    layout.profiles_menu()
    exported = layout.export()
    assert exported.get("panels", []) == [] and exported["appearance"]["railPosition"] == "left"
    server.mode = "offline"
    layout.choose("Undo last change")
    layout.observe("undo-without-old-cache", lambda s: s[0].count("Unavailable") == 2 and
                   "Sample planning session" not in str(s))
    assert_placement("right")
    layout.profiles_menu()
    left_list = json.loads(json.dumps(profile))
    left_list["appearance"].update({"railPosition": "left", "layout": "list"})
    review(left_list, "left-list-review", left_list["panels"][0]["source"])
    server.mode = "live"
    layout.applies()
    layout.observe("left-list-applied", lambda s: "Sample planning session" in s[0])
    layout.restart()
    layout.observe("left-list-restarted", lambda s: "Sample planning session" in s[0])
    assert_placement("left")
    key("RIGHT")
    focus(layout.A)
    key("DOWN")
    focus(layout.B)
    key("LEFT")
    focus(tv.SETTINGS_ROW)
    key("DOWN")
    focus(tv.ALL_APPS_ROW)
    key("DOWN")
    focus("Layout profile")
    key("DOWN")
    focus("Layout profile")
    key("RIGHT")
    focus(layout.B)
    key("UP")
    focus(layout.A)
    layout.capture("left-list-live-panels")
    layout.profiles_menu(columns=1)
    assert layout.export()["appearance"]["panelPlacement"] == "rail"
    original_v1 = json.loads(json.dumps(left_list))
    del original_v1["appearance"]["panelPlacement"]
    review(original_v1, "omitted-placement-review", "Panels: In rail -> Top")
    key("LEFT")
    key("CENTER")
    focus(layout.A)
    assert_placement("left", "top")
    tv.press("KEYCODE_BACK")
    key("RIGHT")
    key("CENTER")
    tv.wait_for(layout.screen, lambda s: bool(s["selected"]), "profile menu after cancel")
    tv.press("KEYCODE_BACK")
    focus("Layout profile")
    # Return the isolated AVD to the original layout for launcher regression instrumentation.
    layout.profiles_menu()
    review({"version": 1, "home": {"order": []}}, "legacy-removes-panels", "Remove LAN panels")
    layout.applies()
    tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "profile committed before restart")
    layout.restart()
    (layout.EVIDENCE / "panel-get-results.json").write_text(json.dumps({
        "paths": server.requests, "trickleClosedAfterSeconds": server.closed_after
    }, indent=2))


if __name__ == "__main__":
    assert tv.adb("emu", "avd", "name").splitlines()[0] == os.environ["PILOT_TEST_AVD"]
    with ThreadingHTTPServer(("127.0.0.1", 0), Feed) as server:
        server.requests = []
        server.mode = "live"
        server.closed_after = None
        threading.Thread(target=server.serve_forever, daemon=True).start()
        try:
            run(server)
        finally:
            server.shutdown()
