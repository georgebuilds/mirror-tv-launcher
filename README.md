# TV Home Pilot

TV Home Pilot is a private Android TV launcher pilot from George Builds. Use the remote to open a TV app or device settings. The pilot remembers the selected row when the app catalog changes. TV Home Pilot is a working name.

## Build and test

On an Android development machine, run as the developer who owns the checkout and SDK. Use Temurin 21 and install Android SDK Platform 37.0 and Build Tools 36.0.0. Set `JAVA_HOME` and `ANDROID_HOME` to those installations. From the checkout, run:

```sh
./gradlew :core:check :app:lintDebug :app:assembleDebug :app:assembleRelease
```

The installable development APK is `app/build/outputs/apk/debug/app-debug.apk`. The optimized release build is unsigned. To try it on a disposable Android TV emulator, install the debug APK and open **TV Home Pilot** from Apps. Opening it this way preserves the emulator’s default Home screen.

See the [pilot design and provenance](docs/knowledge/pilot.md). Project collaborators can send [private pilot feedback](https://github.com/georgebuilds/tv-home-pilot/issues). Include the TV model, OS version, and the remote sequence that produced the behavior.
