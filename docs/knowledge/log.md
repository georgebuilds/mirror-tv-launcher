# Activity log

## 2026-12-15

- Added OLED-Safe Ambient Glance and Screen Rest Mode across `:core`, `foss`, and `play` with zero added dependencies or manifest permissions: optional v3 `ambient` config (`idleMinutes`, `showClock`, `showPanels`, omitted from canonical exports when default), 100%-covered pure JVM `AmbientConfig`, `AmbientDrift` (`17x23` coprime `+-16dp` minute drift), `AmbientKeyPolicy`, and `AmbientController` state machine; attached `#000000` `AmbientGlanceView` overlay across all 8 theme/mode combinations with WCAG-verified dimmed tokens, optional dimmed LAN panels, single-shot timers, 60-minute `FLAG_KEEP_SCREEN_ON` ceiling, full wake-gesture swallowing, and **SCREEN REST** controls in **Layout profile** with session-aware Undo; plus `:core` unit tests, `:app` instrumentation regressions, and API 26/36 FOSS and Play emulator journeys in [pilot architecture](pilot.md) and [offline layout profiles](layout-profile.md).
- Added Hardware TV Inputs on Home (`HDMI` and built-in system tuner tiles with optional v3 custom labels) across `:core`, `:app` (`foss` and `play`), and `:test-fixture` with zero added permissions or dependencies: 100%-covered pure JVM `TargetId`, `ProfileLabels`, `LabelsDiff`, and `TvInputPort`; additive v3 `input:<inputId>` targets and optional `"labels"` map (omitted on export when empty, rejected in v1/v2, preserved when unavailable, diffed in **Preview layout**, and round-tripped over LAN transfer and Undo); live `TvInputManager` discovery and `TvInputCallback` refresh with narrow `<queries>` and zero-clutter omission when no hardware inputs exist; Canvas vector port badges (`HDMI`, `TUNER`, `DP`, `AV`) and WCAG-verified custom-label subtitles across Grid, List, `See on Home`, and `All apps`; plus `TvInputFixtureScreen`, instrumentation tests, and the API 26/36 `scripts/test-tv-inputs.py` emulator journey in [pilot architecture](pilot.md) and [offline layout profiles](layout-profile.md).

## 2026-12-14

- Added session-only LAN profile transfer (**Transfer over LAN** in **Layout profile**) across FOSS and Play with zero added dependencies or manifest permissions: pure Kotlin HTTP/1.1 protocol, dual auth (128-bit QR token and 8-character manual/`curl` code), 5-strike lockout, DNS-rebinding/CSRF defenses, RFC 1918 interface ranking, and ISO/IEC 18004 Byte-mode ECC M QR encoder at 100% `:core` JaCoCo line and branch coverage; fullscreen themed TV transfer dialog with forced white quiet-zone QR rendering, API 37+ `ACCESS_LOCAL_NETWORK` pre-flight, and direct in-memory handoff into **Preview layout**; plus loopback instrumentation and API 26/36 emulator journeys in [offline layout profiles](layout-profile.md) and [pilot architecture](pilot.md).
- Added Hide Apps from Home and the permanent **All apps** drawer across `:core` and both app flavors: optional v3 `hidden` component ID mask orthogonal to `order` (preserving original Home slots and unavailable hidden IDs), 100%-covered pure JVM `AllAppsNavigation`, `SessionUndo`, `HiddenAppsDiff`, and `HomeEmptyState`, compact three-control rail sizing alongside stacked LAN panels, themed dual-column `AllAppsScreen` with instant Hide/Show toggles and session-aware Undo, calm all-apps-hidden Home recovery, diff-aware Preview layout summaries, and expanded unit, instrumentation, and emulator remote checks in [pilot architecture](pilot.md) and [offline layout profiles](layout-profile.md).
- Implemented minimum-click Home-button onboarding across `:core` and both app flavors: narrow `MAIN`/`HOME` and `HOME_SETTINGS` manifest `<queries>`, read-only Home resolution and API 29+ `RoleManager` snapshotting, a 100%-covered pure JVM routing decision engine, an optional Home setup card above the rail and apps styled in `HomePalette` tokens with D-pad/Back focus contracts and space deferral, isolated app-private Skip and FOSS-only binding/revocation state, manual Home setup in **Layout profile**, and expanded debug plus release APK isolation checks in [pilot architecture](pilot.md) and [offline layout profiles](layout-profile.md).
- Shipped Mirror's four built-in themes (`lumen`, `hearth`, `glade`, `filament`) with orthogonal `dark` and `light` modes, inline Theme and Mode quick settings in a themed Layout profile screen with session-aware Undo, diff-aware layout review, and in-place compatibility for legacy `spruce-night` and `warm-paper` profiles in [offline layout profiles](layout-profile.md).

## 2026-12-13

- Added opt-in placement below the menu controls on either side in [v3 layout profiles](layout-profile.md).

- Split [Home routing](pilot.md) into FOSS and Play variants and documented platform-specific recovery.

- Added the left/right rail and optional read-only LAN agenda and chips to [v3 profiles](layout-profile.md).

- Named the private launcher Mirror TV Launcher and documented its worktree hooks. Existing Android installs retain the same application ID.
- Added the native grid and list, a permanent Settings rail, and [offline v2 profiles](layout-profile.md) with v1 compatibility, full-screen preview and complete Undo.

- 2026-12-12. Started the private Android TV pilot with TV app discovery, settings access and selection restoration.
- 2026-12-12. Added an original TV fixture and a separate emulator journey covering TV app discovery, D-pad launch and focus restoration on Back.
- 2026-12-12. Added remote app reordering and offline version 1 layout profiles with a preview and persistent one-step undo.
