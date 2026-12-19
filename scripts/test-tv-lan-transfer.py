#!/usr/bin/env python3
"""End-to-end Android TV emulator journey for Session-Only LAN Profile Transfer."""
import argparse
import http.client
import importlib.util
import json
import os
from pathlib import Path
import re
import subprocess
import urllib.parse

spec = importlib.util.spec_from_file_location("layout", Path(__file__).with_name("test-tv-layout.py"))
layout = importlib.util.module_from_spec(spec)
spec.loader.exec_module(layout)
tv = layout.tv

ADDR_ID = tv.PILOT + ":id/lan_transfer_address"
CODE_ID = tv.PILOT + ":id/lan_transfer_code"
STATUS_ID = tv.PILOT + ":id/lan_transfer_status"
ROTATE_ID = tv.PILOT + ":id/lan_transfer_rotate"


def lan_nodes():
    result = {}
    for node in tv.window_nodes():
        if node.get("package") != tv.PILOT:
            continue
        rid = node.get("resource-id")
        if rid in (ADDR_ID, CODE_ID, STATUS_ID):
            result[rid] = node.get("text") or ""
    return result


def wait_for_lan_session(previous_code=None):
    def ready(state):
        addr = state.get(ADDR_ID, "")
        code = state.get(CODE_ID, "")
        if not re.fullmatch(r"http://\d+\.\d+\.\d+\.\d+:\d+", addr):
            return False
        if not re.fullmatch(r"[2-9A-HJ-NP-Z]{4}-[2-9A-HJ-NP-Z]{4}", code):
            return False
        return previous_code is None or code != previous_code

    state = tv.wait_for(lan_nodes, ready, "LAN transfer session ready")
    addr = state[ADDR_ID]
    code = state[CODE_ID]
    parsed = urllib.parse.urlparse(addr)
    return parsed.hostname, parsed.port, code


def adb_forward(remote_port):
    local_port = int(tv.adb("forward", "tcp:0", f"tcp:{remote_port}").strip())
    return local_port


def adb_forward_remove(local_port):
    subprocess.run(["adb", "forward", "--remove", f"tcp:{local_port}"], check=False, timeout=15)


def request(local_port, host_header, method, path, headers=None, body=None):
    conn = http.client.HTTPConnection("127.0.0.1", local_port, timeout=10)
    try:
        conn.putrequest(method, path, skip_host=True, skip_accept_encoding=True)
        conn.putheader("Host", host_header)
        payload = b""
        if body is not None:
            payload = body.encode("utf-8") if isinstance(body, str) else body
            conn.putheader("Content-Length", str(len(payload)))
        for key, value in (headers or {}).items():
            conn.putheader(key, value)
        conn.endheaders()
        if payload:
            conn.send(payload)
        resp = conn.getresponse()
        resp_body = resp.read().decode("utf-8", errors="replace")
        resp_headers = {k.lower(): v for k, v in resp.getheaders()}
        return resp.status, resp_headers, resp_body
    finally:
        conn.close()


def assert_socket_closed(local_port, host_header):
    try:
        status, _, _ = request(local_port, host_header, "GET", "/")
        raise AssertionError(f"Expected closed listening socket, but got HTTP {status}")
    except (
        ConnectionRefusedError,
        ConnectionResetError,
        BrokenPipeError,
        http.client.RemoteDisconnected,
        http.client.BadStatusLine,
        OSError,
    ):
        pass


def run_journey(flavor):
    layout.EVIDENCE.mkdir(parents=True, exist_ok=True)
    layout.restart()
    layout.profiles_menu()
    saved = layout.pull("shared_prefs/layout.xml")

    layout.choose("Edit on your phone")
    bind_ip, port, code = wait_for_lan_session()
    host_header = f"{bind_ip}:{port}"
    print(f"[{flavor}] LAN session active on {host_header} (code redacted)", flush=True)
    layout.capture(f"mirror-lan-transfer-qr-{flavor}")

    local_port = adb_forward(port)
    try:
        # 1. DNS rebinding Host rejection.
        status, _, _ = request(local_port, f"evil.example:{port}", "GET", "/")
        assert status == 403, f"Expected 403 for bad Host, got {status}"

        # 2. GET / serves minimal code-entry page without leaking profile data.
        status, headers, body = request(local_port, host_header, "GET", "/")
        assert status == 200, status
        assert headers.get("cache-control") == "no-store", headers
        assert "content-security-policy" in headers, headers
        assert "access-control-allow-origin" not in headers, headers
        assert 'action="/unlock"' in body and "railPosition" not in body

        # 3. POST /unlock redirects to /t/<token>; GET /t/<token> serves helper HTML.
        status, headers, _ = request(
            local_port,
            host_header,
            "POST",
            "/unlock",
            headers={
                "Content-Type": "application/x-www-form-urlencoded",
                "Origin": f"http://{host_header}",
                "Sec-Fetch-Site": "same-origin",
            },
            body=f"code={code}",
        )
        assert status == 303, status
        token_path = headers.get("location", "")
        assert token_path.startswith("/t/"), token_path

        status, _, helper_html = request(local_port, host_header, "GET", token_path)
        assert status == 200 and f"{token_path}/profile.json" in helper_html

        # 4. Pull profile via curl-style X-Mirror-Code header and verify TV status updates to Downloaded.
        status, headers, profile_text = request(
            local_port,
            host_header,
            "GET",
            "/profile.json",
            headers={"X-Mirror-Code": code},
        )
        assert status == 200, status
        assert 'filename="mirror-layout.json"' in headers.get("content-disposition", ""), headers
        current_profile = json.loads(profile_text)
        app_cfg = current_profile["appearance"]
        assert (current_profile["version"], app_cfg["theme"], app_cfg["colorMode"]) == (
            1,
            "lumen",
            "dark",
        ) and app_cfg["layout"] in ("grid", "list"), current_profile
        next_layout = "list" if app_cfg["layout"] == "grid" else "grid"
        expected_layout_diff = "Layout: Grid -> List" if next_layout == "list" else "Layout: List -> Grid"
        tv.wait_for(
            lan_nodes,
            lambda s: "downloaded" in s.get(STATUS_ID, "").lower(),
            "TV status updated to Downloaded",
        )

        # 5. Push malformed JSON -> HTTP 400, recoverable TV notice, session stays open.
        status, _, err_body = request(
            local_port,
            host_header,
            "POST",
            "/profile.json",
            headers={"X-Mirror-Code": code, "Content-Type": "application/json"},
            body=json.dumps({"version": 1, "appearance": {"theme": "bogus"}}),
        )
        assert status == 400, status
        err_json = json.loads(err_body)
        assert err_json["ok"] is False and err_json["error"]
        tv.wait_for(
            lan_nodes,
            lambda s: "rejected" in s.get(STATUS_ID, "").lower(),
            "TV status shows recoverable upload rejection",
        )

        # 6. Push valid edited profile -> HTTP 200, socket closes, Preview opens with Cancel focused.
        edited = json.loads(json.dumps(current_profile))
        edited["appearance"].update({"theme": "hearth", "colorMode": "light", "layout": next_layout})
        status, _, ok_body = request(
            local_port,
            host_header,
            "POST",
            f"{token_path}/profile.json",
            headers={
                "Content-Type": "application/json",
                "Origin": f"http://{host_header}",
                "Sec-Fetch-Site": "same-origin",
            },
            body=json.dumps(edited),
        )
        assert status == 200, status
        assert json.loads(ok_body)["ok"] is True
        assert_socket_closed(local_port, host_header)
    finally:
        adb_forward_remove(local_port)

    def diff_preview(s):
        return (
            [t.lower() for t in s["focused"]] == ["cancel"]
            and any(
                "Theme: Lumen -> Hearth" in t
                and "Mode: Dark -> Light" in t
                and expected_layout_diff in t
                for t in s["visible"]
            )
        )

    layout.profile_case(f"lan-preview-cancel-{flavor}", diff_preview)
    assert saved == layout.pull("shared_prefs/layout.xml"), "Preview must not write prefs"

    # Press Cancel -> return to Layout profile with prefs completely untouched.
    tv.press("KEYCODE_DPAD_CENTER")
    layout.profile_case(
        f"lan-canceled-{flavor}",
        lambda s: "Preview layout" not in s["visible"] and bool(s["selected"]),
    )
    assert saved == layout.pull("shared_prefs/layout.xml"), "Cancel must leave prefs untouched"

    # 7. Re-open Edit on your phone, rotate code via New code, verify old code returns 403, then Apply and Undo.
    layout.choose("Edit on your phone")
    _, _, code_before_rotate = wait_for_lan_session()
    tv.press("KEYCODE_DPAD_DOWN")
    tv.wait_for(
        tv.focused_node,
        lambda item: item is not None and item[0] == ROTATE_ID,
        "New code focused",
    )
    tv.press("KEYCODE_DPAD_CENTER")
    bind_ip2, port2, code2 = wait_for_lan_session(previous_code=code_before_rotate)
    host_header2 = f"{bind_ip2}:{port2}"

    local_port2 = adb_forward(port2)
    try:
        status, _, _ = request(
            local_port2,
            host_header2,
            "GET",
            "/profile.json",
            headers={"X-Mirror-Code": code_before_rotate},
        )
        assert status == 403, f"Expected 403 for rotated-out code, got {status}"

        status, _, ok_body = request(
            local_port2,
            host_header2,
            "POST",
            "/profile.json",
            headers={"X-Mirror-Code": code2, "Content-Type": "application/json"},
            body=json.dumps(edited),
        )
        assert status == 200 and json.loads(ok_body)["ok"] is True
        assert_socket_closed(local_port2, host_header2)
    finally:
        adb_forward_remove(local_port2)

    layout.profile_case(f"lan-preview-apply-{flavor}", diff_preview)
    # Inspect See on Home -> Back -> Apply.
    tv.press("KEYCODE_DPAD_LEFT")
    layout.profile_case(
        f"lan-see-on-home-focused-{flavor}",
        lambda s: [t.lower() for t in s["focused"]] == ["see on home"],
    )
    tv.press("KEYCODE_DPAD_CENTER")
    layout.profile_case(
        f"lan-home-preview-{flavor}",
        lambda s: any("Preview only." in t for t in s["visible"]),
    )
    tv.press("KEYCODE_BACK")
    layout.profile_case(
        f"lan-back-to-review-{flavor}",
        lambda s: [t.lower() for t in s["focused"]] == ["see on home"],
    )
    tv.press("KEYCODE_DPAD_RIGHT")
    layout.profile_case(
        f"lan-back-to-cancel-{flavor}",
        lambda s: [t.lower() for t in s["focused"]] == ["cancel"],
    )
    layout.applies()
    tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "LAN profile applied on Home")

    # Verify persistence across force-stop restart.
    layout.restart()
    layout.profiles_menu(columns=1 if next_layout == "list" else 3)
    layout.profile_case(
        f"lan-applied-persisted-{flavor}",
        lambda s: "Hearth" in s["visible"] and "Light" in s["visible"],
    )

    # Verify Undo restores full prior layout.
    layout.choose("Undo last change")
    tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "LAN Undo returned to Home")
    layout.restart()
    layout.profiles_menu(columns=1 if current_profile["layout"] == "list" else 3)
    layout.profile_case(
        f"lan-undone-{flavor}",
        lambda s: "Lumen" in s["visible"] and "Dark" in s["visible"],
    )
    assert not layout.has_profile_action("Undo last change")
    tv.press("KEYCODE_BACK")
    tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "Returned to Home")
    print(f"[{flavor}] Complete LAN profile transfer journey verified.", flush=True)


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
