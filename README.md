# Mirror TV Launcher

Mirror is a private, offline-first Android TV launcher from George Builds. Use the remote to open a TV app or Device settings. Mirror remembers the selected app when the catalog changes. [Offline layout profiles](docs/knowledge/layout-profile.md) cover the grid and list, file transfer, Undo, and optional read-only LAN panels.

## Build and test

On an Android development machine, run as the developer who owns the checkout and SDK. Use Temurin 21 and install Android SDK Platform 37.0 and Build Tools 36.0.0. Set `JAVA_HOME` and `ANDROID_HOME` to those installations. From the checkout, run:

```sh
./gradlew :core:check :app:lintDebug :app:assembleDebug :app:assembleRelease
```

The installable development APK is `app/build/outputs/apk/debug/app-debug.apk`. The optimized release build is unsigned. To try it on a disposable Android TV emulator, install the debug APK and open **Mirror** from Apps. Opening it this way preserves the emulator’s default Home screen.

See the [pilot design and provenance](docs/knowledge/pilot.md). Project collaborators can send [private pilot feedback](https://github.com/georgebuilds/mirror-tv-launcher/issues). Include the TV model, OS version, and the remote sequence that produced the behavior.

## Orca worktrees

Run `./scripts/tree-bootstrap.sh` to test the Kotlin core and build the debug APK and the remote-test fixture. It uses `JAVA_HOME` and the configured Android SDK, or the local toolchain cached on Cronus. Run `./scripts/tree-teardown.sh` to remove generated build output from that worktree.

In the registered checkout, use this local `orca.yaml`. Orca keeps it outside Git and runs setup before the agent starts.

```yaml
setupAgentStartupPolicy: wait-for-setup
scripts:
  setup: ./scripts/tree-bootstrap.sh
  archive: ./scripts/tree-teardown.sh
```

Add `orca.yaml` on its own line in the local `.worktreeinclude` so Orca copies it into new worktrees.

## Test with a TV remote

The private Pilot workflow checks Settings, app return, reorder, offline profiles, and instrumentation on API 26 and 36 Android TV emulators. To reproduce with a physical TV on API 26 or later, build both debug APKs with `./gradlew :app:assembleDebug :test-fixture:assembleDebug`.

1. Enable debugging in the TV's developer options. For a TV with Wireless debugging, open **Pair device with pairing code**, run `adb pair TV_IP:PAIRING_PORT`, and enter the code shown on the TV. If it does not connect automatically, use `adb connect TV_IP:DEBUG_PORT` with the separate address on the Wireless debugging screen. For a model that supports USB debugging, plug it into the development machine with a data cable and approve the debugging prompt. Confirm `adb devices -l` lists the TV as `device`.
2. Install the APKs with `adb install -r app/build/outputs/apk/debug/app-debug.apk` and `adb install -r test-fixture/build/outputs/apk/debug/test-fixture-debug.apk`. Use `adb -s SERIAL` for each command if more than one device is attached.
3. Open **Mirror** from the TV's Apps screen. For a fresh launch, use `adb shell am force-stop com.georgebuilds.tvhome.pilot` first. Confirm the focus highlight starts on **Device settings**. Press Center to open system settings, then Back once to return.
4. From Device settings press Right to enter the apps, then use the arrows to focus **TV Pilot Return Fixture**. Press Center and confirm the screen reads **TV Pilot Return Fixture is open**. Press Back once and verify the fixture tile is highlighted in Mirror before touching another navigation key.

The CI runner uses `./scripts/run-tv-emulator.sh` with the Android TV API and architecture. It creates a disposable AVD, runs the remote checks, and records verification captures on the private run.

Hold OK on an app, release, and use the arrows to move it within the app area. Back cancels and a fresh OK saves. **Layout profile** in the control rail exports or previews an editable JSON file. See the [offline transfer, edit and undo guide](docs/knowledge/layout-profile.md).
