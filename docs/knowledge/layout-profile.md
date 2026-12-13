---
type: guide
title: "Offline TV layout profiles"
tags: [android-tv, remote, profiles]
---

# Offline TV layout profiles

Open Mirror from Apps. Device settings stays at the top and **Layout profile** stays below the installed apps. An export records the same order you saved with the remote. The pilot uses local Android files and has no network permission.

## Transfer and edit

On a TV with a usable document picker, connect a writable USB drive and choose **Layout profile → Export with file picker**. Save the JSON file to the drive. Edit a copy on your computer, reconnect the drive and choose **Preview with file picker**. Choose the edited file from the drive.

For a TV without a usable picker, install the pilot debug build and authorize your development computer for Android debugging. A data USB connection works on models with a debugging port. A paired local wireless ADB connection also works without internet. Open **Layout profile → Export transfer file** and wait for **Exported layout-export.json**.

On the development computer, as the account with the paired Android SDK tools, substitute your TV's serial from `adb devices -l` and run:

```sh
serial='YOUR_TV_SERIAL'
adb -s "$serial" exec-out run-as com.georgebuilds.tvhome.pilot cat files/layout-export.json > layout-export.json
```

Version 1 is a UTF-8 JSON object with the integer `version` and an `order` array. Each entry is a full `package/fully.qualified.Activity` component string. Preserve those IDs even when two apps have the same visible label. The following profile places the second test fixture first when both fixture entries are installed.

```json
{
  "version": 1,
  "order": [
    "com.georgebuilds.tvhome.fixture/com.georgebuilds.tvhome.fixture.SecondFixture",
    "com.georgebuilds.tvhome.fixture/com.georgebuilds.tvhome.fixture.FixtureScreen"
  ]
}
```

To edit your own export with a local coding assistant, ask it to reorder the strings in `order` and keep the version and IDs intact. This example works offline without an assistant. On the development computer, using the same account and shell, run:

```sh
python3 - <<'PY'
import json
from pathlib import Path

profile = json.loads(Path("layout-export.json").read_text(encoding="utf-8"))
apps = profile["order"]
if len(apps) < 2:
    raise SystemExit("Install at least two TV apps before swapping them.")
apps[0], apps[1] = apps[1], apps[0]
Path("layout-edited.json").write_text(json.dumps(profile, indent=2) + "\n", encoding="utf-8")
PY
adb -s "$serial" shell -T "run-as com.georgebuilds.tvhome.pilot sh -c 'cat > files/import.tmp && mv files/import.tmp files/layout-import.json'" < layout-edited.json
```

Select **Preview transfer file**. The preview lists apps in proposed order, with their former positions beside moved apps. Unavailable components appear at the end of the preview and are skipped. Installed apps omitted from the profile follow the listed apps in their current relative order. A file or storage error leaves the layout and any previous undo available, even before restarting the pilot. The reader rejects duplicate IDs, unexpected fields, unsupported versions and files larger than 512 KiB.

**Cancel** is selected first. Press OK or Back to close the preview and keep the current order. To accept it, select **Apply** and press OK. If the catalog changes while reviewing, review the updated preview. Open **Layout profile → Undo last import** to restore the order from just before Apply, even after restarting the pilot. A subsequent import replaces that undo. Saving a later manual reorder clears it.
