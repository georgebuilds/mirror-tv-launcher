#!/usr/bin/env python3
"""Inspect the packaged manifests, resources and unshrunk DEX of both variants."""
import os
import re
from pathlib import Path
import subprocess
import zipfile

aapt = Path(os.environ["ANDROID_HOME"]) / "build-tools/36.0.0/aapt"
for flavor in ("foss", "play"):
    apk = Path(f"app/build/outputs/apk/{flavor}/debug/app-{flavor}-debug.apk")

    def dump(*args):
        return subprocess.check_output([aapt, "dump", *args], text=True)

    manifest = dump("xmltree", apk, "AndroidManifest.xml")
    for category in ("DEFAULT", "HOME", "LEANBACK_LAUNCHER"):
        assert f'"android.intent.category.{category}"' in manifest
    permissions = set(re.findall(r"uses-permission: name='([^']+)'", dump("permissions", apk)))
    assert permissions == {"android.permission.INTERNET", "android.permission.ACCESS_LOCAL_NETWORK"}
    if flavor == "foss":
        metadata = dump("xmltree", apk, "res/xml/home_button_service.xml")
        for flag in ("isAccessibilityTool", "canRetrieveWindowContent"):
            assert re.search(rf"android:{flag}\(.*?\)=\(type 0x12\)0x0$", metadata, re.MULTILINE)
        assert "accessibilityEventTypes" not in metadata
    resources = dump("--values", "resources", apk)
    with zipfile.ZipFile(apk) as archive:
        dex = b"".join(archive.read(name) for name in archive.namelist() if name.endswith(".dex"))
    markers = {
        "manifest": ["HomeButtonService", "android.permission.BIND_ACCESSIBILITY_SERVICE",
                     "android.accessibilityservice.AccessibilityService"],
        "resources": ["home_button_service", "home_button_off", "home_button_on", "Mirror Home button"],
        "DEX": [b"/HomeButtonService;", b"Landroid/accessibilityservice/AccessibilityService;",
                b"android.settings.ACCESSIBILITY_SETTINGS"],
    }
    for kind, payload in (("manifest", manifest), ("resources", resources), ("DEX", dex)):
        for marker in markers[kind]:
            if (marker in payload) != (flavor == "foss"):
                raise AssertionError(f"{flavor} {kind}: unexpected presence/absence of {marker}")
    for payload in (manifest, resources, dex.decode("latin1")):
        assert "pm disable-user" not in payload
    print(f"{apk}: native filters and {flavor} manifest, resources and DEX verified")
