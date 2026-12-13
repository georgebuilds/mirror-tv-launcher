---
type: architecture
title: "Private launcher pilot"
tags: [android-tv, navigation, provenance]
---

# Private launcher pilot

The first journey starts on the TV’s launchable apps list. The remote opens an app, and returning selects the same component even if its position changes. If the app disappears, select the nearest valid row. Device settings is available on an otherwise empty catalog. The prototype uses a platform ListView so that the first hardware trial measures the platform’s built-in focus handling.

The app refreshes the TV catalog on return and when installed apps change while the launcher is open. An active move keeps its draft until Save or Cancel, then refreshes the list. An OK press follows the selected component across a refresh. The app queries the TV launcher category on a background thread and updates the list on the UI thread. A Kotlin/JVM module resolves a saved selection against a list of stable identifiers. The application ID is specific to this private pilot.

The pilot code, labels and drawable sources were authored for this repository using the Android SDK. Merlin and the planning worker inspected Hush v1.54 (commit `08ec0f45db8c37bc731a0a186bec0f6c44f6ece6`) to understand existing TV launcher behavior. George chose an independent implementation on 2026-12-12. Hush is a comparison target. Its history, sources, artwork and documentation are outside this checkout. The Gradle wrapper was generated with Gradle 9.5.0. A public software license, product name and distribution channel are pending.

The original `test-fixture` module is a separate debug APK with a platform Activity, a static screen and a local banner drawable. Its Leanback launcher entry lets the pilot discover it alongside installed TV apps. The pilot has no dependency on the fixture. CI runs the existing Settings smoke test before installing the fixture, then confirms that Down moves focus off Settings onto the fixture and Center opens its screen. The test waits for input focus before sending one Back. The fixture finishes its own Activity in response to Back, and the test checks that the pilot resumes with the fixture selected in its focused ListView. The journey uses real Android key events and observes foreground activities, window focus and accessibility hierarchy on API 26 and 36 TV images.

Hold OK on an app until its name appears in the move instructions. Release OK, then press Up or Down to move that app one row. Back restores the order from the start of the gesture and highlights the same component. A fresh OK saves the new order in the pilot's private preferences. Device settings stays first. A short OK opens the selected row and Back from the fixture restores its selection. Leaving the pilot during a move discards the draft.
