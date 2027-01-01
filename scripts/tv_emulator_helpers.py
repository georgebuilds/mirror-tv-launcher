"""Shared adb and uiautomator helpers for the retained host-side Android TV scripts."""
import importlib.util
import json
import os
from pathlib import Path
import re
import subprocess
import time

_spec = importlib.util.spec_from_file_location("tv_return", Path(__file__).with_name("test-tv-app-return.py"))
tv = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(tv)

A = tv.FIXTURE_ROW
B = "TV Pilot Second Fixture"
EVIDENCE = Path(os.environ.get("PILOT_EVIDENCE", "build/tv-evidence"))
PILOT_ACTIVITY = tv.PILOT + "/.HomeScreen"
PROFILE_ACTIVITY = tv.PILOT + "/.ProfileScreen"
ALL_APPS_ACTIVITY = tv.PILOT + "/.AllAppsScreen"
ID_A = tv.FIXTURE + "/" + tv.FIXTURE + ".FixtureScreen"
ID_B = tv.FIXTURE + "/" + tv.FIXTURE + ".SecondFixture"

STATUS_ID = f"{tv.PILOT}:id/all_apps_status"
SUMMARY_ID = f"{tv.PILOT}:id/all_apps_summary"
COUNTER_ID = f"{tv.PILOT}:id/all_apps_counter"
NON_APP_SUFFIXES = (": ✓ On Home", ": ○ Hidden", ": App info")

PROFILE_ORDER = [
    "Edit on your phone",
    "Theme",
    "Mode",
    "Font",
    "Tile corners",
    "Tile shadow",
    "Tile labels",
    "Card opacity",
    "Rest screen now",
    "Ambient timer",
    "Ambient display",
    "Export transfer file",
    "Preview transfer file",
    "Export with file picker",
    "Preview with file picker",
    "Undo last change",
    "Reset to default layout",
    "This TV name",
    "Sync source",
    "Sync now",
    "Review update",
]


def snapshot():
    nodes = list(tv.window_nodes())
    labels = [
        n.get("text") or n.get("content-desc")
        for n in nodes
        if n.get("package") == tv.PILOT and (n.get("text") or n.get("content-desc"))
    ]
    focus = [
        n.get("content-desc")
        for n in nodes
        if n.get("package") == tv.PILOT and n.get("focused") == "true" and n.get("content-desc")
    ]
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


def order(state, first, second):
    labels, _ = state
    return first in labels and second in labels and labels.index(first) < labels.index(second)


def restart():
    old_pids = tv.adb("shell", f"pidof {tv.PILOT} || true").split()
    tv.adb("shell", "am", "force-stop", tv.PILOT)
    launch = tv.adb("shell", "am", "start", "-W", "-n", PILOT_ACTIVITY)
    launch_status = re.search(r"(?mi)^Status: (ok|timeout|error)$", launch)
    # Android can report a launch timeout while Home is on its way to gaining focus.
    deadline = time.monotonic() + 30
    state = None
    hierarchy = "not read"

    def observe_focus():
        nonlocal state, hierarchy
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            return "deadline reached before checking launcher readiness"
        try:
            runtime = tv.adb("shell", f"printf 'pid='; pidof {tv.PILOT} || echo; "
                             "dumpsys activity activities; dumpsys window | grep mCurrentFocus || true",
                             timeout=min(8, remaining))
        except (subprocess.TimeoutExpired, subprocess.CalledProcessError):
            return "launcher readiness unavailable"
        pid_line, _, activity_window_dump = runtime.partition("\n")
        pids = pid_line.removeprefix("pid=").split()
        activity = tv.resumed_component(activity_window_dump)
        window = next((tv.activity_component(line) for line in activity_window_dump.splitlines()
                       if "mCurrentFocus=" in line), None)
        state = {"pids": pids, "resumed": activity, "window": window}
        if (not pids or not set(pids).isdisjoint(old_pids) or activity != PILOT_ACTIVITY
                or window not in (PILOT_ACTIVITY, f"{tv.PILOT}/{tv.PILOT}.HomeScreen")):
            return "new launcher process with focused Home window not ready"

        started = time.monotonic()
        read_seconds = min(tv.HIERARCHY_READ_SECONDS, int(deadline - started))
        if read_seconds < tv.MIN_GUEST_DUMP_SECONDS + tv.ADB_TRANSPORT_SECONDS:
            raise AssertionError("Restart observation budget cannot fit a complete hierarchy read.")
        try:
            row = tv.selected_row(timeout=read_seconds)
            if row == tv.SETTINGS_ROW:
                result = row
            elif row is None:
                result = "no focused Home tile"
            else:
                result = "another Home tile focused"
        except tv.HierarchyUnavailable as unavailable:
            result = str(unavailable)
        except tv.HierarchyCleanupUnconfirmed as unconfirmed:
            hierarchy = f"{unconfirmed} after {time.monotonic() - started:.2f}s"
            raise
        observed_at = time.monotonic()
        hierarchy = f"{result} after {observed_at - started:.2f}s"
        if observed_at >= deadline:
            raise AssertionError("Restart observation deadline reached.")
        return result

    try:
        tv.wait_for(observe_focus, lambda value: value == tv.SETTINGS_ROW,
                    "settings selected on restart", deadline=deadline)
    except (AssertionError, tv.HierarchyCleanupUnconfirmed) as failure:
        status = launch_status[1] if launch_status else "unreported"
        summary = ("Stopped restart observation before another hierarchy read."
                   if isinstance(failure, tv.HierarchyCleanupUnconfirmed) else str(failure))
        raise type(failure)(f"{summary} Launch status {status}. Previous PIDs {old_pids}. "
                            f"Last launcher state {state}. Last hierarchy {hierarchy}.") from None


def screen():
    nodes = list(tv.window_nodes())
    return {
        "visible": [n.get("text") for n in nodes if n.get("text") and n.get("package") == tv.PILOT],
        "focused": [n.get("text") for n in nodes if n.get("focused") == "true" and n.get("text")],
        "selected": [n.get("text") for n in nodes if n.get("selected") == "true" and n.get("text")],
    }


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
    subprocess.run(
        ["adb", "shell", "-T", f"run-as {tv.PILOT} sh -c 'cat > files/import.tmp && mv files/import.tmp files/layout-import.json'"],
        input=content.encode("utf-8"),
        check=True,
        timeout=60,
    )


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
    print(
        name,
        json.dumps(
            {
                "focused": state["focused"],
                "status": state["status"],
                "summary": state["summary"],
                "counter": state["counter"],
            }
        ),
        flush=True,
    )
    return state


def parse_counter(counter):
    match = re.fullmatch(r"(\d+) of (\d+)", counter or "")
    if not match:
        return None
    return int(match.group(1)), int(match.group(2))


def seek_all_apps(target_label):
    state = wait_all_apps(
        "all-apps-ready",
        lambda s: s["focused"] is not None and parse_counter(s["counter"]) is not None,
    )
    for _ in range(2):
        if not state["focused"].endswith(NON_APP_SUFFIXES):
            break
        prev_focus = state["focused"]
        tv.press("KEYCODE_DPAD_LEFT")
        state = wait_all_apps(
            "all-apps-step-left",
            lambda s: s["focused"] is not None and s["focused"] != prev_focus,
        )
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
