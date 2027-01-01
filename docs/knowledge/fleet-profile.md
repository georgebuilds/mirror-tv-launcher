---
type: guide
title: "Household fleet profiles and per-TV overlays"
description: "Single-file unified v1 household manifests with meta, $schema, per-TV device overlays, storage v4, and device-local TV identity."
tags: [android-tv, profiles, fleet, overlays]
---

# Household fleet profiles and per-TV overlays

Mirror version 1 (unified format) extends [offline TV layout profiles](layout-profile.md) so one grouped JSON file can describe a single TV or a shared household baseline together with up to 8 per-TV device overlays. Pre-launch `profiles_v3` and `profiles_v2` local storage migrates automatically on first launch via `LegacyV3StorageMigrator` into `profiles_v4` without losing local layout state, `tvName`, or Keystore credentials.

## Fleet manifest fields in unified v1

Top-level keys are grouped cleanly into `$schema`, `version` (`1`), `meta`, `home`, `items`, `appearance`, `panels`, `screenRest`, `schedule`, and `devices`:

- **`$schema`**: Optional `https://` URL up to 256 UTF-16 code units without whitespace, control characters, or URL userinfo. Mirror accepts and preserves `$schema` on export and does not fetch it over the network.
- **`meta`**: Optional object with closed keys `name`, `revision`, and `source`. Each value must be non-blank plain Unicode text of at most 64 UTF-16 code units. `meta.source` rejects URLs that include userinfo (`scheme://user@host`).
- **`devices`**: Optional array of at most 8 `DeviceOverlay` entries. Each overlay requires closed keys:
  - `id`: Unique identifier matching `[a-z][a-z0-9-]{0,31}` (the same rule as LAN panel, section, and schedule window IDs).
  - `match`: Closed object with `tvName` (same `[a-z][a-z0-9-]{0,31}` rule) and/or `deviceCodename` (non-blank trimmed plain Unicode up to 64 UTF-16 code units). At least one field is required, and both are ANDed when both are present.
  - `set`: Grouped patch object mirroring `home` (including `order` or `sections`, `startFocus` with `null` clear, `header` field-merged with `title`/`subtitle` `null` clear, `hidden`, `shown`, `newApps`), `items` (merged by target key and by field with `null` clears), `appearance` (field-merged including `font` and `tiles`), `panels`, `screenRest` (field-merged), and `schedule`. Canonical theme names (`lumen`, `hearth`, `glade`, `filament`) are required everywhere.

The Kotlin core's `ProfileDeviceJson` reads the strict external `devices` array, including its matches and grouped patches, through the JVM token cursor. The core assembles the complete document and checks each overlay against its base. Saved slots still use the compatible stored reader.

For `set.appearance.font`, `set.appearance.tiles.radius`, and `set.appearance.tiles.shadow`, an omitted key inherits the base field. An explicit enum overrides it. Use `null` on one of those patch keys to discard the inherited choice and follow the resolved theme. The same rule applies to TV-local overrides. Complete v1 profiles represent theme inheritance by omission. Older strict v1 readers reject patches containing these new null values and treat omitted fields in complete profiles as System, Rounded, and None.

For [Home wallpaper](layout-profile.md#custom-home-wallpaper), leave `set.appearance.wallpaper` out to inherit the base, provide a complete wallpaper object to replace it for that TV, or use `null` to select the theme background.

For [Home card opacity](layout-profile.md#home-card-opacity), leave `set.appearance.cardOpacityPercent` out to inherit the base. Set it to a whole number from 0 to 100 to override the base on that TV. Use 100 for solid cards over a translucent base.

Upgrade Mirror on every TV that reads a shared file before adding `appearance.cardOpacityPercent` or `appearance.wallpaper` anywhere in it. A TV on a version that does not recognize a key rejects the entire file, even when the key appears only in another TV's overlay. Profile Sync keeps that TV's last accepted layout. To serve an older TV again, remove each unsupported key from the base and every device overlay in the shared file.

### Credential-key guard

In unified v1 profiles, Mirror rejects any JSON object key whose case-insensitive name matches `token`, `pat`, `secret`, `password`, `apikey`, `api_key`, `authorization`, or `bearer` (`Credential fields are not allowed in profile files.`). This check applies at the top level and inside `meta`, `home` (including `sections`, `header`, and `newApps`), `items` (including nested thumbnail objects), `appearance` (including `tiles`), `panels`, `screenRest`, `schedule` (including `set`), and `devices` (including `match` and `set`).

## Overlay resolution and the device-local override layer

`FleetProfile` in `:core` evaluates each fleet document against `DeviceIdentity(tvName, deviceCodename)`:

- **Matching (`FleetProfile.match`)**: Overlays are checked in array order and the first matching overlay wins. If no overlay matches, the TV uses the document's `base` profile.
- **Resolution (`FleetProfile.resolve` and `FleetProfile.apply`)**: Effective settings are computed as `base` with the matched overlay's `set` applied, followed by any device-local override patch (`ProfilePatch`). Every key in a patch replaces the previous value wholesale except field-merged domains (`home.header`, `appearance`, `screenRest`) and `items`, which merges by target key and by field (`label`, `thumbnail`, `showLabel`) with explicit `null` clears so a TV can override individual HDMI labels or thumbnails without losing shared entries from `base`.
- **Couch edits with Profile Sync off (`FleetProfile.fold`)**: When Profile Sync is off, on-TV edits (Hold-OK reorder, All apps hide/show, Theme/Mode, and Screen Rest) fold eagerly into the matched overlay's `set` (creating that key in `set` if needed so editing one TV does not alter other TVs in the household file) or into `base` when no overlay matches.
- **Pruning and diffing (`FleetProfile.prune`, `FleetProfile.changedKeys`)**: Pure helpers in `:core` compute changed keys across all 20 `ProfileKey` values and drop override entries whose values already match a remote effective profile (per target key and per field for `items`), preparing the storage format for pull-based Profile Sync.

## Storage v4 (`profiles_v4`) and lossless export

`LayoutStore` stores `profiles_v4` inside the private `"layout"` SharedPreferences file:

```json
{
  "active": { "document": {}, "override": {} },
  "undo": { "document": {}, "override": {} }
}
```

- **One-shot upgrade migration (`LegacyV3StorageMigrator`)**: When `profiles_v4` is absent and pre-launch `profiles_v3` or `profiles_v2` exists, `LayoutStore` migrates `active` and `undo` into unified v1 `FleetDocument` / `ProfilePatch` slots (including mapping legacy `spruce-night` / `warm-paper`, `labels` -> `items`, and `ambient` -> `screenRest`), persists `profiles_v4`, and leaves `tvName` and Keystore credentials intact.
- **Phone editor sends (`FleetProfile.phoneEditPatch`, `LayoutStore.applyPatch`)**: A send from **Edit on your phone** (marked with `X-Mirror-Editor: 1`) without fleet fields is diffed against this TV's effective profile, keeping the stored order unless the phone moved something, and stored like a couch edit, so it lands in the matched overlay (or `base`) with Profile Sync off and in `active.override` with Profile Sync on. Fleet files and file or `curl` uploads still replace the document.
- **Lossless export**: Exporting a profile folds any active override and encodes the complete canonical unified `"version": 1` `FleetDocument`.

## This TV identity (`DeviceIdentityPrefs`) and review provenance

- **Storage**: `DeviceIdentityPrefs` stores the optional `tvName` in the existing app-private `home_setup` SharedPreferences file beside `HomeSetupPrefs`. It is never exported, imported, or cleared by profile operations, and it survives normal Undo.
- **Runtime codename**: `deviceCodename` reads `Build.DEVICE` at runtime and is never stored or exported, requiring zero additional Android permissions.
- **TV UI (`THIS TV` in Layout profile)**: The **This TV name** row displays the active `tvName` or `Not set`. Pressing OK opens a picker populated with distinct `match.tvName` values from the active or staged fleet document plus `Not set`. Changing `tvName` re-resolves the active document locally through diff-aware **Preview layout**; applying arms Undo to restore both the prior profile slot and the previous `tvName`.
- **Review header**: When previewing a fleet document, **Preview layout** displays fleet provenance lines at the top of the review (`Profile: <name>, revision <before> -> <after>`, `This TV: <id> (matched by ...)`, `Other TVs in this file: ...`, and `Saved to: <id> overlay` or `Saved to: profile`).

## Published v1 JSON Schema and CI corpus parity

Mirror publishes a canonical Draft 2020-12 JSON Schema covering the unified version 1 profile format:

- **Published `$schema` URL**: `https://georgebuilds.github.io/mirror-tv-launcher/schema/mirror-profile.v1.json`
- **Canonical source and Pages copy**: [mirror-profile.v1.json](schema/mirror-profile.v1.json) is kept byte-for-byte identical to `landing/schema/mirror-profile.v1.json`, which GitHub Pages serves directly alongside the synchronized [Config Docs](https://georgebuilds.github.io/mirror-tv-launcher/docs/) reference generated by `scripts/sync-schema-docs.py`.
- **Shared valid and invalid fixture corpus**: `docs/knowledge/schema/fixtures/valid/` and `docs/knowledge/schema/fixtures/invalid/` exercise unified v1 sections, `home.header`, `startFocus`, `pkg:` targets, `newApps`, `items` labels/thumbnails/showLabel, `appearance.font` and `appearance.tiles`, `screenRest`, `schedule`, `$schema`, `meta`, `devices` overlays, LAN panels, and the global case-insensitive credential-key guard.
- **Dual CI verification**:
  - `scripts/validate-profile-schema.py` (run in `.github/workflows/pages.yml` with `python3-jsonschema` `Draft202012Validator` and in `.github/workflows/pilot.yml`) asserts byte-for-byte equality between the canonical and published schema files, validates every `valid/` and `invalid/` fixture, validates every `<pre data-validate-profile>` example in `landing/index.html` and `landing/docs/index.html`, and runs `scripts/sync-schema-docs.py --check` to enforce 100% schema-to-docs key coverage.
  - `SchemaCorpusParityTest` in `app/src/androidTest` loads the same corpus from instrumentation assets and checks the strict reader's accept/reject verdicts, canonical round trips, and export formatting against Android JSON. `SchemaCorpusStoredRoundTripTest` runs on the JVM and checks the compatible stored reader and canonical writer against the valid fixtures and older saved values.
- **Parser-only invariants**: Constraints that JSON Schema 2020-12 cannot express directly (512 KiB file cap, duplicate JSON key rejection, `checkStrings` raw escape validation, exact integer token syntax, Kotlin UTF-16 code-unit lengths and Unicode `Cf`/`Cs` filtering, cross-list `hidden`/`shown` and `pkg:` conflicts, unique `devices[].id` and `panels[].id`, and `PanelJson.source` `.`/`..` path segment rejection) are documented in the schema's `$comment` notes and enforced in `SchemaCorpusParityTest` and `LayoutProfileRegressionTest`.

See [offline TV layout profiles](layout-profile.md) and [pilot design and provenance](pilot.md) for the surrounding launcher architecture.
