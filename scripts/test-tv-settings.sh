#!/bin/sh
# Run on the CI runner as its runner user with one disposable Android TV emulator attached.
set -eu
pkg=com.georgebuilds.tvhome.pilot
adb install -r "${1:-app/build/outputs/apk/foss/debug/app-foss-debug.apk}"
timeout 30 adb shell am start -W -n "$pkg/.HomeScreen" >/dev/null

wait_for_row() {
    for attempt in $(seq 1 20); do
        if adb shell uiautomator dump /data/local/tmp/tvhome-window.xml >/dev/null 2>&1 &&
            adb shell cat /data/local/tmp/tvhome-window.xml | grep -q 'content-desc="Device settings"'; then
            return 0
        fi
        sleep 1
    done
    echo "Device settings was missing from the TV launcher" >&2
    return 1
}

wait_for_package() {
    for attempt in $(seq 1 20); do
        if adb shell dumpsys activity activities |
            grep -E 'mResumedActivity|topResumedActivity|ResumedActivity:' | grep -Fq "$1/" &&
            adb shell dumpsys window | grep -F 'mCurrentFocus=' | grep -Fq " $1/"; then
            return 0
        fi
        sleep 1
    done
    echo "Expected $1 to be resumed with an input-focused window" >&2
    return 1
}

settings=$(adb shell cmd package resolve-activity --brief -a android.settings.SETTINGS |
    tr -d '\r' | tail -1 | cut -d/ -f1)
case "$settings" in
    ''|*' '*|"$pkg") echo "Cannot identify the TV settings package: $settings" >&2; exit 1 ;;
esac
api=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
wait_for_package "$pkg"
wait_for_row
echo "API $api: Mirror is foreground with the Device settings row."
adb shell input keyevent KEYCODE_DPAD_CENTER
wait_for_package "$settings"
echo "API $api: D-pad Center opened $settings."
adb shell input keyevent KEYCODE_BACK
wait_for_package "$pkg"
wait_for_row
echo "API $api: Back returned to $pkg with the Device settings row."
