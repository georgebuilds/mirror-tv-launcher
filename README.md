# Mirror TV Launcher

[![codecov](https://codecov.io/gh/georgebuilds/mirror-tv-launcher/graph/badge.svg?branch=main)](https://codecov.io/gh/georgebuilds/mirror-tv-launcher)

Mirror is an MIT-licensed, declarative, offline-first Android TV launcher from George Builds. Use the remote to open a TV app, hardware TV input (HDMI or built-in tuner), or Device settings; Mirror remembers the selected app or input when the catalog changes. Manage one TV or an entire household from one unified version 1 JSON profile with [Config Docs](https://georgebuilds.github.io/mirror-tv-launcher/docs/), titled sections, configurable Home headers, tile styling, bundled SIL OFL 1.1 typography, hardened custom thumbnails, local-time schedules, and opt-in, pull-based **Profile Sync** (strictly off by default across both FOSS and Play builds, with zero telemetry), or configure everything offline using [layout profiles](docs/knowledge/layout-profile.md), [household fleet overlays](docs/knowledge/fleet-profile.md), **Edit on your phone**, local files, Undo, and optional read-only LAN panels.

## Profile Sync (GitOps from GitHub, GitLab, or HTTPS)

**Profile Sync** brings pull-based GitOps to Android TV without accounts, cloud relays, inbound ports, or extra Android permissions. It starts **Off** across both `foss` and `play` builds and works identically on both variants.

- **One unified v1 manifest and published `$schema`:** Group settings cleanly under `meta`, `home` (`order` or `sections`, `startFocus`, `header`, `hidden`, `shown`, `newApps`), `items` (`label`, `thumbnail`, `showLabel`), `appearance` (`theme`, `colorMode`, `layout`, `railPosition`, `panelPlacement`, `font`, `tiles`), `panels`, `screenRest`, `schedule`, and up to 8 per-TV `devices` overlays matched locally by `tvName` and/or runtime `Build.DEVICE`. Add `"$schema": "https://georgebuilds.github.io/mirror-tv-launcher/schema/mirror-profile.v1.json"` for instant autocomplete and validation in VS Code, CI, or your preferred editor (Mirror accepts and preserves `$schema` without fetching it). See the [Config Docs](https://georgebuilds.github.io/mirror-tv-launcher/docs/) and [household fleet profiles](docs/knowledge/fleet-profile.md).
- **Pair once through Edit on your phone:** Open **Layout profile -> PROFILE SYNC -> Sync source** on the TV to launch session-only **Edit on your phone** directly on the **Profile Sync** tab. Paste a GitHub or GitLab `/blob/` URL (or an HTTPS / private RFC 1918 LAN HTTP URL), set **This TV name** (`tvName`), run **Test connection** to preview live diff lines from the TV, and choose **Save to TV** to confirm the initial apply with the TV remote. Read-only tokens are sealed in the browser using a per-session 128-bit key carried only in the QR URL fragment (never typed with a D-pad and never sent unsealed), encrypted device-local in Android Keystore (`noBackupFilesDir`), and excluded from profile exports, cloud backup, and device transfers.
- **Fine-grained read-only token scopes:**
  - **GitHub:** Fine-grained personal access token with **`Contents: Read-only`** scoped to the single config repository (optional for public repos).
  - **GitLab:** Personal or project access token with **`read_repository`** on GitLab.com or self-hosted HTTPS GitLab (optional for public repos).
  - **HTTPS URL / private LAN HTTP:** Optional `Bearer` or custom header over `https://`, or unauthenticated `http://` restricted strictly to canonical RFC 1918 private IPv4 addresses (`10/8`, `172.16/12`, `192.168/16`). Credentials are never transmitted over plain `http://`.
- **Wake and awake polling (Android 14 Energy Mode safe):** Mirror pulls on Home resume (debounced), on screen wake (with short re-association retries after standby), and on a quiet interactive-only interval (`Wake only`, `5`, `15`, `30`, or `60` min) with zero background services, wake locks, or standby polling. If a fetch fails or schema validation rejects a commit, your TV keeps its last-known-good cached layout untouched.
- **Device-local override layer and `Copy as overlay`:** While Profile Sync is on, on-TV couch edits stay in a device-local override patch so the stored document remains byte-identical to Git. Non-conflicting remote commits auto-apply and prune matching overrides automatically; overlapping keys stage a diff-aware 3-choice Preview (**Use the repo version**, **Keep my changes on top**, or **Not now**) with persistent one-press **Undo**. Open **Unsynced changes on this TV -> Copy as overlay on phone** to copy a ready-to-paste JSON overlay snippet back into Git. See [Profile Sync core domain and protocols](docs/knowledge/profile-sync.md).

## Build and test

On an Android development machine, run as the developer who owns the checkout and SDK. Use Temurin 21 and install Android SDK Platform 37.0 and Build Tools 36.0.0. Set `JAVA_HOME` and `ANDROID_HOME` to those installations. From the checkout, run:

```sh
./gradlew :core:check :app:lintFossDebug :app:lintPlayDebug :app:assembleFossDebug :app:assemblePlayDebug :app:assembleRelease
```

The FOSS development APK is `app/build/outputs/apk/foss/debug/app-foss-debug.apk`. Play debug builds to `app/build/outputs/apk/play/debug/app-play-debug.apk`. Both optimized release APKs are unsigned. To try it on a disposable Android TV emulator, install the debug APK and open **Mirror** from Apps. Opening it this way preserves the emulator’s default Home screen.

See the [GitHub APK release procedure](docs/knowledge/release.md) for reproducible builds, signing, and install compatibility with the private pilot.

See the [pilot design and provenance](docs/knowledge/pilot.md). Report bugs and feedback on [GitHub Issues](https://github.com/georgebuilds/mirror-tv-launcher/issues). Include the TV model, OS version, and the remote sequence that produced the behavior.

## Orca worktrees

Run `./scripts/tree-bootstrap.sh` to test the Kotlin core and build the debug APK and remote-test fixtures (`:test-fixture` and `:test-sideload-fixture`). It uses `JAVA_HOME` and the configured Android SDK, or a local toolchain cached under `$XDG_CACHE_HOME`. Run `./scripts/tree-teardown.sh` to remove generated build output from that worktree.

In the registered checkout, use this local `orca.yaml`. Orca keeps it outside Git and runs setup before the agent starts.

```yaml
setupAgentStartupPolicy: wait-for-setup
scripts:
  setup: ./scripts/tree-bootstrap.sh
  archive: ./scripts/tree-teardown.sh
```

Add `orca.yaml` on its own line in the local `.worktreeinclude` so Orca copies it into new worktrees.

## Test with a TV remote

The CI workflow checks Settings, app return, reorder, hardware TV inputs and custom labels, sideloaded app discovery and system App info, offline profiles, session-only LAN profile transfer and phone editing, OLED Screen Rest, and instrumentation on API 26 and 36 Android TV emulators. To reproduce with a physical TV on API 26 or later, build the debug APKs with `./gradlew :app:assembleFossDebug :test-fixture:assembleDebug :test-sideload-fixture:assembleDebug`.

1. Enable debugging in the TV's developer options. For a TV with Wireless debugging, open **Pair device with pairing code**, run `adb pair TV_IP:PAIRING_PORT`, and enter the code shown on the TV. If it does not connect automatically, use `adb connect TV_IP:DEBUG_PORT` with the separate address on the Wireless debugging screen. For a model that supports USB debugging, plug it into the development machine with a data cable and approve the debugging prompt. Confirm `adb devices -l` lists the TV as `device`.
2. Install the APKs with `adb install -r app/build/outputs/apk/foss/debug/app-foss-debug.apk` and `adb install -r test-fixture/build/outputs/apk/debug/test-fixture-debug.apk`. Use `adb -s SERIAL` for each command if more than one device is attached.
3. Open **Mirror** from the TV's Apps screen. For a fresh launch, use `adb shell am force-stop com.georgebuilds.tvhome.pilot` first. Confirm the focus highlight starts on **Device settings**. Press Center to open system settings, then Back once to return.
4. From Device settings press Right to enter the apps, then use the arrows to focus **TV Pilot Return Fixture**. Press Center and confirm the screen reads **TV Pilot Return Fixture is open**. Press Back once and verify the fixture tile is highlighted in Mirror before touching another navigation key.

The CI runner uses `./scripts/run-tv-emulator.sh` with the Android TV API and architecture. It creates a disposable AVD, runs the remote checks, and records verification captures as workflow artifacts.

Hold OK on an app or hardware TV input, release, and use the arrows to move it within the tile area. Back cancels and a fresh OK saves. Press Menu or Info on a focused app tile to open Android system **App info** directly. Open **All apps** in the control rail to launch any installed TV app, sideloaded standard app, or hardware input, hide TV apps/inputs or promote standard apps to Home without losing their original Home slots, or open **App info** in one click. **Layout profile** in the control rail adjusts Theme, Mode, and OLED-safe **SCREEN REST** (`Rest screen now`, `Ambient timer`, `Ambient display`), exports or previews an editable unified v1 JSON file (including `home.shown` standard apps, `items` labels and custom thumbnails for hardware ports and apps, and `screenRest` settings), and offers opt-in **Edit on your phone**, the first row of the menu: scan the QR code (or type the local URL and session code) on a phone on the same network to reorder, rename, hide and add apps, change the look and Screen rest, and send the result to the TV. The TV previews the changes and only the remote can apply them. Downloading, uploading and pasting the profile file, and `curl`, are on the same page under **Work with the file**. See the [offline transfer, edit and undo guide](docs/knowledge/layout-profile.md).

## Known Issues and Platform Compatibility

**Profile Sync networking and platform limits:**

- **No standby sync on Android 14 Energy Mode:** TVs running Android 14 Energy Mode (`LowPowerStandbyController`) block third-party network traffic shortly after the screen turns off. Mirror intentionally does not use wake locks or background standby polling; commits pushed while a TV is asleep pull automatically on wake or Home resume (after Wi-Fi re-associates) and during interactive awake intervals.
- **System CAs only for self-hosted GitLab and HTTPS:** HTTPS sources verify certificates against the Android system trust store only. Self-hosted GitLab or private HTTPS servers using custom or self-signed CAs not trusted by the system will fail TLS verification (use a publicly trusted certificate or an unauthenticated RFC 1918 LAN HTTP endpoint).
- **GitHub unauthenticated rate limit (60 requests/hour per IP):** Public GitHub repositories without a token share GitHub's 60/hr per-IP limit across every TV behind the same NAT. Add a fine-grained **`Contents: Read-only`** PAT for shared households or short intervals; authenticated `304 Not Modified` checks do not consume GitHub's rate limit.

Both builds register Mirror as a native Home candidate and an app in the TV launcher, and declare narrow `MAIN`/`LEANBACK_LAUNCHER`, `MAIN`/`LAUNCHER`, `MAIN`/`HOME`, and `HOME_SETTINGS` `<queries>`. When Mirror already resolves Home (or the FOSS service is connected), Mirror opens directly to your apps with zero setup prompts. Otherwise, Mirror keeps initial focus on **Device settings** and places one optional setup card above the rail and apps (press Up from **Device settings** or the top app row to reach it, Right for **Skip · Don't ask again**, or Back/Down to exit). Where the firmware offers the Android HOME role (API 29+) or Home settings, Play and standard TVs open the native selector directly, falling back to **Device settings** if no selector is usable. Play uses native routing exclusively. FOSS adds an optional Home-button service and physical-button test card when a concrete higher-priority OEM Home or blocked native route is detected. It starts off. From Mirror, manual **Default Home screen** setup and, on FOSS, **Home button override** (showing Off, Waiting, or On) and **Open Home button test** stay reachable in **Layout profile**. Selecting **Home button override** opens Android Accessibility settings; choose **Mirror Home button**, read the OS prompt and turn it on. Once bound, the Home setup card clears automatically. Launch an app, press physical Home once and check whether Mirror returns. To stop, turn the same service off and repeat the test; disabling retires automatic prompts while keeping manual setup available. The service requests key filtering, passes other keys through and does not request window events or content. Remote key delivery depends on firmware and competing services. [Android AccessibilityService](https://developer.android.com/reference/android/accessibilityservice/AccessibilityService) · [Android Home key](https://developer.android.com/reference/android/view/KeyEvent#KEYCODE_HOME)

Android 12 (API 31) normally lets the owner enable the service in Accessibility settings. Android 13 and later can restrict accessibility for sideloaded apps. If the option exists, open Mirror's app info and choose **Allow restricted settings** after reviewing the app. Some TV builds omit the toggle. Depending on firmware and installer, a session-API store such as modern F-Droid or explicit enabling with authorized ADB access may be necessary. Mirror has no store listing. [Android restricted settings](https://support.google.com/android/answer/12623953) · [F-Droid session installer](https://f-droid.org/2026/09/24/f-droid-2.0-a-new-chapter-for-android-freedom.html)

On affected Google TV builds, Home resolution has been observed with priority 2 for `com.google.android.apps.tv.launcherx`, priority 1 for `com.google.android.tungsten.setupwraith/.RecoveryActivity`, and priority 0 for third-party launchers. Check the current TV with `adb shell cmd package query-activities -a android.intent.action.MAIN -c android.intent.category.HOME`. The priorities and packages vary by build.

**Before disabling either stock package**, verify Mirror is installed with `adb shell pm path com.georgebuilds.tvhome.pilot`, start it with `adb shell am start -W -n com.georgebuilds.tvhome.pilot/.HomeScreen`, and use its remote to open Device settings. Have a recovery connection available. Disabling setupwraith can drop active Wi-Fi. Reconnect in Settings. Google Cast availability or behavior can also change. These optional user-0 commands affect native Home routing independently of the FOSS service.

| Stock package | Disable for the trial | Restore |
| --- | --- | --- |
| Google TV launcher | `adb shell pm disable-user --user 0 com.google.android.apps.tv.launcherx` | `adb shell pm enable --user 0 com.google.android.apps.tv.launcherx` |
| Setup recovery | `adb shell pm disable-user --user 0 com.google.android.tungsten.setupwraith` | `adb shell pm enable --user 0 com.google.android.tungsten.setupwraith` |

For a signer-checked upgrade, select the intended TV in `ANDROID_SERIAL`. Build locally, pull the installed base APK and compare the certificate before installing. A matching certificate and package ID allow an in-place debug update that keeps the layout.

```sh
./scripts/tree-bootstrap.sh
apk=app/build/outputs/apk/foss/debug/app-foss-debug.apk
installed=$(adb shell pm path com.georgebuilds.tvhome.pilot | tr -d '\r' | sed -n '1s/^package://p')
adb pull "$installed" mirror-installed.apk
signer="$ANDROID_HOME/build-tools/36.0.0/apksigner"
"$signer" verify --print-certs mirror-installed.apk
"$signer" verify --print-certs "$apk"
# After confirming identical signer SHA-256 digests:
adb install -r "$apk"
```

For an API 31 remote trial, leave stock packages enabled. Open the system page with `adb shell am start -a android.settings.ACCESSIBILITY_SETTINGS`, enable **Mirror Home button** using the remote, then confirm the service appears in `adb shell settings get secure enabled_accessibility_services`. Open another app from Mirror and press physical Home. Check `adb shell dumpsys activity activities` for the resumed component `com.georgebuilds.tvhome.pilot/.HomeScreen`. Disable the service on the same page, verify its entry disappears and repeat physical Home to confirm the previous native route.

## License

First-party source, labels, and drawable resources are licensed under the [MIT License](LICENSE). Bundled typography assets (`atkinson`, `inter`, `literata`, `plex-mono`) are licensed under the SIL Open Font License 1.1; see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) for upstream versions, URLs, and full license notices. Unsigned builds resolve Apache-2.0 runtime dependencies (including `OkHttp` and `Okio`) from Maven Central. Signed APK releases and store listings are not yet published.
