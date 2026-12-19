---
type: guide
title: "Household fleet profiles and per-TV overlays"
description: "Single-file v4 household manifests with meta, $schema, per-TV device overlays, storage v3, and device-local TV identity."
tags: [android-tv, profiles, fleet, overlays]
---

# Household fleet profiles and per-TV overlays

Mirror version 4 extends [offline TV layout profiles](layout-profile.md) so one JSON file can describe a shared household baseline together with up to eight per-TV device overlays. Plain v1, v2, and v3 files continue to load through the same pipeline as documents without metadata or device overlays, and `ProfileVersion.lowest` continues to emit `"version": 3` whenever a profile does not use any v4 feature.

## Fleet manifest fields in v4

Three optional top-level fields are gated to `"version": 4` (using any of them on v1 to v3 is rejected with `Schema, meta and device overlays require v4.`):

- **`$schema`**: Optional `https://` URL up to 256 UTF-16 code units without whitespace, control characters, or URL userinfo. Mirror accepts and preserves `$schema` on export and does not fetch it over the network.
- **`meta`**: Optional object with closed keys `name`, `revision`, and `source`. Each value must be non-blank plain Unicode text of at most 64 UTF-16 code units. `meta.source` rejects URLs that include userinfo (`scheme://user@host`).
- **`devices`**: Optional array of at most 8 `DeviceOverlay` entries. Each overlay requires closed keys:
  - `id`: Unique identifier matching `[a-z][a-z0-9-]{0,31}` (the same rule as LAN panel IDs).
  - `match`: Closed object with `tvName` (same `[a-z][a-z0-9-]{0,31}` rule) and/or `deviceCodename` (non-blank trimmed plain Unicode up to 64 UTF-16 code units). At least one field is required, and both are ANDed when both are present.
  - `set`: Closed patch object accepting any of the 12 patchable v4 profile keys (`order`, `hidden`, `shown`, `labels`, `theme`, `colorMode`, `layout`, `railPosition`, `panelPlacement`, `panels`, `ambient`, `newApps`). Canonical theme names (`lumen`, `hearth`, `glade`, `filament`) are required inside `set`, and `hidden`/`shown` conflicts within the same `set` object are rejected.

### Credential-key guard

Across all profile versions, Mirror rejects any JSON object key outside `labels` whose case-insensitive name matches `token`, `pat`, `secret`, `password`, `apikey`, `api_key`, `authorization`, or `bearer` (`Credential fields are not allowed in profile files.`). This check applies at the top level and inside `meta`, `devices`, `match`, `set`, `ambient`, `newApps`, and `panels`.

## Overlay resolution and the device-local override layer

`FleetProfile` in `:core` evaluates each fleet document against `DeviceIdentity(tvName, deviceCodename)`:

- **Matching (`FleetProfile.match`)**: Overlays are checked in array order and the first matching overlay wins. If no overlay matches, the TV uses the document's `base` profile.
- **Resolution (`FleetProfile.resolve` and `FleetProfile.apply`)**: Effective settings are computed as `base` with the matched overlay's `set` applied, followed by any device-local override patch (`ProfilePatch`). Every key in a patch replaces the previous value wholesale except `labels`, which merges by key so a TV can override individual HDMI labels without losing shared labels from `base`.
- **Couch edits with Profile Sync off (`FleetProfile.fold`)**: When Profile Sync is off, on-TV edits (Hold-OK reorder, All apps hide/show, Theme/Mode, and Screen Rest) fold eagerly into the matched overlay's `set` (creating that key in `set` if needed so editing one TV does not alter other TVs in the household file) or into `base` when no overlay matches.
- **Pruning and diffing (`FleetProfile.prune`, `FleetProfile.changedKeys`)**: Pure helpers in `:core` compute changed keys across all 12 `ProfileKey` values and drop override entries whose values already match a remote effective profile (per key for `labels`), preparing the storage format for pull-based Profile Sync.

## Storage v3 (`profiles_v3`) and lossless export

`LayoutStore` stores `profiles_v3` inside the private `"layout"` SharedPreferences file:

```json
{
  "active": { "document": {}, "override": {} },
  "undo": { "document": {}, "override": {} }
}
```

- **One-way migration**: When `profiles_v3` is absent and `profiles_v2` exists, `LayoutStore` wraps `active` and `undo` as `FleetDocument` entries with empty overrides and persists `profiles_v3`.
- **Rollback mirror**: During the Beta, every write also mirrors the resolved effective `HomeProfile` to `profiles_v2` so in-place downgrade remains safe.
- **Lossless export**: Exporting a fleet document (via file export or LAN `profile.json`) folds any active override and encodes the complete `FleetDocument` at `ProfileVersion.lowest(doc)`. Plain v3 profiles without fleet or v4 features continue to export byte-identically as v3.

## This TV identity (`DeviceIdentityPrefs`) and review provenance

- **Storage**: `DeviceIdentityPrefs` stores the optional `tvName` in the existing app-private `home_setup` SharedPreferences file beside `HomeSetupPrefs`. It is never exported, imported, or cleared by profile operations, and it survives normal Undo.
- **Runtime codename**: `deviceCodename` reads `Build.DEVICE` at runtime and is never stored or exported, requiring zero additional Android permissions.
- **TV UI (`THIS TV` in Layout profile)**: The **This TV name** row displays the active `tvName` or `Not set`. Pressing OK opens a picker populated with distinct `match.tvName` values from the active or staged fleet document plus `Not set`. Changing `tvName` re-resolves the active document locally through diff-aware **Preview layout**; applying arms Undo to restore both the prior profile slot and the previous `tvName`.
- **Review header**: When previewing a fleet document, **Preview layout** displays fleet provenance lines at the top of the review (`Profile: <name>, revision <before> -> <after>`, `This TV: <id> (matched by ...)`, `Other TVs in this file: ...`, and `Saved to: <id> overlay` or `Saved to: profile`).

## Published v4 JSON Schema and CI corpus parity

Mirror publishes a canonical Draft 2020-12 JSON Schema covering profile versions 1 through 4:

- **Published `$schema` URL**: `https://georgebuilds.github.io/mirror-tv-launcher/schema/mirror-profile.v4.json`
- **Canonical source and Pages copy**: [mirror-profile.v4.json](schema/mirror-profile.v4.json) is kept byte-for-byte identical to `landing/schema/mirror-profile.v4.json`, which GitHub Pages serves directly at the immutable versioned URL.
- **Shared valid and invalid fixture corpus**: `docs/knowledge/schema/fixtures/valid/` and `docs/knowledge/schema/fixtures/invalid/` exercise version gating (v1 through v4), `pkg:` targets, `newApps`, `$schema`, `meta`, `devices` overlays, LAN panels, `ambient`, and the case-insensitive credential-key guard.
- **Dual CI verification**:
  - `scripts/validate-profile-schema.py` (run in `.github/workflows/pages.yml` with `python3-jsonschema` `Draft202012Validator` and in `.github/workflows/pilot.yml`) asserts byte-for-byte equality between the canonical and published schema files, validates the schema structure, and verifies that every `valid/` fixture (plus [mirror-v3.json](fixtures/mirror-v3.json)) passes while every `invalid/` fixture fails.
  - `SchemaCorpusParityTest` in `app/src/androidTest` loads the exact same `docs/knowledge/schema/fixtures/` corpus from instrumentation assets and verifies that `LayoutProfile.read()` produces identical accept/reject verdicts (plus canonical round-trip equality for valid fixtures).
- **Parser-only invariants**: Constraints that JSON Schema 2020-12 cannot express directly (512 KiB file cap, duplicate JSON key rejection, `checkStrings` raw escape validation, exact integer token syntax, Kotlin UTF-16 code-unit lengths and Unicode `Cf`/`Cs` filtering, cross-list `hidden`/`shown` and `pkg:` conflicts, unique `devices[].id` and `panels[].id`, and `PanelJson.source` `.`/`..` path segment rejection) are documented in the schema's `$comment` notes and enforced in `SchemaCorpusParityTest` and `LayoutProfileRegressionTest`.

See [offline TV layout profiles](layout-profile.md) and [pilot design and provenance](pilot.md) for the surrounding launcher architecture.
