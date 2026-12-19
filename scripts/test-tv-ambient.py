#!/usr/bin/env python3
"""End-to-end Android TV emulator journey for OLED-Safe Ambient Glance & Screen Rest."""
import argparse
import importlib.util
import json
import os
from pathlib import Path
import re
import struct
import time
import zlib

spec = importlib.util.spec_from_file_location("layout", Path(__file__).with_name("test-tv-layout.py"))
layout = importlib.util.module_from_spec(spec)
spec.loader.exec_module(layout)
tv = layout.tv

OVERLAY_ID = tv.PILOT + ":id/ambient_overlay"
CLOCK_ID = tv.PILOT + ":id/ambient_clock"
HINT_ID = tv.PILOT + ":id/ambient_blackout_hint"


def read_png_pixels(path):
    data = Path(path).read_bytes()
    assert data[:8] == b"\x89PNG\r\n\x1a\n", f"Not a valid PNG: {path}"
    pos = 8
    width = height = bit_depth = color_type = None
    idat = bytearray()
    while pos < len(data):
        length, chunk_type = struct.unpack(">I4s", data[pos : pos + 8])
        chunk = data[pos + 8 : pos + 8 + length]
        pos += 12 + length
        if chunk_type == b"IHDR":
            width, height, bit_depth, color_type, comp, filt, interlace = struct.unpack(">IIBBBBB", chunk)
            assert bit_depth == 8 and comp == 0 and filt == 0 and interlace == 0, (
                bit_depth,
                color_type,
                interlace,
            )
        elif chunk_type == b"IDAT":
            idat.extend(chunk)
        elif chunk_type == b"IEND":
            break
    assert width and height and color_type in (2, 6), (width, height, color_type)
    bpp = 3 if color_type == 2 else 4
    raw = zlib.decompress(bytes(idat))
    stride = width * bpp
    prev = bytearray(stride)
    rows = []
    offset = 0
    for _ in range(height):
        ftype = raw[offset]
        offset += 1
        row = bytearray(raw[offset : offset + stride])
        offset += stride
        if ftype == 1:
            for i in range(bpp, stride):
                row[i] = (row[i] + row[i - bpp]) & 0xFF
        elif ftype == 2:
            for i in range(stride):
                row[i] = (row[i] + prev[i]) & 0xFF
        elif ftype == 3:
            for i in range(stride):
                left = row[i - bpp] if i >= bpp else 0
                row[i] = (row[i] + ((left + prev[i]) >> 1)) & 0xFF
        elif ftype == 4:
            for i in range(stride):
                a = row[i - bpp] if i >= bpp else 0
                b = prev[i]
                c = prev[i - bpp] if i >= bpp else 0
                p = a + b - c
                pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
                pr = a if pa <= pb and pa <= pc else (b if pb <= pc else c)
                row[i] = (row[i] + pr) & 0xFF
        elif ftype != 0:
            raise AssertionError(f"Unsupported PNG filter {ftype}")
        rows.append(row)
        prev = row
    return width, height, bpp, rows


def pixel_rgb(rows, bpp, x, y):
    row = rows[y]
    idx = x * bpp
    return (row[idx], row[idx + 1], row[idx + 2])


def ambient_nodes():
    found = {}
    for node in tv.window_nodes():
        if node.get("package") != tv.PILOT:
            continue
        rid = node.get("resource-id")
        if rid in (OVERLAY_ID, CLOCK_ID, HINT_ID):
            found[rid] = node.get("text") or node.get("content-desc") or ""
    return found


def activity_launch_events():
    events = tv.adb("logcat", "-b", "events", "-d", "-v", "brief")
    return [
        line
        for line in events.splitlines()
        if re.search(r"/(?:wm|am)_(?:create_activity|new_intent)\(", line)
        and (tv.PILOT in line or tv.FIXTURE in line or "settings" in line.lower())
    ]


def run_journey(flavor):
    layout.EVIDENCE.mkdir(parents=True, exist_ok=True)
    layout.restart()

    # 1. Seed Hearth Light with default ambient (Off) via profile import so Undo starts clean.
    layout.profiles_menu()
    layout.export()
    hearth_light = {
        "version": 1,
        "home": {"order": []},
        "appearance": {
            "theme": "hearth",
            "colorMode": "light",
            "layout": "grid",
            "railPosition": "left",
        },
        "panels": [],
    }
    layout.push_profile(json.dumps(hearth_light, indent=2))
    layout.preview(f"ambient-seed-hearth-{flavor}", lambda s: "Preview layout" in s["visible"])
    layout.applies()
    tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "Hearth Light applied")

    # 2. Open Layout profile (Theme focused), configure Ambient timer = 10 min and cycle Ambient display.
    layout.profiles_menu()
    layout.seek_profile_action("Ambient timer")
    tv.press("KEYCODE_DPAD_CENTER")
    layout.profile_case(
        f"ambient-timer-5m-{flavor}",
        lambda s: "Ambient timer set to 5 min." in s["visible"] and "5 min" in s["visible"],
    )
    assert layout.has_profile_action("Undo last change")
    layout.seek_profile_action("Ambient timer")
    tv.press("KEYCODE_DPAD_RIGHT")
    layout.profile_case(
        f"ambient-timer-10m-{flavor}",
        lambda s: "Ambient timer set to 10 min." in s["visible"] and "10 min" in s["visible"],
    )

    layout.seek_profile_action("Ambient display")
    tv.press("KEYCODE_DPAD_CENTER")
    layout.profile_case(
        f"ambient-display-clock-only-{flavor}",
        lambda s: "Ambient display set to Clock only." in s["visible"] and "Clock only" in s["visible"],
    )
    tv.press("KEYCODE_DPAD_CENTER")
    layout.profile_case(
        f"ambient-display-blackout-{flavor}",
        lambda s: "Ambient display set to Blackout." in s["visible"] and "Blackout" in s["visible"],
    )
    tv.press("KEYCODE_DPAD_CENTER")
    layout.profile_case(
        f"ambient-display-clock-panels-{flavor}",
        lambda s: "Ambient display set to Clock & panels." in s["visible"] and "Clock & panels" in s["visible"],
    )

    exported = layout.export()
    assert exported.get("screenRest") == {
        "idleMinutes": 10,
        "showClock": True,
        "showPanels": True,
    }, exported
    assert (exported["appearance"]["theme"], exported["appearance"]["colorMode"]) == ("hearth", "light"), exported

    # 3. Activate Rest screen now -> OLED #000000 canvas in Hearth Light, uiautomator stays responsive.
    layout.choose("Rest screen now")
    tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "HomeScreen resumed in Screen Rest")
    rest_state = tv.wait_for(
        ambient_nodes,
        lambda nodes: OVERLAY_ID in nodes and bool(nodes.get(CLOCK_ID)),
        "ambient overlay and clock visible",
    )
    print(f"[{flavor}] Ambient Glance active: {rest_state}", flush=True)
    glance_shot = layout.EVIDENCE / f"mirror-ambient-glance-hearth-light-{flavor}.png"
    layout.capture(glance_shot.stem)
    w, h, bpp, rows = read_png_pixels(glance_shot)
    for cx, cy in ((10, 10), (w - 11, 10), (10, h - 11), (w - 11, h - 11)):
        rgb = pixel_rgb(rows, bpp, cx, cy)
        assert rgb == (0, 0, 0), f"Expected #000000 OLED corner at ({cx},{cy}), got {rgb}"

    # 4. Volume key passes through without waking.
    tv.press("KEYCODE_VOLUME_UP")
    time.sleep(0.4)
    tv.wait_for(ambient_nodes, lambda nodes: OVERLAY_ID in nodes, "ambient overlay stays visible after volume key")

    # 5. Wake with DPAD_CENTER -> overlay disappears, Layout profile regains focus, zero unintended launches.
    tv.adb("shell", "logcat", "-b", "events", "-c")
    tv.press("KEYCODE_DPAD_CENTER")
    tv.wait_for(ambient_nodes, lambda nodes: OVERLAY_ID not in nodes, "ambient overlay hidden after OK wake")
    tv.wait_for(tv.selected_row, lambda row: row == "Layout profile", "Layout profile focus restored after wake")
    time.sleep(0.5)
    assert tv.resumed_activity() == layout.PILOT_ACTIVITY
    launches = activity_launch_events()
    assert not launches, f"Unexpected activity launches on OK wake: {launches}"

    # 6. Undo last change reverts timer back to default (ambient omitted on export).
    layout.profiles_menu()
    layout.choose("Undo last change")
    tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "Undo returned to Home")
    layout.profiles_menu()
    undone_export = layout.export()
    assert "screenRest" not in undone_export, f"Expected default screenRest omitted after Undo: {undone_export}"

    # 7. Switch Ambient display to Blackout, activate Rest screen now, wait 2.5s, verify pure #000000 & Back wake.
    layout.seek_profile_action("Ambient display")
    tv.press("KEYCODE_DPAD_LEFT")
    layout.profile_case(
        f"ambient-blackout-selected-{flavor}",
        lambda s: "Ambient display set to Blackout." in s["visible"] and "Blackout" in s["visible"],
    )
    layout.choose("Rest screen now")
    tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "HomeScreen resumed in Blackout")
    tv.wait_for(ambient_nodes, lambda nodes: OVERLAY_ID in nodes, "Blackout overlay visible")
    time.sleep(2.5)
    after_hint = tv.wait_for(
        ambient_nodes,
        lambda nodes: OVERLAY_ID in nodes and HINT_ID not in nodes and CLOCK_ID not in nodes,
        "Blackout 2s hint dismissed",
    )
    print(f"[{flavor}] Pure Blackout verified: {after_hint}", flush=True)
    blackout_shot = layout.EVIDENCE / f"mirror-ambient-blackout-{flavor}.png"
    layout.capture(blackout_shot.stem)
    bw, bh, bbpp, brows = read_png_pixels(blackout_shot)
    for y_frac in (0.05, 0.25, 0.5, 0.75, 0.92):
        for x_frac in (0.05, 0.25, 0.5, 0.75, 0.95):
            px, py = int(bw * x_frac), int(bh * y_frac)
            rgb = pixel_rgb(brows, bbpp, px, py)
            assert rgb == (0, 0, 0), f"Expected pure #000000 Blackout at ({px},{py}), got {rgb}"

    tv.press("KEYCODE_BACK")
    tv.wait_for(ambient_nodes, lambda nodes: OVERLAY_ID not in nodes, "Blackout overlay hidden after Back wake")
    tv.wait_for(tv.selected_row, lambda row: row == "Layout profile", "Layout profile focus restored after Back wake")
    assert tv.resumed_activity() == layout.PILOT_ACTIVITY

    # 8. Undo Blackout -> verify ambient omitted on export, then reset to default Lumen Dark cleanly.
    layout.profiles_menu()
    layout.choose("Undo last change")
    tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "Blackout Undo returned to Home")
    layout.profiles_menu()
    restored_export = layout.export()
    assert "screenRest" not in restored_export, f"Expected screenRest omitted after Blackout Undo: {restored_export}"

    layout.choose("Reset to default layout")
    layout.profile_case(
        f"ambient-reset-preview-{flavor}",
        lambda s: "Preview layout" in s["visible"] and [t.lower() for t in s["focused"]] == ["cancel"],
    )
    layout.applies()
    tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "Default Lumen Dark restored")
    layout.restart()
    print(f"[{flavor}] Complete OLED Ambient Glance & Screen Rest journey verified.", flush=True)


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
