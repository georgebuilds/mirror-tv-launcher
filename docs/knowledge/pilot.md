---
type: architecture
title: "Private launcher pilot"
tags: [android-tv, navigation, provenance]
---

# Private launcher pilot

The first journey starts on the TV’s launchable apps list. The remote opens an app, and returning selects the same component even if its position changes. If the app disappears, select the nearest valid row. Device settings is available on an otherwise empty catalog. The prototype uses a platform ListView so that the first hardware trial measures the platform’s built-in focus handling.

The app queries the TV launcher category on a background thread and updates the list on the UI thread. A Kotlin/JVM module resolves a saved selection against a list of stable identifiers. The application ID is specific to this private pilot.

The pilot code, labels and drawable sources were authored for this repository using the Android SDK. Merlin and the planning worker inspected Hush v1.54 (commit `08ec0f45db8c37bc731a0a186bec0f6c44f6ece6`) to understand existing TV launcher behavior. George chose an independent implementation on 2026-12-12. Hush is a comparison target. Its history, sources, artwork and documentation are outside this checkout. The Gradle wrapper was generated with Gradle 9.5.0. A public software license, product name and distribution channel are pending.
