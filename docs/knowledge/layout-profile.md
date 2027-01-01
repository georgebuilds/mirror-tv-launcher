---
type: guide
title: "Offline TV layout profiles"
description: "Customize Mirror with an offline versioned JSON file and use the remote to review, apply, or undo changes."
tags: [android-tv, remote, profiles]
---

# Offline TV layout profiles

Mirror starts with a Lumen Dark grid of six apps per page. From the first app column, press Left for **Device settings**, Down for **All apps**, and Down again for **Layout profile**. From any rail control, press Right to return to the last visible app (or stay on the rail when no apps are visible). On a fresh start, Device settings is immediately reachable while the catalog loads. Hold OK on an app to move it. Arrows move within the app area, a fresh OK saves, and Back cancels. Press Menu or Info on a focused app tile to open Android system **App info** directly and return to that exact tile with Back. When at least one installed native TV app is explicitly hidden, the page footer appends the hidden count.

## Hiding apps, sideloaded apps, and All apps

Open **All apps** from the control rail to browse every installed TV app and sideloaded standard (`CATEGORY_LAUNCHER`-only) app in alphabetical order. Native TV apps default to visible on Home unless listed in `hidden`; pure standard Android apps default to hidden from Home with a `Standard` badge until promoted into `shown`. Hybrid apps that expose both a Leanback TV activity and a phone `CATEGORY_LAUNCHER` activity appear once using their TV entrypoint.

Each row has three horizontal cells: press OK on the left App cell to launch the app (even while hidden from Home; Back returns to that exact row in **All apps**), press Right into the Visibility column and press OK to toggle between `✓ On Home` and `○ Hidden`, or press Right again into the `App info` column (or press Menu / Info from any column) to open Android's system **App info** page for force-stop, clear cache, permissions, or uninstall. Up and Down stay inside the active column so you can toggle or inspect several apps in sequence, and returning via Back restores the exact row and column (or the nearest neighbor if the app was uninstalled while inside **App info**).

Visibility toggles save immediately and participate in session-aware **Undo last change**. Multiple hide and promote toggles in one **All apps** visit collapse into a single Undo snapshot captured on entry; toggling back to that starting visibility state before leaving restores the previous Undo snapshot untouched. Newly installed TV apps default to visible on Home unless listed in `hidden`, and newly installed standard apps default to hidden from Home unless listed in `shown`. Promoted apps without a 16:9 TV banner render their icon on a centered rounded plate on Home Grid and List views. If every installed app is hidden, Home shows a calm card directing you to **All apps**.

## On-TV appearance quick settings

Open **Layout profile** to adjust **Theme** (`Lumen`, `Hearth`, `Glade`, `Filament`) and **Mode** (`Dark`, `Light`) directly from the TV remote without leaving the launcher. **Layout profile** uses the same palette tokens and 5% overscan insets as Home, so pressing OK or Left/Right on **Theme** or **Mode** repaints the menu immediately and announces the new setting.

Appearance changes save immediately to the single canonical stored profile and participate in session-aware **Undo last change**. The first change in a menu visit stores the state captured on entry in the Undo slot; cycling back to that starting appearance before leaving restores whatever Undo snapshot existed before the visit.

## Home card opacity

Set `appearance.cardOpacityPercent` to a whole number from 0 to 100. Use Left and Right on **Layout profile → Card opacity** to adjust it in 10-point steps. **Look → Card opacity** in the phone editor lets you pick any whole number. You can also set it in a profile, for example `"appearance": { "cardOpacityPercent": 60 }`.

At 100, Home uses solid card backgrounds. This is the default. Lower values reveal the dimmed wallpaper, or the selected theme's own backdrop when a wallpaper is unavailable. At 0, the background fill disappears. The setting covers app tiles, the control rail, and panels. Text, icons, app artwork, and the focus indicator stay opaque. As opacity decreases, secondary card text shifts toward the theme's stronger primary text color. Translucent cards have no resting border or elevation shadow. Screen Rest keeps its black canvas.

With wallpaper, start at 60% card opacity and 55% dimming. The TV and phone editor suggest raising either value when low opacity and dimming may make text harder to read. Every opacity value remains available. See the [recommended ranges in Config Docs](https://georgebuilds.github.io/mirror-tv-launcher/docs/#wallpaper-contrast).

## Custom Home wallpaper

Keep a static PNG, WebP, or JPEG in an `assets/` folder alongside your [Profile Sync file](profile-sync.md). For a profile at `living-room/profile.json`, this example loads `living-room/assets/wallpaper.webp`.

```json
{
  "version": 1,
  "appearance": {
    "wallpaper": {
      "source": "assets/wallpaper.webp",
      "dimPercent": 55
    }
  }
}
```

Mirror fills Home with a center crop and blends in the theme background color. Set `dimPercent` to an integer from 0 to 100. The default is 55. Higher values darken the image in dark mode and lighten it in light mode. A shared panel keeps the Home title and subtitle legible. The page number has its own label. Screen Rest keeps its black canvas.

Use an image no larger than 4 MiB, with an encoded width of at most 3840 and an encoded height of at most 2160 pixels. Mirror checks those dimensions before applying EXIF orientation. It displays the image upright and fits its upright dimensions within 1920 by 1080 on all supported Android versions.

Mirror rejects image files that are cut short. An image that was already damaged before upload can still pass these checks.

Mirror keeps the last good image for the accepted source and path through offline use and restarts. Removing the field returns to the theme background. A private cache retains up to four recently used source and path combinations so Undo can reuse an image if it is still cached. Disconnect clears the active and Undo source association. Cached images become eligible again after Mirror accepts a profile from the same source, until the cache evicts them. A separately imported file preserves the path for editing and export without authorizing a remote source. Edits to this TV's accepted synced layout keep its source association.

## OLED-safe Ambient Glance and Screen Rest

Under **SCREEN REST** in **Layout profile**, Mirror offers **Rest screen now**, **Ambient timer** (`Off`, `5 min`, `10 min`, `15 min`, or `30 min`), and **Ambient display** (`Clock & panels`, `Clock only`, or `Blackout`). Timer and display changes save immediately and participate in session-aware **Undo last change** alongside Theme and Mode.

Screen Rest renders on a pure `#000000` OLED canvas across all four shipped themes and both Dark and Light color modes (`HomePalette.ambientOf(theme)` ignores Light mode so pixels stay off). When a clock or dimmed read-only LAN panels are shown, the stage sits inside the 5% TV overscan safe area plus a 16dp internal margin and shifts once per minute along a deterministic coprime `17x23` Lissajous orbit (`+-16dp`, 357 unique positions over 391 minutes, never stationary on consecutive minutes). In pure Blackout mode, manual entry shows a brief 2-second wake notice before going completely `#000000` with zero minute ticks.

Volume, mute, and power hardware keys pass straight through to Android without waking Screen Rest. Any other remote button (including OK, arrows, Back, or physical Home) wakes Mirror immediately on the same frame, restores the exact prior Home focus anchor, and swallows the entire key gesture (`ACTION_DOWN`, repeats, and matching `ACTION_UP`) so waking never launches a tile, enters Hold-OK reorder, or exits Mirror. Idle auto-rest is blocked while moving an app, saving, or previewing a layout. While resting, `FLAG_KEEP_SCREEN_ON` keeps the `#000000` canvas over the OS screensaver for up to 60 minutes, then clears automatically (and unconditionally on wake, pause, or stop) so OLED televisions still enter hardware standby for panel maintenance.

## Transfer and edit

Open **Layout profile** and export to a USB drive or other local document provider. Edit a copy on a computer. For example, ask a local assistant to set `theme` to `hearth`, `colorMode` to `light`, and `layout` to `list`, and to keep the component IDs intact.

```json
{
  "$schema": "https://georgebuilds.github.io/mirror-tv-launcher/schema/mirror-profile.v1.json",
  "version": 1,
  "home": {
    "order": []
  },
  "appearance": {
    "theme": "lumen",
    "colorMode": "dark",
    "layout": "grid",
    "railPosition": "left"
  }
}
```

Unified version 1 groups profile settings under `home` (`order` or up to 8 titled `sections`, `startFocus`, configurable `header` with `title`/`showTitle`/`subtitle`/`showSubtitle`, `hidden`, `shown`, `newApps`), `items` (per-target `label`, custom `thumbnail`, and Grid `showLabel`), `appearance` (`theme`, `colorMode`, `layout`, `railPosition`, `panelPlacement`, `font`, and `tiles` for `radius`/`shadow`/`showLabels`), `panels`, `screenRest`, `schedule` (up to 6 non-overlapping local-time windows), and `devices` (up to 8 conditional per-TV overlays). Shipped `theme` values are `lumen` (default), `hearth`, `glade`, and `filament`. Shipped `font` values are `system`, `atkinson`, `inter`, `literata`, and `plex-mono` (SIL OFL 1.1). Shipped `tiles.radius` tokens are `sharp`, `subtle`, `rounded`, `soft`, and `large`; shipped `tiles.shadow` tokens are `none`, `subtle`, `medium`, and `deep`. When Grid tile labels are hidden, artwork expands to fill the tile and the focused item name appears in the top status bar. Pre-launch `profiles_v3` and `profiles_v2` device storage migrates automatically on first boot into `profiles_v4` via `LegacyV3StorageMigrator`.

Choose **Theme default** independently for Font, Tile corners, and Tile shadow. Complete profiles leave an inherited field out. Any explicit style value stays selected across theme, mode, and scheduled changes, including System, Rounded, and None. The effective theme comes from the base profile, any matching device and local overrides, then the active schedule window.

| Theme | Typeface | Corners | Shadow | Home backdrop |
| --- | --- | --- | --- | --- |
| Lumen | Inter | Rounded | None | Cool glow at the upper right |
| Hearth | Literata | Soft | Subtle | Warm wash at the upper left |
| Glade | Atkinson Hyperlegible Next | Large | None | Broad green band |
| Filament | Inter | Sharp | None | Pink-to-teal or cyan top edge |

Look on the phone shows the draft's base theme and names the effective face. **See on Home** shows the packaged typeface and the candidate profile's active schedule. Screen Rest uses the resolved font on its black canvas.

**Beta upgrade.** Earlier beta exports and stored profiles that omitted System, Rounded, or None will now follow the theme for those fields. Explicit values still present in a profile, a device overlay, or a local override retain their meaning. Older v2/v3 preferences migrate to the same rules for omitted and explicit settings.

**App order updated** appears only when the proposed order differs from the sequence the TV already shows: the saved order, then any installed apps that it does not name. A file or phone send that only writes that sequence out in full is not reported as a move.

Choose **Preview with file picker** to inspect an edited file. Invalid UTF-8 or JSON, unsupported fields or values, duplicate IDs, overlapping `hidden`/`shown` IDs, and files over 512 KiB are rejected before review. Review shows explicit `Before -> After` lines for changed fields (including `Hidden apps` counts with newly hidden, newly shown, and unavailable app/input entries, `Shown apps` counts for promoted standard apps, `Custom labels` counts with `Set label`, `Rename`, `Reset label`, and unavailable label entries, plus `Ambient rest` summaries), added/updated/removed LAN panels alongside their GET URLs and refresh intervals, a compact `Unchanged:` summary (or a match notice when identical), custom-label port annotations (`PS5 · HDMI 1`), `(was hidden)`, and `(standard app)` markers in `Proposed order`, an honest notice when all installed items would be hidden, and any unavailable order, hidden, shown, or label entries. **See on Home** opens a remote-navigable preview of the resulting visible apps and hardware inputs with custom labels, vector port badges, and icon-plate tiles applied. Returning from the Home preview with Back restores focus to **See on Home** on the same review page. Cancel stays focused by default and leaves the active settings and Undo untouched. Apply rechecks the catalog and stored profile before writing.

Successive quick edits in **Layout profile** or **All apps** share one Undo during an editing session. Returning to that session’s starting layout restores its previous Undo entry.

**Undo last change** restores the prior order, hidden set, shown standard apps, custom labels, appearance, and Screen Rest settings once, including after an app restart. Reset uses the same review and can be undone. A changed couch reorder clears the previous Undo. Home-button onboarding preferences live in separate app-private storage and are never exported, imported, overwritten or cleared by profile operations or Undo. Manual **Default Home screen** setup (and on FOSS, the **Home button override** status row, restricted-settings note and test reopen action) remain available under **HOME SCREEN** in **Layout profile**.

The Kotlin core compares the effective profiles and supplies change data, unavailable entries and proposed positions to the TV. For a file without device overlays, it keeps the file order when listing unavailable Home, hidden and shown entries. With device overlays, it uses the resolved order for this TV. Review compares the stored appearance and schedule, while **See on Home** evaluates the proposed schedule for the current time.

## Package targets, `newApps`, and fleet manifests in unified v1

The Kotlin core's `LayoutProfileJson` writes the canonical documents used in file exports, phone drafts, and saved layout slots. It also writes the partial patches used in device overlays and in the slot's local override, preserving explicit JSON nulls for resets. The app reads external files, phone uploads, and Profile Sync payloads through strict `LayoutProfile.read()` validation. `ProfileJsonReader` enforces the 512 KiB limit, strict UTF-8 and raw string escapes before opening the JVM token cursor. It closes the cursor after decoding. The caller owns the input stream. The cursor consumes tokens on demand and follows the previous Android reader's lexical rules and diagnostics. For a final slash where a value is expected, the app uses the legacy diagnostics measured on API 26 and 36 reference emulators. Those measurements do not establish OEM parity. Other API levels report the cursor's line and column. The core validates the envelope and profile fields, assembles the complete profile, and checks each resolved device overlay. The layout store uses `LayoutProfile.readStoredDocument()` and `readStoredPatch()` to interpret saved slots with their compatible defaults.

Unified version 1 (`"version": 1`) is the single canonical profile schema emitted on export and validated on import (`LayoutProfile.read()`). Every profile carries the grouped domain structure (`home`, `items`, `appearance`, `panels`, `screenRest`, `schedule`, and `devices`) and supports package targets and `newApps` without version-gating:

- **Canonical v1 export**: Mirror always exports `"version": 1` with grouped domains, omitting default optional blocks (`home.header`, `home.newApps`, `appearance.panelPlacement` when `"top"`, theme-inherited `appearance.font`, `appearance.tiles.radius`, and `appearance.tiles.shadow`, empty `appearance.tiles`, default `screenRest`, empty `panels`/`schedule`/`devices`) so exported profiles stay concise and round-trip cleanly against the published v1 JSON Schema.
- **Resilient package targets (`pkg:<packageName>`)**: `home.order`, `home.sections[].items`, `home.startFocus`, `home.hidden`, `home.shown`, and `items` accept `pkg:<packageName>` targets (a valid Java package name using the same segment rules as the package half of an Android component ID, up to 255 characters in total). At render time, `TargetResolver` maps each `pkg:<packageName>` to that package's single Home entry against the local catalog without requiring extra permissions: Leanback TV candidates take precedence over standard launcher candidates, and ties within the same kind sort deterministically by component key. Exact `package/Activity` keys win over a `pkg:` target that resolves to the same component, and shadowed `pkg:` entries are tracked separately. Unresolved `pkg:` keys stay unresolved and keep their saved slot in `home.order`, `home.sections`, `home.hidden`, `home.shown`, and `items`. Duplicate `pkg:` targets within the same list or across sections are rejected, and contradictory `hidden`/`shown` conflicts between a `pkg:` target and any entry of the same package are rejected. Diff computation (`HiddenAppsDiff`, `ShownAppsDiff`, `LabelsDiff`, and order comparison) compares resolved components, so switching a key between an exact component and its `pkg:` target for the same installed app is not reported as a visibility, label, or order change.
- **Declarative `home.newApps` policy**: Optional `home.newApps` is an object with closed keys `"tv"` (`"show"` or `"hide"`, default `"show"`), `"standard"` (`"show"` or `"hide"`, default `"hide"`), and `"position"` (`"end"` or `"start"`, default `"end"`). Unknown or duplicate keys and unsupported values are rejected. The default `{ "tv": "show", "standard": "hide", "position": "end" }` is omitted on export. When `"tv"` is `"hide"`, `home.shown` acts as an allowlist for TV apps as well and accepts both component keys and `pkg:` targets. When `"position"` is `"start"`, installed apps that are not named in `home.order` (or in `home.sections`) are placed before the saved order (or in `More` before named sections) instead of after it.
- **Review lines, key-style-preserving writes, and the `New` badge**: **Preview layout** displays resolved `pkg:` mappings (`Matched by package: <N> app(s)` with `pkg:<package> -> <component>` lines), notes shadowed `pkg:` entries where an exact component key takes precedence, and summarizes `home.newApps` policy changes with their Home add/remove counts (`New apps: show -> hide (TV apps), removes <N> from Home`, standard-app changes, and `position` changes). On-TV Hold-OK moves, **All apps** visibility toggles, and phone editor renames preserve each item's existing key style (`pkg:` stays `pkg:`, exact stays exact) and write `pkg:<package>` for newly created entries (or exact component keys for secondary activities of a multi-activity package). In **All apps**, TV apps hidden solely by `home.newApps` policy (neither explicitly in `home.hidden` nor promoted in `home.shown`) show an accessible `New` badge (`New app`) that clears immediately upon one-press promotion to Home.
- **Household fleet manifests and per-TV overlays**: Unified v1 supports optional `$schema`, `meta`, and up to 8 `devices` overlays matched against device-local `tvName` and runtime `Build.DEVICE`. See [household fleet profiles and per-TV overlays](fleet-profile.md) for the overlay rules, credential-key guard, `profiles_v4` storage format, and **THIS TV** controls.
- **Opt-in pull-based Profile Sync**: Profile Sync defaults strictly to **Off** across both `foss` and `play` flavors. When configured from a GitHub, GitLab, HTTPS, or private LAN HTTP source, Mirror pulls on wake, Home resume, interactive intervals, or manual **Sync now** under **PROFILE SYNC** in **Layout profile**, keeps couch edits in the device-local override layer without rewriting the synced document, auto-applies non-conflicting remote changes with a brief Home toast and sticky Undo, stages first-sync, conflicting, empty-Home, panel-source, or Always-review updates for **Review update** (with `Use the repo version`, `Keep my changes on top`, `Not now`, and `See on Home`), and exposes **Unsynced changes on this TV** with **Discard my changes** and **Copy as overlay on phone**. See [Profile Sync core domain and protocols](profile-sync.md) for full details.

## Edit on your phone (session-only LAN)

Choose **Edit on your phone**, the first row of **Layout profile**, to rearrange Home from a phone or laptop on the same Wi-Fi or Ethernet network without a USB drive or file picker. Mirror never opens a listening socket at boot, on Home, or while browsing menus. The socket binds only after you choose **Edit on your phone**, and it closes on Back, when you leave the screen (`onStop`/`onDestroy`), when the session window ends, after 5 failed code or token attempts, or when a valid upload arrives.

On Android 17 (API 37) and later, Mirror checks `ACCESS_LOCAL_NETWORK` before binding and keeps focus on **Edit on your phone** with guidance if denied. Interface selection uses `java.net.NetworkInterface` (zero extra manifest permissions) to rank active RFC 1918 IPv4 interfaces (Ethernet, Wi-Fi, then other private interfaces) while excluding VPN, cellular, loopback, virtual, and P2P interfaces. When more than one private interface is active, **Switch network** cycles interfaces with rotated credentials. Release builds bind strictly to the selected private IPv4 address (never `0.0.0.0`); debug builds add an optional companion `127.0.0.1` bridge solely for `adb forward` emulator testing.

Each session generates a fresh 128-bit Base64URL QR capability token (`/t/<token>`), a 128-bit `SyncSeal` fragment key (`#k=<key>` or `#tab=sync&k=<key>`), and a 40-bit 8-character Crockford-style code (`XXXX-XXXX`, using `23456789ABCDEFGHJKLMNPQRSTUVWXYZ`). The TV renders an ISO/IEC 18004 Byte-mode ECC M QR code (Versions 1 to 6, up to 106 bytes) on a forced `#FFFFFF` quiet-zone plate alongside the local URL and session code, with **Stop and close** focused by default and **New code** one step down.

### The editor in the browser

The QR code opens a self-contained page (zero external requests, strict CSP, themed in the active `HomePalette`) with four tabs: **Apps**, **Look**, **Screen rest**, and **Profile Sync**. The arrow keys move between them.

**Apps** shows Home the way the TV lays it out: pages of six, three columns for the grid and one for the list, with the apps and inputs that are off Home under **Not on Home**. Tap a tile to **Move**, **Rename** or **Hide** it, or use **Add to Home**. With a keyboard, Enter selects, the arrows move and Escape cancels. Names follow the profile's label rules (32 UTF-16 code units, without control, format, surrogate or line-separator characters), and a name used twice gets a warning. Entries for apps that are not installed are kept as they are.

**Look** sets the theme, mode, grid or list, and rail side, and the panel position when the profile has LAN panels, which it lists by name. The page takes the chosen theme and mode from the same eight palettes as the TV, and a rough sketch of the first screen shows where the rail and panels sit; **Preview layout** on the TV stays the accurate view. Editing the panels themselves stays in the profile file. In landscape, or any window wider than 600px, the sketch sits beside the controls.

**Screen rest** sets when the resting screen starts (`Off`, 5, 10, 15 or 30 minutes) and whether it shows **Clock & panels**, **Clock only** or **Blackout**. A panels-only rest screen from a profile file is offered as a fourth choice, **Panels only (from your file)**. As on the TV, choosing the defaults leaves `screenRest` out of the profile, and a top placement leaves out `appearance.panelPlacement`.

**Profile Sync** configures pull-based sync and `This TV name` (`tvName`) from the phone without typing tokens on a D-pad: choose `Off`, `GitHub`, `GitLab`, or `HTTPS URL` (`or a private LAN address (http://192.168.x.x)`), paste a GitHub or GitLab `/blob/` URL to auto-fill provider fields, enter a write-only **Read-only access token (saved on this TV only)** sealed in the browser with the QR fragment key (disabled when unlocked via the typed 8-character code without scanning the QR), run **Test connection** for live TV diff lines, hand off **Save to TV** to the TV's trust-approval Preview (committing `SecretBox`, config, `tvName`, and initial sync only on remote **Apply**), trigger **Sync now** or **Disconnect**, and copy the ready-to-paste **Copy as overlay** JSON snippet when local unsynced changes exist. See [Profile Sync core domain and protocols](profile-sync.md) for route and sealing details.

**Review & send** lists each change before the page posts a whole unified v1 profile to the same `profile.json` route that file uploads use, so `LayoutProfile.read` stays the only validator and nothing changes until **Apply** on the TV. The editor resolves `pkg:` targets and `home.newApps` policies locally, badges policy-hidden TV apps as **New** under **Not on Home**, preserves existing `pkg:` and exact key styles across moves, hides, promotions, and renames, and keeps fleet fields (`$schema`, `meta`, `devices`) intact. The draft is kept in the browser tab, and **Save a copy** downloads it as `mirror-layout.json`, including after the session has ended.

**Work with the file**, below the editor, keeps the raw JSON download, the choose/drop/paste upload and the `curl` commands. **Open in editor** there puts a saved copy (from **Save a copy** or **Download**) into the editor instead of sending it, so that edits from a session that ended can be checked, changed and sent from a new one. The browser reads the unified v1 file, merges its order with the TV's as an upload does, and asks before it replaces other unsent changes. Nothing is sent until **Review & send**, and the TV validates everything that is sent through `LayoutProfile.read` either way.

```sh
curl -fsS -H 'X-Mirror-Code: XXXX-XXXX' http://TV_IP:PORT/profile.json -o mirror-layout.json
curl -fsS -X POST -H 'X-Mirror-Code: XXXX-XXXX' -H 'Content-Type: application/json' --data-binary @mirror-layout.json http://TV_IP:PORT/profile.json
```

### Session window and the TV screen

A session starts with 5 minutes. A phone that loads the editor, and each keepalive from it, restarts those 5 minutes, up to 20 minutes from the start of the session. The page sends a keepalive only while it is being used (a tap or key press, returning to the tab, or a retry), at most once every 20 seconds, and warns 1 minute before an idle close and 2 minutes before the 20-minute limit. File and `curl` requests do not extend the window.

While a phone is connected, the TV hides the QR code and the code, shows how many phones have loaded the editor (with a warning for more than one), offers **Show code again** and **New code** (which ends the session), and keeps the screen on.

When more than one phone has loaded the editor, each page says **Another phone is also editing. Whoever sends first wins**, also in **Review & send**. A phone learns the count when it loads and with each keepalive, so one that loaded first hears of the second the next time it is used. The first valid send closes the session. A send that was already under way on another phone, from the editor or a file, is told that another phone was first; a later one cannot reach the TV, and the page says that the session may have ended or another phone may have sent first. Either way the unsent edits can be saved as a copy and opened in a new session.

### Review, cancel and continue

For edits sent from the editor, **Preview layout** says that they came from a phone, and **Apply** confirms where to undo. If you cancel instead, the TV keeps the draft in memory until **Layout profile** closes, and the next session offers to continue with it. If the TV's layout changed in between, the draft is dropped and the editor says so. A kept draft is the whole document the phone sent, so a fleet file opened with **Open in editor** keeps its `$schema`, `meta` and `devices`. File and `curl` uploads preview as before.

The editor shows this TV's resolved profile, so a send from it that does not carry fleet fields is applied as an edit of this TV rather than as a new file. **Review & send** marks its post with an `X-Mirror-Editor: 1` header, and only such a post on the token route counts as a phone edit; file uploads from the same page and `curl` do not, even while a phone has the editor open. The TV diffs the send against the profile it shows (`FleetProfile.phoneEditPatch`), keeping the stored order unless the phone actually moved something (the editor always sends the whole effective order back), and stores that patch the way couch edits are stored (`LayoutStore.applyPatch`): folded into this TV's matching overlay, or into the base when none matches, keeping `$schema`, `meta` and the other TVs' overlays. While Profile Sync is on, the patch becomes a device-local override and the stored document stays the synced file, and **Preview layout** says it is saved to this TV only as an unsynced change. A send that carries fleet fields, and every file or `curl` upload outside the editor, replaces the whole profile as before.

If the stored profile, TV identity, or app and input catalog changes while the editor is open or before you apply its preview, Mirror asks you to reopen **Edit on your phone** and redo the edits on the updated profile. This includes changes applied by **Sync now** on the phone. The next session can resume a canceled draft while its opening profile, identity, and catalog still match.

Opening `http://TV_IP:PORT/` shows a code-entry page that exposes zero profile data until the 8-character code is verified via `POST /unlock`. Codes do not use `0`, `1`, `I` or `O`, and the page says so before it submits one, so a misread character does not cost a try. A wrong code shows how many tries are left, and a session that has ended or locked answers a browser with a page that says so. The code page alone is sent with `Referrer-Policy: same-origin`: under `no-referrer` a browser posts its form with `Origin: null`, which the Origin check refuses. Every request enforces strict `Host == <bindIp>:<port>` (blocking DNS rebinding), constant-time credential verification, `Origin` and `Sec-Fetch-Site` checks on `POST`, `Content-Type: application/json` on profile uploads, 512 KiB size limits, 5-second socket / 10-second total timeouts, `Connection: close`, and no CORS headers. Invalid JSON returns HTTP `400` and keeps the session open for retry (capped at 20 bad uploads). The first valid upload passes through `LayoutProfile.read`, claims an atomic handoff lock (`409` on concurrent races), closes the listening socket, dismisses the transfer dialog, and opens **Preview layout** directly in memory (zero temp files) with **Cancel** focused by default, **See on Home**, **Apply**, and **Undo last change**.

The editor adds token-authenticated routes under `/t/<token>/`, all with the same `Host` and token checks (plus `Origin` and `Sec-Fetch-Site` on `POST`): `GET editor.json` returns the entries, current profile, palettes, limits, carried draft, and remaining time; `POST keepalive` restarts the idle window; and the `profile-sync*` routes (`GET profile-sync.json`, `POST profile-sync/test`, `POST profile-sync/save`, `POST profile-sync/now`, `POST profile-sync/disconnect`, capped at 8 KiB) power the **Profile Sync** tab. The page's script and style sources (`editor.css`, `editor-model.js`, `sync-seal.js`, `editor-view.js`) are Java resources in `core/src/main/resources/mirror-editor/`, inlined when the page is served. The browser repeats the profile's visibility, ordering, label, and sync URL rules for immediate feedback; the case tables in `core/src/test/resources/editor-parity/` and `core/src/test/resources/profilesync/seal-vectors.tsv` hold the Kotlin and JavaScript versions to the same answers.

## Debug transfer on TVs without a file picker

Debug builds expose transfer file actions. Release builds use the document picker and local remote actions.

Choose **Export transfer file** on the TV. Use an authorized USB or local ADB connection and substitute the target serial from `adb devices -l`.

```sh
serial='YOUR_TV_SERIAL'
adb -s "$serial" exec-out run-as com.georgebuilds.tvhome.pilot cat files/layout-export.json > layout-export.json
adb -s "$serial" shell -T "run-as com.georgebuilds.tvhome.pilot sh -c 'cat > files/import.tmp && mv files/import.tmp files/layout-import.json'" < layout-edited.json
```

Choose **Preview transfer file** and review the result on the TV. Mirror keeps the active layout in application-private storage. You can remove the drive after importing. A physical trial should check remote timing, overscan, contrast, and whether that television exposes a local document picker.

[TV pilot design and provenance](pilot.md)

## LAN panels

Import the [household fleet v1 profile](schema/fixtures/valid/v1-household-fleet.json) and serve the [agenda response](fixtures/agenda.json) and [chips response](fixtures/chips.json) at the local gateway paths. These files use synthetic data. Replace the example IPv4 address and port with the local LAN gateway's private address and port. During local review, the TV shows each title, template, GET URL and refresh interval. **See on Home** shows placeholders. Apply starts the feeds on return to Home. Android 17 and later also require the local-network permission. After denial, grant Nearby devices in Mirror's app settings or review and Apply again.

Set `appearance.railPosition` to `left` or `right` for either layout. Omitting `appearance.railPosition` defaults to the left rail. With a right rail, press Right from the last occupied app in a row for Device settings. Press Left from either rail control to return to the last app. Profiles without `panels` (or with an empty `panels` array) disable all feeds. Undo restores the entire previous configuration after restart.

Set `appearance.panelPlacement` to `"rail"` to stack the panels below **Layout profile** on the chosen side. The sample uses the right rail. Omitting the field or choosing `"top"` keeps panels in the row above the controls and apps. The rail widens when it contains panels. Long labels end with an ellipsis, and a count shows how many feed rows exceed the available height. Down stops on **Layout profile**. Panels receive no D-pad focus in Home or preview.

Use at most two panels. Each needs a unique ID of 1–32 lowercase ASCII letters, digits or hyphens starting with a letter, a title of 1–32 UTF-16 code units, a template, a source and an integer refresh interval of 30–900 seconds. Mirror accepts canonical private IPv4 literals in 10/8, 172.16/12 and 192.168/16. Paths can use ASCII letters, digits, slashes, hyphens, periods, underscores and tildes. Use a stable address or DHCP reservation. Requests bypass proxies, reject redirects and use normal Android certificate and IP identity validation for HTTPS. HTTP carries plain LAN traffic. Both transports are unauthenticated. The local gateway keeps upstream calendar, home-automation, and media credentials server-side. URLs have no user info, query or fragment. The contract has no token, header, action, intent or media fields.

Each HTTP 200 body is a UTF-8 object with exactly one `items` array, up to three entries and at most 16 KiB after decompression. Agenda requires plain `time` (12), `title` (48), and `status` (16). Chips requires `label` (24) and `value` (32). Optional `tone` accepts `neutral`, `good` or `attention`. Lengths are UTF-16 code units. Empty arrays display “No items”. Unknown fields, invalid UTF-8, control characters and unsupported templates are rejected. Future templates require a separate parser and native renderer.

Each panel fetches on a background worker when Home resumes, then waits its interval after each completed attempt. Leaving Home cancels in-flight calls and scheduled polls. Each GET has a five-second total deadline. The last valid body and receipt time are stored in private, backup-disabled app preferences. Until the fresh response arrives, or if it fails, cached data shows “Cached” and the local receipt time. A 30-minute maximum age or a timestamp in the future makes the feed unavailable. Every changed Apply, reorder, Reset and Undo atomically invalidates all panel caches. Request completions from an earlier profile revision cannot populate the new cache. Removal followed by Undo fetches again.

### Local in-place pilot update

On the local build machine, use the original pilot debug signing key in its established Android user directory. Build the authorized checkout with `./scripts/tree-bootstrap.sh`. Compare the built APK certificate with the installed APK before installing. Use the existing approved ADB connection and target serial.

```sh
serial='YOUR_TV_SERIAL'
package='com.georgebuilds.tvhome.pilot'
apk='app/build/outputs/apk/foss/debug/app-foss-debug.apk'
remote_apk=$(adb -s "$serial" shell pm path "$package" | tr -d '\r' | sed -n '1s/^package://p')
adb -s "$serial" pull "$remote_apk" /tmp/mirror-installed.apk
signer="$ANDROID_HOME/build-tools/36.0.0/apksigner"
"$signer" verify --print-certs /tmp/mirror-installed.apk
"$signer" verify --print-certs "$apk"
```

After comparing the signer SHA-256 digests and confirming they match, run `adb -s "$serial" install -r "$apk"`. A mismatched signer requires rebuilding with the original key. Preserve the installed package and data. Use the debug transfer steps above to review the gateway source locally. An existing gateway should publish only the selected office's bounded display data to the authorized TV network. CI APKs use disposable keys. This change covers the reader and fixtures; gateway provisioning and physical rollout belong to the local operator.
