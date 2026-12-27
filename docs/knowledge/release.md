---
type: guide
title: "Mirror GitHub APK releases"
tags: [android-tv, release, reproducibility]
---

# GitHub APK releases

GitHub Releases is the approved channel for Mirror's first public APK once the physical phone gate passes. Record a pass in iPhone Safari and Android Chrome for the LAN phone editor before publishing. Cover QR and code entry, app and appearance edits, TV Preview, Apply, Cancel and Undo, reopening a saved copy, and the second-phone notice. Use an authorized disposable TV runtime on the same private network as the phones.

The first version is `v0.1.0`, with Android `versionName` `0.1.0` and `versionCode` `2`. Both APKs use `com.georgebuilds.tvhome.pilot`, minSdk 26, and target SDK 37. GitHub distributes both FOSS and Play builds. Play here names the APK flavor that uses native Home routing.

## Signing and install compatibility

The two public APK flavors share one dedicated release certificate. The owner or signing keeper establishes the secure keystore location, separate encrypted backup, recovery access, and approved certificate fingerprint before signing public artifacts. Keep the keystore and password outside the checkout and CI. Run signing on the approved host with tracing disabled. Provide the password through the process environment from the approved store. [Android signing guidance](https://developer.android.com/studio/publish/app-signing)

Android requires a matching certificate and an equal or higher version code for an in-place update. The private debug pilot keeps its existing key. A public APK with the dedicated certificate cannot update that pilot in place. Both use the same app ID, so a single Android user can have only one installed copy. Test the public APK on a separate disposable device or AVD. Removing a pilot installation erases its app data. [Android update rules](https://developer.android.com/google/play/app-updates)

## Verify and stage

Use Temurin 21, SDK Platform 37.0, and Build Tools 36.0.0. Start from a clean Git clone with `.git/HEAD` at the candidate commit. Pilot compares both unsigned APKs against a fresh clone at that same commit. It also exercises clean FOSS and Play installs, a rejected replacement with a different certificate, and an update from an older package with the same disposable certificate on Android TV API 26. The smoke APKs and signing key stay on the disposable runner.

Build with `./gradlew --no-build-cache :app:assembleRelease`. Compare both unsigned APK hashes against the passing exact-commit Pilot verification before using the signing key. Set `MIRROR_RELEASE_KEYSTORE` to the approved keystore path and `MIRROR_RELEASE_CERT_SHA256` to its recorded lowercase fingerprint. The signing script reads `MIRROR_RELEASE_STORE_PASS` from the process environment. Set `MIRROR_RELEASE_KEY_ALIAS` when the alias differs from `mirror-release`, and `MIRROR_RELEASE_KEY_PASS` when the key has a separate password. Put the JDK's `bin` directory on `PATH`.

```sh
./scripts/sign-release-apks.sh 0.1.0 2 "$staging_dir"
(cd "$staging_dir" && sha256sum --check --strict ./*.apk.sha256)
```

Use a new staging directory. The script checks the embedded Git revision, APK version and flavor isolation, the approved certificate, and the package signatures. It stages one checksum alongside each APK.

## Publish after the physical phone gate

Confirm the release version is unused and tag the exact green main commit. Create a GitHub draft release with `gh release create --verify-tag --draft`, the release notes, the FOSS and Play APKs and their `.sha256` files. Download the draft assets into a fresh directory and verify each checksum, certificate, and app version. Test both downloaded APKs on a disposable TV emulator. For later releases, exercise an in-place update from the previous public APK on a disposable TV. Publish the verified draft after the physical phone evidence is recorded, then recheck the tag and downloads over signed-out HTTPS. [GitHub CLI release creation](https://cli.github.com/manual/gh_release_create)
