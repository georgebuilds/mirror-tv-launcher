---
type: architecture
title: "Mirror TV Launcher architecture"
tags: [android-tv, navigation, provenance]
---

# Mirror TV Launcher architecture

Mirror's native Home shows installed TV apps in a grid or list alongside permanent Device settings and Layout profile controls. Home starts with Device settings available while it loads the catalog. The remote opens an app, and returning selects the same component even if its position changed. If the app disappears, Mirror selects the nearest valid slot. The original pilot used a platform ListView for the first hardware trial.

The launcher reads app labels, artwork, and layout state on a background thread. It refreshes on return and when installed apps change. A move keeps its draft until Save or Cancel, then refreshes the catalog. An OK press follows the selected component across a refresh. The Kotlin/JVM module handles focus anchors, navigation, and layout proposals. Android supplies the catalog, artwork, file picker, and application-private profile store. The application ID stays `com.georgebuilds.tvhome.pilot` so test installs can update with their layout intact.

The source, labels, and drawable resources were authored for this repository using the Android SDK. Merlin and the planning worker inspected Hush v1.54 (commit `08ec0f45db8c37bc731a0a186bec0f6c44f6ece6`) to understand existing TV launcher behavior. George chose an independent implementation on 2026-12-12. Hush is a comparison target. Its history, sources, artwork and documentation are outside this checkout. The Gradle wrapper was generated with Gradle 9.5.0. Mirror and its repository are private. Public licensing and distribution are pending.

The `test-fixture` module is a separate debug APK with a platform Activity, a static screen, and a local banner drawable. CI exercises Device settings before installing it, then navigates to the fixture using the D-pad. It waits for actual window focus before sending Back and observes the resumed Activity and selected tile in the accessibility hierarchy. The API 26 and 36 TV runs also exercise moving, profile review and recovery, and the Android instrumentation tests.

See [offline layout profiles](layout-profile.md) for the versioned file format, transfer, and Undo.

The optional LAN reader uses Square's [OkHttp](https://square.github.io/okhttp/) 5.3.2 and its [Okio](https://square.github.io/okio/) dependency under Apache License 2.0. Gradle resolves these libraries from Maven Central. The panel views, contracts and fixtures are original project code.

The FOSS and Play variants share the Home activity, native intent filters, application ID and debug signing configuration. A variant menu slot supplies an optional action in Layout profile. Only FOSS packages the Home-button service, its settings action and its resources. Android owns the opt-in and unbinds the service when disabled. FOSS dogfooding uses `./scripts/tree-bootstrap.sh`; the two debug APKs cannot be installed side by side. See [platform compatibility and recovery](https://github.com/georgebuilds/mirror-tv-launcher#known-issues-and-platform-compatibility).

The FOSS runtime classpath resolves Kotlin stdlib 2.4.21, JetBrains annotations 13.0, OkHttp Android 5.3.2, Okio JVM 3.16.4, AndroidX annotation 1.9.1, Startup 1.2.0 and Tracing 1.0.0. Each published POM declares Apache License 2.0. Repeat the inventory with `./gradlew :app:dependencies --configuration fossDebugRuntimeClasspath`. The distribution flavor name describes the build boundary. The project has no approved public source license or F-Droid build metadata. The wrapper distribution checksum, AGP and Kotlin versions, SDK platform and Build Tools are pinned. An F-Droid packaging trial would still need authorized source availability and licensing, build metadata specifying the FOSS variant, and clean independent builds compared for reproducibility.
