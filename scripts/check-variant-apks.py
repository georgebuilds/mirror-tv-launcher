#!/usr/bin/env python3
"""Inspect the packaged manifests, resources and DEX of both flavors across debug and release builds."""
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


def extract_queries_block(manifest_tree: str) -> str:
    lines = manifest_tree.splitlines()
    start = None
    indent = 0
    for idx, line in enumerate(lines):
        if "E: queries" in line:
            start = idx
            indent = len(line) - len(line.lstrip(" "))
            break
    assert start is not None, "Merged manifest is missing <queries>"
    block = [lines[start]]
    for line in lines[start + 1 :]:
        if line.strip() and (len(line) - len(line.lstrip(" "))) <= indent:
            break
        block.append(line)
    return "\n".join(block)


for flavor, build_type, apk in VARIANTS:
    if not apk.is_file():
        raise AssertionError(f"Expected built APK at {apk}")

    def dump(*args):
        return subprocess.check_output([aapt, "dump", *args], text=True)

    manifest = dump("xmltree", apk, "AndroidManifest.xml")
    for category in ("DEFAULT", "HOME", "LEANBACK_LAUNCHER"):
        assert f'"android.intent.category.{category}"' in manifest, f"{apk}: missing category {category}"

    queries = extract_queries_block(manifest)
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
    for asset in ("editor.css", "editor-model.js", "editor-view.js"):
        assert f"mirror-editor/{asset}" in names, f"{apk}: missing the phone editor's {asset}"

    resources = dump("--values", "resources", apk)
    dex_text = dex.decode("latin1")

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
