#!/bin/sh
# Start a fresh TV image on the CI runner.
set -eu
sdk=${ANDROID_HOME:?}
export PATH="$sdk/cmdline-tools/latest/bin:$sdk/platform-tools:$PATH"
export ANDROID_AVD_HOME="$HOME/.android/avd"
image="system-images;android-$1;android-tv;$2"
avd=tv-home-layout-ci-api$1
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
echo "Android TV API $1 is ready for remote input on $ANDROID_SERIAL."

./scripts/test-tv-settings.sh
python3 -u scripts/test-tv-app-return.py
python3 -u scripts/test-tv-layout.py
python3 -u scripts/test-tv-panels.py
python3 -u scripts/test-tv-hidden-apps.py
python3 -u scripts/test-tv-inputs.py
adb install -r test-sideload-fixture/build/outputs/apk/debug/test-sideload-fixture-debug.apk
python3 -u scripts/test-tv-sideload-appinfo.py
python3 -u scripts/test-tv-lan-transfer.py --flavor foss
python3 -u scripts/test-tv-phone-editor.py --flavor foss
python3 -u scripts/test-tv-ambient.py --flavor foss
python3 -u scripts/test-tv-sync.py
# Exercise the APKs signed and built together, with both fixtures still installed.
adb install -r -t app/build/outputs/apk/androidTest/foss/debug/app-foss-debug-androidTest.apk
result=$(adb shell am instrument -w com.georgebuilds.tvhome.pilot.test/androidx.test.runner.AndroidJUnitRunner)
printf '%s\n' "$result"
printf '%s\n' "$result" | grep -Eq '^OK \([0-9]+ tests?\)'

# Run Home-button journey on FOSS before switching to Play for LAN parity verification.
python3 -u scripts/test-tv-home-button.py

if [ -f app/build/outputs/apk/play/debug/app-play-debug.apk ]; then
    adb install -r app/build/outputs/apk/play/debug/app-play-debug.apk
    python3 -u scripts/test-tv-lan-transfer.py --flavor play
    python3 -u scripts/test-tv-phone-editor.py --flavor play
    python3 -u scripts/test-tv-ambient.py --flavor play
fi
