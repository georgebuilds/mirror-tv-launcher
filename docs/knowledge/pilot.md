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
