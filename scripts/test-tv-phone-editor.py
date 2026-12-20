#!/usr/bin/env python3
"""Android TV emulator journey for editing Home from a phone browser over LAN.

The TV side is driven with D-pad keys. The phone side is headless Chrome against the page
the TV serves, reached through `adb forward` on the same port number so that the browser's
Host header passes the debug loopback bridge.
"""
import argparse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import importlib.util
import json
import os
from pathlib import Path
import re
import subprocess
import threading

spec = importlib.util.spec_from_file_location("lan", Path(__file__).with_name("test-tv-lan-transfer.py"))
lan = importlib.util.module_from_spec(spec)
spec.loader.exec_module(lan)
layout = lan.layout
tv = lan.tv

BROWSER = Path(__file__).with_name("tv-phone-editor-browser.js")
EDIT_ROW = "Edit on your phone"
FROM_PHONE = "Sent from a phone. Check these are your changes."
KEPT = ("Not applied. Your phone edits are kept until you leave Layout profile. "
        "Choose Edit on your phone to continue.")
STALE = "The TV layout changed. Open Edit on your phone again and redo your edits."
NAME_A = layout.A
NAME_B = layout.B


def browser(*args):
    output = subprocess.run(["node", str(BROWSER), *args], check=True, stdout=subprocess.PIPE,
                            text=True, timeout=300).stdout
    return json.loads(output.strip().splitlines()[-1])


def dialog_texts():
    return [node.get("text").lower() for node in tv.window_nodes()
            if node.get("package") == tv.PILOT and node.get("text")]


class PhoneSession:
    """The session that the TV is showing now, with its port forwarded to this machine."""

    def __enter__(self):
        _, self.port, code = lan.wait_for_lan_session()
        tv.adb("forward", f"tcp:{self.port}", f"tcp:{self.port}")
        self.url = browser("unlock", f"http://127.0.0.1:{self.port}", code)["editorUrl"]
        tv.wait_for(
            dialog_texts,
            lambda texts: "a phone is editing your home" in texts and "1 phone connected" in texts,
            "TV shows the connected phone",
        )
        return self

    def __exit__(self, failure, *unused):
        try:
            if failure is None:
                # A sent profile closes the listening socket.
                lan.assert_socket_closed(self.port, f"127.0.0.1:{self.port}")
        finally:
            lan.adb_forward_remove(self.port)


def preview(name, expected, absent=()):
    return layout.profile_case(
        name,
        lambda s: [t.lower() for t in s["focused"]] == ["cancel"]
        and FROM_PHONE in s["visible"]
        and any(all(line in text for line in expected) and not any(line in text for line in absent)
                for text in s["visible"]),
    )


def apply_and_check_home(name, shown, absent=None):
    layout.applies()
    tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "phone edits applied on Home")
    layout.restart()
    tv.seek_home_tile(shown)
    layout.observe(name, lambda s: s[1] == [shown] and (absent is None or absent not in s[0]))
    layout.capture(name)


def undo_and_check(original):
    layout.profiles_menu()
    layout.choose("Undo last change")
    tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "Undo returned to Home")
    layout.restart()
    layout.profiles_menu()
    assert layout.export() == original, "Undo must restore the layout from before the phone edits"


def change_look(flavor, original, copy):
    """Opens the saved copy in a new session, changes the look and screen rest on top of it, previews
    everything on the TV, applies and undoes."""
    rest = original.get("screenRest", {})
    orig_app = original.get("appearance", {})
    minutes = 15 if rest.get("idleMinutes") == 10 else 10
    clock_only = (rest.get("showClock", True), rest.get("showPanels", True)) == (True, False)
    display, label, shows = ("blackout", "Blackout", (False, False)) if clock_only \
        else ("clock", "Clock only", (True, False))
    look = {
        "theme": "glade" if orig_app.get("theme", "lumen") == "hearth" else "hearth",
        "colorMode": "dark" if orig_app.get("colorMode", "dark") == "light" else "light",
        "layout": "grid" if orig_app.get("layout", "grid") == "list" else "list",
        "railPosition": "left" if orig_app.get("railPosition", "left") == "right" else "right",
    }

    layout.choose(EDIT_ROW)
    with PhoneSession() as phone:
        browser("restyle", phone.url, look["theme"], look["colorMode"], look["layout"], look["railPosition"],
                str(minutes), display, copy)
    names = {"theme": "Theme", "colorMode": "Mode", "layout": "Layout", "railPosition": "Rail"}
    preview(f"phone-editor-preview-look-{flavor}", [
        f"{names[key]}: {orig_app.get(key, '').title()} -> {value.title()}" for key, value in look.items()
    ] + [
        f"-> {minutes} min ({label})",
        f"Set label: {NAME_B} -> Phone Films",
        "App order updated",
        f"Hide on Home: {NAME_A}",
    ])
    layout.capture(f"phone-editor-preview-look-{flavor}")

    layout.applies()
    tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "phone look applied on Home")
    layout.restart()
    layout.capture(f"phone-editor-home-look-{flavor}")
    layout.profiles_menu()
    applied = layout.export()
    assert {key: applied["appearance"][key] for key in look} == look, applied
    assert applied["items"][layout.ID_B]["label"] == "Phone Films" and layout.ID_A in applied["home"]["hidden"], applied
    assert applied["screenRest"] == {"idleMinutes": minutes, "showClock": shows[0], "showPanels": shows[1]}, applied
    layout.restart()
    undo_and_check(original)


def stale_draft_after_sync():
    profile = {"version": 1, "meta": {"name": "household"}, "appearance": {"theme": "glade"}}

    class Feed(BaseHTTPRequestHandler):
        def do_GET(self):
            body = json.dumps(profile).encode("utf-8")
            self.send_response(200)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

    with ThreadingHTTPServer(("127.0.0.1", 0), Feed) as server:
        port = server.server_port
        tv.adb("reverse", f"tcp:{port}", f"tcp:{port}")
        worker = threading.Thread(target=server.serve_forever)
        worker.start()
        try:
            seed = {
                "source": {"kind": "http", "url": f"http://127.0.0.1:{port}/profile.json"},
                "intervalMinutes": 0, "clearLedger": True, "pullNow": True,
            }
            subprocess.run(
                ["adb", "shell", "-T", f"run-as {tv.PILOT} sh -c "
                 "'cat > files/seed.tmp && mv files/seed.tmp files/debug-sync-seed.json'"],
                input=json.dumps(seed), text=True, check=True, timeout=30,
            )
            layout.restart()
            tv.wait_for(
                tv.home_tiles,
                lambda tiles: any(node.get("content-desc") == "Layout profile, Update waiting" for node in tiles),
                "first sync staged on Home",
            )
            layout.profiles_menu()
            layout.choose("Review update")
            layout.profile_case("phone-sync-first-preview", lambda s: "Preview layout" in s["visible"])
            layout.applies()
            tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "Glade applied")
            layout.profiles_menu()
            assert layout.export()["appearance"]["theme"] == "glade"

            profile["appearance"] = {"theme": "hearth"}
            layout.choose(EDIT_ROW)
            with PhoneSession() as phone:
                browser("color", phone.url, "glade", "light", "sync")
            layout.profile_case("phone-stale-after-sync", lambda s: STALE in s["visible"] and "Apply" not in s["visible"])
            synced = layout.export()
            assert synced["appearance"]["theme"] == "hearth", synced
            assert synced["appearance"]["colorMode"] == "dark", synced

            layout.choose(EDIT_ROW)
            with PhoneSession() as phone:
                browser("color", phone.url, "hearth", "light")
            preview("phone-fresh-after-sync", ["Mode: Dark -> Light"], ["Theme:"])
            layout.applies()
            tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "fresh phone edit applied")
            layout.profiles_menu()
            applied = layout.export()
            assert applied["appearance"] == {**synced["appearance"], "colorMode": "light"}, applied
            layout.restart()
            undo_and_check(synced)
        finally:
            server.shutdown()
            worker.join(timeout=5)
            tv.adb("reverse", "--remove", f"tcp:{port}")


def run_journey(flavor):
    layout.EVIDENCE.mkdir(parents=True, exist_ok=True)
    layout.restart()
    layout.profiles_menu()
    original = layout.export()

    # 1. Rename, move, hide and send; save a copy; preview on the TV, apply, check Home, and undo.
    saved = layout.pull("shared_prefs/layout.xml")
    layout.choose(EDIT_ROW)
    with PhoneSession() as phone:
        layout.capture(f"phone-editor-connected-{flavor}")
        edits = browser("arrange", phone.url, layout.ID_B, "Phone Films", layout.ID_A)
    assert (edits["from"], edits["hidden"]) == (NAME_B, NAME_A), edits
    edits_sent = edits["copy"]
    preview(f"phone-editor-preview-{flavor}", [
        f"Set label: {NAME_B} -> Phone Films",
        "App order updated",
        f"Hide on Home: {NAME_A}",
    ])
    layout.capture(f"phone-editor-preview-{flavor}")
    assert saved == layout.pull("shared_prefs/layout.xml"), "Preview must not write prefs"
    apply_and_check_home(f"phone-editor-home-{flavor}", "Phone Films", absent=NAME_A)

    layout.profiles_menu()
    applied = layout.export()
    assert applied["items"][layout.ID_B]["label"] == "Phone Films", applied
    assert layout.ID_A in applied["home"]["hidden"], applied
    assert [item for item in applied["home"]["order"] if item in edits["tiles"]] == edits["tiles"], (applied, edits)
    layout.restart()
    undo_and_check(original)

    # 2. Cancel on the TV keeps the phone's edits; continue with them in a new session.
    layout.choose(EDIT_ROW)
    with PhoneSession() as phone:
        edits = browser("rename", phone.url, layout.ID_B, "Phone Shows")
    assert edits["from"] == NAME_B, edits
    expected = [f"Set label: {NAME_B} -> Phone Shows"]
    # A rename moves nothing, whatever part of the order the TV had saved.
    unmoved = ["App order updated"]
    preview(f"phone-editor-preview-cancel-{flavor}", expected, unmoved)
    tv.press("KEYCODE_DPAD_CENTER")
    layout.profile_case(
        f"phone-editor-kept-{flavor}",
        lambda s: KEPT in s["visible"] and s["selected"] == [EDIT_ROW],
    )
    assert original == layout.export(), "Cancel must leave the layout unchanged"

    layout.choose(EDIT_ROW)
    with PhoneSession() as phone:
        browser("continue", phone.url, layout.ID_B, "Phone Shows")
    preview(f"phone-editor-preview-again-{flavor}", expected, unmoved)
    apply_and_check_home(f"phone-editor-home-again-{flavor}", "Phone Shows")
    undo_and_check(original)

    # 3. Open the copy from the first session, then change the look and screen rest.
    change_look(flavor, original, edits_sent)

    if flavor == "foss":
        stale_draft_after_sync()

    tv.press("KEYCODE_BACK")
    tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "Returned to Home")
    print(f"[{flavor}] Complete phone editor journey verified.", flush=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--flavor", default="foss", choices=("foss", "play"))
    args = parser.parse_args()
    serial = os.environ.get("ANDROID_SERIAL", "")
    avd = os.environ["PILOT_TEST_AVD"]
    assert re.fullmatch("emulator-[0-9]+", serial) and tv.adb("emu", "avd", "name").splitlines()[0] == avd
    run_journey(args.flavor)


if __name__ == "__main__":
    main()
