#!/usr/bin/env python3
"""Inspect the packaged manifests, resources and DEX of both flavors across debug and release builds."""
import argparse
import os
import re
from pathlib import Path
import subprocess
import zipfile

aapt = Path(os.environ["ANDROID_HOME"]) / "build-tools/36.0.0/aapt"

VARIANTS = (
    ("foss", "debug", Path("app/build/outputs/apk/foss/debug/app-foss-debug.apk")),
    ("foss", "release", Path("app/build/outputs/apk/foss/release/app-foss-release-unsigned.apk")),
    ("play", "debug", Path("app/build/outputs/apk/play/debug/app-play-debug.apk")),
    ("play", "release", Path("app/build/outputs/apk/play/release/app-play-release-unsigned.apk")),
)


def extract_element_block(xml_tree: str, element_name: str) -> str:
    lines = xml_tree.splitlines()
    start = None
    indent = 0
    marker = f"E: {element_name}"
    for idx, line in enumerate(lines):
        stripped = line.lstrip(" ")
        if stripped == marker or stripped.startswith(f"{marker} "):
            start = idx
            indent = len(line) - len(stripped)
            break
    assert start is not None, f"XML tree is missing <{element_name}>"
    block = [lines[start]]
    for line in lines[start + 1 :]:
        if line.strip() and (len(line) - len(line.lstrip(" "))) <= indent:
            break
        block.append(line)
    return "\n".join(block)


def extract_exclude_rules(block: str) -> set[tuple[str, str]]:
    lines = block.splitlines()
    rules: set[tuple[str, str]] = set()
    idx = 0
    while idx < len(lines):
        stripped = lines[idx].lstrip(" ")
        assert not (stripped == "E: include" or stripped.startswith("E: include ")), (
            f"Unexpected <include> in backup rule block:\n{block}"
        )
        if stripped == "E: exclude" or stripped.startswith("E: exclude "):
            exclude_indent = len(lines[idx]) - len(stripped)
            domain = None
            path = None
            idx += 1
            while idx < len(lines):
                line = lines[idx]
                if line.strip() and (len(line) - len(line.lstrip(" "))) <= exclude_indent:
                    break
                domain_match = re.search(r'A:\s+(?:android:)?domain(?:\([^)]*\))?="([^"]+)"', line)
                if domain_match:
                    domain = domain_match.group(1)
                path_match = re.search(r'A:\s+(?:android:)?path(?:\([^)]*\))?="([^"]+)"', line)
                if path_match:
                    path = path_match.group(1)
                idx += 1
            assert domain is not None and path is not None, f"Incomplete <exclude> rule in:\n{block}"
            rules.add((domain, path))
            continue
        idx += 1
    return rules


REQUIRED_BACKUP_EXCLUDES = {
    ("sharedpref", "."),
    ("file", "."),
    ("database", "."),
    ("root", "."),
    ("external", "."),
}


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--release-only", action="store_true", help="Inspect just the unsigned release APKs")
args = parser.parse_args()

for flavor, build_type, apk in VARIANTS:
    if args.release_only and build_type != "release":
        continue
    if not apk.is_file():
        raise AssertionError(f"Expected built APK at {apk}")

    def dump(*args):
        return subprocess.check_output([aapt, "dump", *args], text=True)

    badging = dump("badging", apk).splitlines()
    for sdk in ("sdkVersion:'26'", "targetSdkVersion:'37'"):
        assert sdk in badging, f"{apk}: missing {sdk} in packaged SDK bounds"

    manifest = dump("xmltree", apk, "AndroidManifest.xml")
    for category in ("DEFAULT", "HOME", "LEANBACK_LAUNCHER"):
        assert f'"android.intent.category.{category}"' in manifest, f"{apk}: missing category {category}"

    queries = extract_element_block(manifest, "queries")
    for required_query in (
        '"android.intent.action.MAIN"',
        '"android.intent.category.HOME"',
        '"android.intent.category.LEANBACK_LAUNCHER"',
        '"android.intent.category.LAUNCHER"',
        '"android.settings.HOME_SETTINGS"',
        '"android.intent.action.VIEW"',
        '"vnd.android.cursor.item/channel"',
        '"vnd.android.cursor.dir/channel"',
        '"android.media.tv.TvInputService"',
        '"android.media.tv"',
    ):
        assert required_query in queries, f"{apk}: missing {required_query} in merged <queries>"

    permissions = set(re.findall(r"uses-permission: name='([^']+)'", dump("permissions", apk)))
    assert permissions == {
        "android.permission.INTERNET",
        "android.permission.ACCESS_LOCAL_NETWORK",
    }, f"{apk}: unexpected permissions {permissions}"

    with zipfile.ZipFile(apk) as archive:
        names = set(archive.namelist())
        dex = b"".join(archive.read(name) for name in sorted(names) if name.endswith(".dex"))

    # The TV reads the phone editor's sources from the APK when it serves the page.
    for asset in ("editor.css", "editor-model.js", "editor-view.js", "sync-seal.js"):
        assert f"mirror-editor/{asset}" in names, f"{apk}: missing the phone editor's {asset}"

    resources = dump("--values", "resources", apk)
    dex_text = dex.decode("latin1")

    assert re.search(r"android:allowBackup\(.*?\)=\(type 0x12\)0x0$", manifest, re.MULTILINE), (
        f"{apk}: expected android:allowBackup=false in merged manifest"
    )
    for attr_name, res_name, sections in (
        ("dataExtractionRules", "pilot_data_extraction", ("cloud-backup", "device-transfer")),
        ("fullBackupContent", "pilot_backup_rules", ("full-backup-content",)),
    ):
        attr_match = re.search(rf"android:{attr_name}\(.*?\)=@(0x[0-9a-fA-F]+)$", manifest, re.MULTILINE)
        assert attr_match is not None, f"{apk}: merged manifest is missing android:{attr_name}"
        res_id = attr_match.group(1).lower()
        res_match = re.search(
            rf"resource\s+{re.escape(res_id)}\s+com\.georgebuilds\.tvhome\.pilot:xml/{res_name}:.*\n\s+\(string8\) \"([^\"]+)\"",
            resources,
            re.IGNORECASE,
        )
        assert res_match is not None, f"{apk}: missing packaged xml/{res_name} matching {res_id}"
        xml_tree = dump("xmltree", apk, res_match.group(1))
        for section in sections:
            block = extract_element_block(xml_tree, section)
            excludes = extract_exclude_rules(block)
            assert REQUIRED_BACKUP_EXCLUDES.issubset(excludes), (
                f"{apk}: xml/{res_name} <{section}> missing required excludes; found {excludes}"
            )

    service_xml_match = re.search(
        r"com\.georgebuilds\.tvhome\.pilot:xml/home_button_service:.*\n\s+\(string8\) \"([^\"]+)\"",
        resources,
    )
    if flavor == "foss":
        assert service_xml_match is not None, f"{apk}: missing xml/home_button_service resource"
        metadata = dump("xmltree", apk, service_xml_match.group(1))
        for flag in ("isAccessibilityTool", "canRetrieveWindowContent"):
            assert re.search(rf"android:{flag}\(.*?\)=\(type 0x12\)0x0$", metadata, re.MULTILINE), (
                f"{apk}: expected {flag}=false in home_button_service.xml"
            )
        assert "accessibilityEventTypes" not in metadata, f"{apk}: unexpected accessibilityEventTypes"
    else:
        assert service_xml_match is None, f"{apk}: play must not bundle xml/home_button_service"
        assert "res/xml/home_button_service.xml" not in names, f"{apk}: play must not bundle home_button_service.xml"
        for name in sorted(names):
            if name.startswith("res/") and name.endswith(".xml"):
                xml_tree = dump("xmltree", apk, name)
                assert "E: accessibility-service" not in xml_tree, (
                    f"{apk}: play must not bundle accessibility-service XML ({name})"
                )

    foss_only_markers = {
        "manifest": [
            "HomeButtonService",
            "android.permission.BIND_ACCESSIBILITY_SERVICE",
            "android.accessibilityservice.AccessibilityService",
        ],
        "resources": [
            "home_button_service",
            "home_button_off",
            "home_button_waiting",
            "home_button_on",
            "Mirror Home button",
            "Open Accessibility Settings",
            "Allow restricted settings",
            "Waiting for Mirror Home button",
            "Press Home once to test.",
            "Open Home button test",
        ],
        "DEX": [
            "/HomeButtonService;",
            "Landroid/accessibilityservice/AccessibilityService;",
            "android.settings.ACCESSIBILITY_SETTINGS",
            "homeButtonPreviouslyBound",
            "home_setup_foss",
        ],
    }
    for kind, payload in (("manifest", manifest), ("resources", resources), ("DEX", dex_text)):
        for marker in foss_only_markers[kind]:
            present = marker in payload
            if present != (flavor == "foss"):
                raise AssertionError(f"{apk} ({flavor}/{build_type}) {kind}: unexpected presence={present} for {marker!r}")

    # Neither flavor may ship ADB workaround commands or OEM package blocklists.
    for kind, payload in (("manifest", manifest), ("resources", resources), ("DEX", dex_text)):
        for forbidden in ("pm disable-user", "adb shell", "launcherx", "setupwraith"):
            assert forbidden not in payload, f"{apk} {kind}: forbidden marker {forbidden!r}"

    # Play must never carry accessibility onboarding copy, settings actions, or workarounds.
    if flavor == "play":
        lower_resources = resources.lower()
        lower_dex = dex_text.lower()
        for forbidden_copy in (
            "accessibility",
            "restricted settings",
            "home button override",
            "mirror home button",
            "pm disable",
        ):
            assert forbidden_copy not in lower_resources, (
                f"{apk} resources: prohibited play copy {forbidden_copy!r}"
            )
        for forbidden_dex in (
            "landroid/accessibilityservice/accessibilityservice;",
            "accessibility_settings",
            "bind_accessibility_service",
            "accessibilityactivity",
            "homebuttonservice",
            "homebuttonbinding",
            "fosshomesetupprefs",
            "allow restricted settings",
            "open accessibility settings",
            "mirror home button",
            "home button override",
        ):
            assert forbidden_dex not in lower_dex, f"{apk} DEX: prohibited play symbol/string {forbidden_dex!r}"

    print(f"{apk}: native filters, HOME query, and {flavor}/{build_type} isolation verified")
