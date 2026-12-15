# Mirror TV Launcher

[![codecov](https://codecov.io/gh/georgebuilds/mirror-tv-launcher/graph/badge.svg?branch=main)](https://codecov.io/gh/georgebuilds/mirror-tv-launcher)

Mirror is an MIT-licensed, offline-first Android TV launcher from George Builds. Use the remote to open a TV app, hardware TV input (HDMI or built-in tuner), or Device settings. Mirror remembers the selected app or input when the catalog changes. [Offline layout profiles](docs/knowledge/layout-profile.md) cover the grid and list, hidden items, custom input/app labels, editing from your phone, file transfer, Undo, and optional read-only LAN panels.

## Build and test

On an Android development machine, run as the developer who owns the checkout and SDK. Use Temurin 21 and install Android SDK Platform 37.0 and Build Tools 36.0.0. Set `JAVA_HOME` and `ANDROID_HOME` to those installations. From the checkout, run:

```sh
./gradlew :core:check :app:lintFossDebug :app:lintPlayDebug :app:assembleFossDebug :app:assemblePlayDebug :app:assembleRelease
```

The FOSS development APK is `app/build/outputs/apk/foss/debug/app-foss-debug.apk`. Play debug builds to `app/build/outputs/apk/play/debug/app-play-debug.apk`. Both optimized release APKs are unsigned. To try it on a disposable Android TV emulator, install the debug APK and open **Mirror** from Apps. Opening it this way preserves the emulator’s default Home screen.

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

Hold OK on an app or hardware TV input, release, and use the arrows to move it within the tile area. Back cancels and a fresh OK saves. Press Menu or Info on a focused app tile to open Android system **App info** directly. Open **All apps** in the control rail to launch any installed TV app, sideloaded standard app, or hardware input, hide TV apps/inputs or promote standard apps to Home without losing their original Home slots, or open **App info** in one click. **Layout profile** in the control rail adjusts Theme, Mode, and OLED-safe **SCREEN REST** (`Rest screen now`, `Ambient timer`, `Ambient display`), exports or previews an editable JSON file (including optional v3 `shown` standard apps, custom `labels` for hardware ports and apps, and `ambient` settings), and offers opt-in **Edit on your phone**, the first row of the menu: scan the QR code (or type the local URL and session code) on a phone on the same network to reorder, rename, hide and add apps, change the look and Screen rest, and send the result to the TV. The TV previews the changes and only the remote can apply them. Downloading, uploading and pasting the profile file, and `curl`, are on the same page under **Work with the file**. See the [offline transfer, edit and undo guide](docs/knowledge/layout-profile.md).

## Known Issues and Platform Compatibility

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

First-party source, labels, and drawable resources are licensed under the [MIT License](LICENSE). Unsigned builds resolve Apache-2.0 runtime dependencies (including `OkHttp` and `Okio`) from Maven Central. Signed APK releases and store listings are not yet published.
