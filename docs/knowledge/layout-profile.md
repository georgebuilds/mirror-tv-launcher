---
type: guide
title: "Offline TV layout profiles"
description: "Customize Mirror with an offline versioned JSON file and use the remote to review, apply, or undo changes."
tags: [android-tv, remote, profiles]
---

# Offline TV layout profiles

Mirror starts with a Spruce grid of six apps per page. From the first app column, press Left for Device settings, then Down for Layout profile. From either system control, press Right to return to the last app. On a fresh start, Device settings is immediately reachable while the catalog loads. Hold OK on an app to move it. Arrows move within the app area, a fresh OK saves, and Back cancels.

## Transfer and edit

Open **Layout profile** and export to a USB drive or other local document provider. Edit a copy on a computer. For example, ask a local assistant to set the theme to `warm-paper` and the layout to `list`, and to keep the component IDs intact.

```json
{
  "version": 2,
  "order": [],
  "theme": "spruce-night",
  "layout": "grid"
}
```

The other theme is `warm-paper`. The other layout is `list`. In v2, omitting a visual field uses the default for that field. Fill `order` with the complete component IDs from a real export. Installed apps left out of the file follow in their current order. Unavailable v2 entries remain saved for when those apps return. Version 1 files still import app order and preserve the active appearance. Unavailable IDs in a v1 file are reported and skipped.

Choose **Preview with file picker** to inspect an edited file. Invalid UTF-8 or JSON, unsupported fields or values, duplicate IDs, and files over 512 KiB are rejected before review. Review the new order and appearance and any unavailable entries. **See on Home** opens a remote-navigable preview. Back returns to review. Cancel leaves the active settings and Undo untouched. Apply rechecks the app catalog and stored profile before writing.

**Undo last import** restores the prior order and appearance once, including after an app restart. Reset uses the same review and can be undone. A changed couch reorder clears the previous import Undo.

## Debug transfer on TVs without a file picker

The private debug build exposes transfer file actions. Release builds use the document picker and local remote actions.

Choose **Export transfer file** on the TV. Use an authorized USB or local ADB connection and substitute the target serial from `adb devices -l`.

```sh
serial='YOUR_TV_SERIAL'
adb -s "$serial" exec-out run-as com.georgebuilds.tvhome.pilot cat files/layout-export.json > layout-export.json
adb -s "$serial" shell -T "run-as com.georgebuilds.tvhome.pilot sh -c 'cat > files/import.tmp && mv files/import.tmp files/layout-import.json'" < layout-edited.json
```

Choose **Preview transfer file** and review the result on the TV. Mirror keeps the active layout in application-private storage. You can remove the drive after importing. A physical trial should check remote timing, overscan, contrast, and whether that television exposes a local document picker.

[TV pilot design and provenance](pilot.md)
