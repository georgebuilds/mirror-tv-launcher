#!/bin/sh
set -eu

root=$(CDPATH='' cd "$(dirname "$0")/.." && pwd -P)
cache_root="${XDG_CACHE_HOME:-$HOME/.cache}"
# Use an explicit toolchain first. The prior cache still serves existing Cronus worktrees.
for cache in "$cache_root/mirror-tv-launcher" "$cache_root/tv-home-pilot"; do
    if [ -z "${JAVA_HOME:-}" ] && [ -x "$cache/jdk21/bin/java" ]; then
        export JAVA_HOME="$cache/jdk21"
    fi
    if [ -z "${ANDROID_HOME:-}" ] && [ -z "${ANDROID_SDK_ROOT:-}" ] &&
        [ ! -f "$root/local.properties" ] && [ -d "$cache/sdk/platforms" ]; then
        export ANDROID_HOME="$cache/sdk"
    fi
done

cd "$root"
exec ./gradlew :core:test :app:assembleFossDebug :test-fixture:assembleDebug :test-sideload-fixture:assembleDebug
