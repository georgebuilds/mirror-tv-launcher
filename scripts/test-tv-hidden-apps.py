#!/usr/bin/env python3
"""Exercise All apps, Hide/Show visibility, empty-Home recovery, and v3 hidden profiles on a disposable AVD."""
import importlib.util
import json
import os
import re
from pathlib import Path

spec = importlib.util.spec_from_file_location("layout", Path(__file__).with_name("test-tv-layout.py"))
layout = importlib.util.module_from_spec(spec)
spec.loader.exec_module(layout)
tv = layout.tv

ALL_APPS_ACTIVITY = tv.PILOT + "/.AllAppsScreen"
STATUS_ID = f"{tv.PILOT}:id/all_apps_status"
SUMMARY_ID = f"{tv.PILOT}:id/all_apps_summary"
COUNTER_ID = f"{tv.PILOT}:id/all_apps_counter"
ALL_HIDDEN_CARD_ID = f"{tv.PILOT}:id/home_all_hidden_card"


def all_apps_state():
    nodes = list(tv.window_nodes())
    pilot_nodes = [n for n in nodes if n.get("package") == tv.PILOT]
    focused_desc = next((n.get("content-desc") for n in pilot_nodes if n.get("focused") == "true"), None)
    status = next((n.get("text") for n in pilot_nodes if n.get("resource-id") == STATUS_ID), "")
    summary = next((n.get("text") for n in pilot_nodes if n.get("resource-id") == SUMMARY_ID), "")
    counter = next((n.get("text") for n in pilot_nodes if n.get("resource-id") == COUNTER_ID), "")
    descs = [n.get("content-desc") for n in pilot_nodes if n.get("content-desc")]
    texts = [n.get("text") for n in pilot_nodes if n.get("text")]
    return {
        "focused": focused_desc,
        "status": status,
        "summary": summary,
        "counter": counter,
        "descs": descs,
        "texts": texts,
    }


def wait_all_apps(name, predicate):
    state = tv.wait_for(all_apps_state, predicate, name)
    activity = tv.resumed_activity()
    assert activity == ALL_APPS_ACTIVITY, (activity, state)
    print(name, json.dumps({"focused": state["focused"], "status": state["status"],
                            "summary": state["summary"], "counter": state["counter"]}), flush=True)
    return state


def parse_counter(counter):
    match = re.fullmatch(r"(\d+) of (\d+)", counter or "")
    if not match:
        return None
    return int(match.group(1)), int(match.group(2))


def parse_hidden_count(summary):
    if "All on Home" in (summary or ""):
        return 0
    match = re.search(r"(\d+) hidden from Home", summary or "")
    return int(match.group(1)) if match else None


NON_APP_SUFFIXES = (": ✓ On Home", ": ○ Hidden", ": App info")


def seek_all_apps(target_label):
    state = wait_all_apps("all-apps-ready", lambda s: s["focused"] is not None and parse_counter(s["counter"]) is not None)
    for _ in range(2):
        if not state["focused"].endswith(NON_APP_SUFFIXES):
            break
        prev_focus = state["focused"]
        tv.press("KEYCODE_DPAD_LEFT")
        state = wait_all_apps("all-apps-step-left", lambda s: s["focused"] is not None and s["focused"] != prev_focus)
    assert not state["focused"].endswith(NON_APP_SUFFIXES), state
    if state["focused"] == target_label:
        return state
    pos, total = parse_counter(state["counter"])
    while pos > 1:
        tv.press("KEYCODE_DPAD_UP")
        expected = pos - 1
        state = wait_all_apps(f"seek-up-{expected}", lambda s: parse_counter(s["counter"]) == (expected, total))
        if state["focused"] == target_label:
            return state
        pos = expected
    while pos < total:
        tv.press("KEYCODE_DPAD_DOWN")
        expected = pos + 1
        state = wait_all_apps(f"seek-down-{expected}", lambda s: parse_counter(s["counter"]) == (expected, total))
        if state["focused"] == target_label:
            return state
        pos = expected
    raise AssertionError(f"Could not reach {target_label!r} in All apps. Last state: {state!r}")


def open_all_apps_from_home():
    tv.seek_home_tile(tv.ALL_APPS_ROW)
    tv.press("KEYCODE_DPAD_CENTER")
    return wait_all_apps(
        "all-apps-opened",
        lambda s: s["focused"] is not None and "OK opens an app." in s["status"],
    )


def run():
    layout.EVIDENCE.mkdir(parents=True, exist_ok=True)

    # Seed deterministic [ID_A, ID_B] order with zero hidden apps.
    layout.restart()
    layout.profiles_menu()
    layout.export()
    seed = {"version": 1, "home": {"order": [layout.ID_A, layout.ID_B], "hidden": []}}
    layout.push_profile(json.dumps(seed))
    layout.preview("hidden-seed", lambda s: any(f"1. {layout.A}" in t and f"2. {layout.B}" in t for t in s["visible"]))
    layout.applies()
    tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "seeded home")
    layout.restart()
    layout.observe("hidden-00-seeded", lambda s: layout.order(s, layout.A, layout.B) and s[1] == [tv.SETTINGS_ROW])

    # 1. Open All apps from rail via DPAD_DOWN + DPAD_CENTER.
    tv.press("KEYCODE_DPAD_DOWN")
    tv.wait_for(tv.selected_row, lambda v: v == tv.ALL_APPS_ROW, "All apps focused")
    tv.press("KEYCODE_DPAD_CENTER")
    initial_all_apps = wait_all_apps(
        "hidden-01-all-apps",
        lambda s: s["focused"] is not None
        and parse_counter(s["counter"]) is not None
        and parse_hidden_count(s["summary"]) is not None,
    )
    baseline_hidden = parse_hidden_count(initial_all_apps["summary"])

    # 2. Navigate to fixture A, step Right into Visibility, press OK to hide.
    seek_all_apps(layout.A)
    tv.press("KEYCODE_DPAD_RIGHT")
    wait_all_apps("hidden-02-vis-focused", lambda s: s["focused"] == f"{layout.A}: ✓ On Home")
    tv.press("KEYCODE_DPAD_CENTER")
    wait_all_apps(
        "hidden-03-toggled-hidden",
        lambda s: s["focused"] == f"{layout.A}: ○ Hidden"
        and s["status"] == f"{layout.A} hidden from Home."
        and parse_hidden_count(s["summary"]) == baseline_hidden + 1,
    )
    layout.capture("all-apps-hidden-toggle")

    # Return to Home: fixture A is gone, footer shows "· 1 hidden", focus stays on All apps.
    tv.press("KEYCODE_BACK")
    layout.observe(
        "hidden-04-home-one-hidden",
        lambda s: s[1] == [tv.ALL_APPS_ROW]
        and layout.A not in s[0]
        and layout.B in s[0]
        and any("· 1 hidden" in t for t in s[0]),
    )
    layout.capture("home-one-hidden")

    # 3. Reopen All apps, verify fixture A is still listed as hidden, launch from APP column, Back restores exact row.
    tv.press("KEYCODE_DPAD_CENTER")
    wait_all_apps("hidden-05-reopened", lambda s: s["focused"] is not None)
    seek_all_apps(layout.A)
    wait_all_apps("hidden-06-fixture-still-hidden", lambda s: f"{layout.A}: ○ Hidden" in s["descs"])
    tv.press("KEYCODE_DPAD_CENTER")
    tv.wait_for(tv.fixture_has_input_focus, bool, "hidden fixture launched from All apps")
    tv.press("KEYCODE_BACK")
    wait_all_apps("hidden-07-back-to-exact-row", lambda s: s["focused"] == layout.A)

    # 4. Re-show fixture A and verify it returns to its original Home slot (before fixture B).
    tv.press("KEYCODE_DPAD_RIGHT")
    wait_all_apps("hidden-08-vis-again", lambda s: s["focused"] == f"{layout.A}: ○ Hidden")
    tv.press("KEYCODE_DPAD_CENTER")
    wait_all_apps(
        "hidden-09-toggled-shown",
        lambda s: s["focused"] == f"{layout.A}: ✓ On Home"
        and s["status"] == f"{layout.A} shown on Home."
        and parse_hidden_count(s["summary"]) == baseline_hidden,
    )
    tv.press("KEYCODE_BACK")
    layout.observe(
        "hidden-10-original-slot-restored",
        lambda s: s[1] == [tv.ALL_APPS_ROW]
        and layout.order(s, layout.A, layout.B)
        and all("hidden" not in t for t in s[0]),
    )

    # 5. Export v1 profile, import profile hiding fixture A + unavailable ID, inspect diff & See on Home, Apply, restart, Undo.
    layout.profiles_menu()
    exported = layout.export()
    assert exported.get("home", {}).get("hidden", []) == [], exported
    missing = "com.vendor.absent/com.vendor.absent.Promo"
    edited = json.loads(json.dumps(exported))
    edited.setdefault("home", {})["hidden"] = [layout.ID_A, missing]
    layout.push_profile(json.dumps(edited, indent=2))
    layout.preview(
        "hidden-11-diff-preview",
        lambda s: any(
            "• Hidden apps: 0 -> 2" in t
            and f"Hide on Home: {layout.A}" in t
            and f"Hide (not installed): {missing}" in t
            for t in s["visible"]
        ),
    )
    tv.press("KEYCODE_DPAD_LEFT")
    layout.profile_case("hidden-12-see-on-home", lambda s: [t.lower() for t in s["focused"]] == ["see on home"])
    tv.press("KEYCODE_DPAD_CENTER")
    tv.wait_for(
        layout.snapshot,
        lambda s: any("Preview only." in t for t in s[0])
        and layout.A not in s[0]
        and layout.B in s[0]
        and any("· 1 hidden" in t for t in s[0]),
        "hidden-13-preview-home",
    )
    tv.press("KEYCODE_BACK")
    layout.profile_case("hidden-14-back-to-review", lambda s: [t.lower() for t in s["focused"]] == ["see on home"])
    tv.press("KEYCODE_DPAD_RIGHT")
    layout.profile_case("hidden-15-back-to-cancel", lambda s: [t.lower() for t in s["focused"]] == ["cancel"])
    layout.applies()
    tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "applied hidden v3 profile")
    layout.restart()
    layout.observe(
        "hidden-16-persisted-after-restart",
        lambda s: s[1] == [tv.SETTINGS_ROW]
        and layout.A not in s[0]
        and layout.B in s[0]
        and any("· 1 hidden" in t for t in s[0]),
    )
    layout.profiles_menu()
    layout.choose("Undo last change")
    tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "undid hidden profile")
    layout.observe(
        "hidden-17-undo-restored",
        lambda s: layout.order(s, layout.A, layout.B) and all("hidden" not in t for t in s[0]),
    )

    # 6. All apps hidden: verify calm empty-Home card, Unavailable hidden section, safe rail focus, All apps reachability, and Undo restore.
    layout.profiles_menu()
    full_export = layout.export()
    all_hidden = json.loads(json.dumps(full_export))
    all_hidden.setdefault("home", {})["hidden"] = list(all_hidden.get("home", {}).get("order", [])) + [missing]
    layout.push_profile(json.dumps(all_hidden, indent=2))
    layout.preview(
        "hidden-18-all-hidden-preview",
        lambda s: any(
            "will be hidden from Home." in t
            and "Unavailable hidden:" in t
            and missing in t
            for t in s["visible"]
        ),
    )
    tv.press("KEYCODE_DPAD_LEFT")
    layout.profile_case("hidden-19-all-hidden-see", lambda s: [t.lower() for t in s["focused"]] == ["see on home"])
    tv.press("KEYCODE_DPAD_CENTER")
    tv.wait_for(
        layout.snapshot,
        lambda s: any("All apps hidden from Home" in t for t in s[0]),
        "hidden-20-all-hidden-see-home",
    )
    tv.press("KEYCODE_BACK")
    layout.profile_case("hidden-20b-back-to-review", lambda s: [t.lower() for t in s["focused"]] == ["see on home"])
    tv.press("KEYCODE_DPAD_RIGHT")
    layout.profile_case("hidden-20c-back-to-cancel", lambda s: [t.lower() for t in s["focused"]] == ["cancel"])
    layout.applies()
    tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "applied all-hidden profile")
    layout.observe(
        "hidden-21-all-hidden-home",
        lambda s: s[1] == ["Layout profile"]
        and "All apps hidden from Home" in s[0]
        and layout.A not in s[0]
        and layout.B not in s[0],
    )
    # Confirm empty-hidden card is non-focusable and pressing Right keeps focus safely in rail.
    cards = [n for n in tv.window_nodes() if n.get("resource-id") == ALL_HIDDEN_CARD_ID]
    assert len(cards) == 1 and cards[0].get("focusable") == "false", cards
    tv.press("KEYCODE_DPAD_RIGHT")
    tv.wait_for(tv.selected_row, lambda v: v == "Layout profile", "Right stays in rail when empty")
    tv.press("KEYCODE_DPAD_UP")
    tv.wait_for(tv.selected_row, lambda v: v == tv.ALL_APPS_ROW, "Up reaches All apps")
    tv.press("KEYCODE_DPAD_RIGHT")
    tv.wait_for(tv.selected_row, lambda v: v == tv.ALL_APPS_ROW, "Right stays on All apps when empty")
    layout.capture("home-all-apps-hidden")

    # Open All apps from empty Home and confirm installed apps remain reachable.
    tv.press("KEYCODE_DPAD_CENTER")
    seek_all_apps(layout.A)
    tv.press("KEYCODE_BACK")
    tv.wait_for(tv.selected_row, lambda v: v == tv.ALL_APPS_ROW, "Back returns to All apps on empty Home")

    # Restore clean visible state via Undo so subsequent instrumentation tests start clean.
    layout.profiles_menu()
    layout.choose("Undo last change")
    tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "restored visible apps after all-hidden")
    layout.restart()
    layout.observe(
        "hidden-22-clean-restored",
        lambda s: s[1] == [tv.SETTINGS_ROW] and layout.order(s, layout.A, layout.B),
    )
    # 7. v4 pkg: target + newApps.tv=hide: verify review lines, All apps New badge, one-press promote, and key-style preservation.
    layout.profiles_menu()
    v4_pkg = f"pkg:{tv.FIXTURE}"
    v4_profile = {
        "version": 1,
        "home": {
            "order": [v4_pkg, layout.ID_B],
            "hidden": [],
            "shown": [v4_pkg],
            "newApps": {"tv": "hide", "standard": "hide", "position": "end"},
        },
    }
    layout.push_profile(json.dumps(v4_profile, indent=2))
    layout.preview(
        "hidden-23-v4-newapps-preview",
        lambda s: any(
            "• New apps: show -> hide (TV apps)" in t
            and "Matched by package: 1 app" in t
            and f"{v4_pkg} -> {layout.ID_A}" in t
            for t in s["visible"]
        ),
    )
    layout.applies()
    tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "applied v4 newApps profile")
    layout.observe(
        "hidden-24-v4-home-policy-hidden",
        lambda s: layout.A in s[0] and layout.B not in s[0],
    )
    open_all_apps_from_home()
    new_state = seek_all_apps(f"{layout.B} · New app")
    assert "New" in new_state["texts"], new_state
    assert f"{layout.B}: ○ Hidden" in new_state["descs"], new_state
    tv.press("KEYCODE_DPAD_RIGHT")
    wait_all_apps("hidden-25-new-vis-col", lambda s: s["focused"] == f"{layout.B}: ○ Hidden")
    tv.press("KEYCODE_DPAD_CENTER")
    wait_all_apps(
        "hidden-26-new-promoted",
        lambda s: s["focused"] == f"{layout.B}: ✓ On Home"
        and s["status"] == f"{layout.B} shown on Home."
        and f"{layout.B} · New app" not in s["descs"],
    )
    tv.press("KEYCODE_BACK")
    layout.observe(
        "hidden-27-v4-promoted-on-home",
        lambda s: layout.order(s, layout.A, layout.B),
    )
    layout.profiles_menu()
    exported_v4 = layout.export()
    assert exported_v4["version"] == 1, exported_v4
    assert v4_pkg in exported_v4["home"]["order"], exported_v4
    assert v4_pkg in exported_v4["home"]["shown"] and layout.ID_B in exported_v4["home"]["shown"], exported_v4
    layout.choose("Reset to default layout")
    layout.profile_case("hidden-28-reset-after-v4", lambda s: [t.lower() for t in s["focused"]] == ["cancel"])
    layout.applies()
    tv.wait_for(tv.resumed_activity, lambda a: a == layout.PILOT_ACTIVITY, "clean reset after v4 newApps check")
    layout.restart()
    layout.observe(
        "hidden-29-clean-restored",
        lambda s: s[1] == [tv.SETTINGS_ROW] and layout.order(s, layout.A, layout.B),
    )
    print("Hidden apps, All apps launch/return, v3 hidden diff/preview, empty Home, v4 New badge/pkg:, and Undo verified.", flush=True)


if __name__ == "__main__":
    assert tv.adb("emu", "avd", "name").splitlines()[0] == os.environ["PILOT_TEST_AVD"]
    run()
