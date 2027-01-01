#!/bin/sh
# Start a fresh TV image on the CI runner and run all suites or one self-contained shard.
set -eu
api=${1:?Usage: $0 <api> <arch> [all|smoke|lan-foss|play]}
arch=${2:?Usage: $0 <api> <arch> [all|smoke|lan-foss|play]}
if [ "${3:-}" = "--shard" ]; then
    shard=${4:?Usage: $0 <api> <arch> --shard <all|smoke|lan-foss|play>}
else
    shard=${3:-all}
fi
case "$shard" in
    all|smoke|lan-foss|play) ;;
    *)
        echo "Unknown TV emulator shard: $shard (expected all, smoke, lan-foss, or play)" >&2
        exit 2
        ;;
esac

sdk=${ANDROID_HOME:?}
export PATH="$sdk/cmdline-tools/latest/bin:$sdk/platform-tools:$PATH"
export ANDROID_AVD_HOME="$HOME/.android/avd"
image="system-images;android-$api;android-tv;$arch"
avd="tv-home-layout-ci-api$api"
export ANDROID_SERIAL=emulator-5580
export PILOT_TEST_AVD="$avd"

yes | sdkmanager --licenses >/dev/null
sdkmanager --install emulator "$image" >/dev/null
mkdir -p "$ANDROID_AVD_HOME"
printf 'no\n' | avdmanager create avd --force -n "$avd" --package "$image" --device tv_1080p

log=$(mktemp)
adb start-server
"$sdk/emulator/emulator" -avd "$avd" -port 5580 -cores 2 \
    -no-window -gpu swiftshader_indirect -no-snapshot -noaudio -no-boot-anim >"$log" 2>&1 &
emulator_pid=$!
cleanup() {
    status=$?
    if [ "$status" -ne 0 ]; then
        echo "=== Android crash logcat ===" >&2
        timeout 10 adb logcat -d -b crash -v time 2>/dev/null | tail -120 >&2 || true
        echo "=== AndroidRuntime / System.err logcat ===" >&2
        timeout 10 adb logcat -d -v time '*:S' AndroidRuntime:E System.err:W 2>/dev/null | tail -80 >&2 || true
        echo "=== Emulator log tail ===" >&2
        tail -80 "$log" >&2
    fi
    kill "$emulator_pid" 2>/dev/null || true
    wait "$emulator_pid" 2>/dev/null || true
    rm -f "$log"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

prepare_device() {
    [ "$(timeout 10 adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] &&
        timeout 10 adb shell input keyevent 82 &&
        timeout 10 adb shell settings put global stay_on_while_plugged_in 7 &&
        timeout 10 adb shell settings put system screen_off_timeout 2147483647 &&
        timeout 10 adb shell settings put secure sleep_timeout -1 &&
        timeout 10 adb shell settings put secure screensaver_enabled 0 &&
        timeout 10 adb shell settings put secure screensaver_activate_on_sleep 0 &&
        timeout 10 adb shell settings put secure screensaver_activate_on_dock 0 &&
        timeout 10 adb shell settings put global window_animation_scale 0 &&
        timeout 10 adb shell settings put global transition_animation_scale 0 &&
        timeout 10 adb shell settings put global animator_duration_scale 0
}

# ADB can reconnect after boot_completed before the first shell command succeeds.
deadline=$(($(date +%s) + 600))
until prepare_device; do
    if [ "$(date +%s)" -ge "$deadline" ] || ! kill -0 "$emulator_pid" 2>/dev/null; then
        echo "Android TV emulator did not become ready for remote input" >&2
        exit 1
    fi
    sleep 2
done
echo "Android TV API $api is ready for remote input on $ANDROID_SERIAL (shard: $shard)."

install_base_apks() {
    adb install -r app/build/outputs/apk/foss/debug/app-foss-debug.apk
    adb install -r test-fixture/build/outputs/apk/debug/test-fixture-debug.apk
}

run_instrument_tests() {
    # Exercise the APKs signed and built together, with both fixtures installed.
    adb install -r test-sideload-fixture/build/outputs/apk/debug/test-sideload-fixture-debug.apk
    adb install -r -t app/build/outputs/apk/androidTest/foss/debug/app-foss-debug-androidTest.apk
    result=$(adb shell am instrument -w com.georgebuilds.tvhome.pilot.test/androidx.test.runner.AndroidJUnitRunner)
    printf '%s\n' "$result"
    # Retrieve the screenshots captured inside AndroidJUnitRunner.
    theme_dir=build/tv-evidence/themes
    mkdir -p "$theme_dir"
    for name in $(adb shell run-as com.georgebuilds.tvhome.pilot ls files/theme-evidence 2>/dev/null | tr -d '\r'); do
        case "$name" in
            *.png|wallpaper-contrast.csv) adb exec-out run-as com.georgebuilds.tvhome.pilot cat "files/theme-evidence/$name" > "$theme_dir/$name" ;;
        esac
    done
    printf '%s\n' "$result" | grep -Eq '^OK \([0-9]+ tests?\)'
}

run_release_smoke() {
    release_dir=$PILOT_RELEASE_SMOKE_DIR
    package=com.georgebuilds.tvhome.pilot
    if result=$(timeout 45 adb install -r "$release_dir/foss.apk" 2>&1); then
        echo 'A differently signed APK unexpectedly replaced the debug install.' >&2
        exit 1
    fi
    printf '%s\n' "$result" | grep -F INSTALL_FAILED_UPDATE_INCOMPATIBLE

    timeout 45 adb uninstall "$package"
    ./scripts/test-tv-settings.sh "$release_dir/foss.apk"
    echo 'Clean FOSS release install opened Mirror and Device settings.'
    timeout 45 adb uninstall "$package"
    ./scripts/test-tv-settings.sh "$release_dir/play.apk"
    echo 'Clean Play release install opened Mirror and Device settings.'
    timeout 45 adb uninstall "$package"
    timeout 45 adb install "$release_dir/older.apk"
    ./scripts/test-tv-settings.sh "$release_dir/foss.apk"
    echo 'FOSS release upgraded the lower-version package with the same signer.'
}

run_shard_smoke() {
    ./scripts/test-tv-settings.sh
    python3 -u scripts/test-tv-app-return.py
    run_instrument_tests
    adb shell pm clear com.georgebuilds.tvhome.pilot
    python3 -u scripts/test-tv-home-button.py
    if [ -n "${PILOT_RELEASE_SMOKE_DIR:-}" ]; then run_release_smoke; fi
}

run_shard_lan_foss() {
    install_base_apks
    adb install -r test-sideload-fixture/build/outputs/apk/debug/test-sideload-fixture-debug.apk
    python3 -u scripts/test-tv-sideload-appinfo.py
    python3 -u scripts/test-tv-lan-transfer.py --flavor foss
    python3 -u scripts/test-tv-phone-editor.py --flavor foss
}

run_shard_play() {
    install_base_apks
    if [ -f app/build/outputs/apk/play/debug/app-play-debug.apk ]; then
        adb install -r app/build/outputs/apk/play/debug/app-play-debug.apk
        python3 -u scripts/test-tv-lan-transfer.py --flavor play
        python3 -u scripts/test-tv-phone-editor.py --flavor play
    fi
}

case "$shard" in
    smoke)
        run_shard_smoke
        ;;
    lan-foss)
        run_shard_lan_foss
        ;;
    play)
        run_shard_play
        ;;
    all)
        run_shard_smoke
        adb shell pm clear com.georgebuilds.tvhome.pilot
        run_shard_lan_foss
        adb shell pm clear com.georgebuilds.tvhome.pilot
        run_shard_play
        ;;
esac
