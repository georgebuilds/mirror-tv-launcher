#!/bin/sh
set -eu
# Cronus keeps this pilot's toolchain in a per-user cache. CI supplies the same tools via its environment.
cache="${XDG_CACHE_HOME:-$HOME/.cache}/tv-home-pilot"
if [ -z "${JAVA_HOME:-}" ] && [ -x "$cache/jdk21/bin/java" ]; then export JAVA_HOME="$cache/jdk21"; fi
if [ -z "${ANDROID_HOME:-}" ] && [ -d "$cache/sdk/platforms" ]; then export ANDROID_HOME="$cache/sdk"; fi
exec ./gradlew :core:test :app:assembleDebug
