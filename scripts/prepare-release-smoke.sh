#!/usr/bin/env bash
# Create test-only signed APKs on the disposable TV runner. The key never leaves this process's scratch directory.
set +x
set -euo pipefail
umask 077

output=${1:?Usage: $0 OUTPUT_DIR}
mkdir "$output"
scratch=$(mktemp -d)
trap 'rm -rf -- "$scratch"' EXIT
build_tools=${ANDROID_HOME:?}/build-tools/36.0.0
export MIRROR_RELEASE_KEYSTORE="$scratch/smoke.p12"
export MIRROR_RELEASE_KEY_ALIAS=mirror-release
export MIRROR_RELEASE_STORE_PASS
MIRROR_RELEASE_STORE_PASS=$(python3 -c 'import secrets; print(secrets.token_hex(24))')
unset MIRROR_RELEASE_KEY_PASS
keytool -genkeypair -noprompt -keystore "$MIRROR_RELEASE_KEYSTORE" -storetype PKCS12 \
    -storepass:env MIRROR_RELEASE_STORE_PASS -alias "$MIRROR_RELEASE_KEY_ALIAS" \
    -keyalg RSA -keysize 2048 -validity 30 -dname 'CN=Mirror CI Release Smoke'
export MIRROR_RELEASE_CERT_SHA256
MIRROR_RELEASE_CERT_SHA256=$(keytool -exportcert -keystore "$MIRROR_RELEASE_KEYSTORE" \
    -storepass:env MIRROR_RELEASE_STORE_PASS -alias "$MIRROR_RELEASE_KEY_ALIAS" | sha256sum | cut -d ' ' -f 1)

badging=$("$build_tools/aapt" dump badging app/build/outputs/apk/foss/release/app-foss-release-unsigned.apk)
version=$(printf '%s\n' "$badging" | sed -n "s/^package: .* versionName='\([^']*\)'.*/\1/p")
version_code=$(printf '%s\n' "$badging" | sed -n "s/^package: .* versionCode='\([0-9]*\)'.*/\1/p")
scripts/sign-release-apks.sh "$version" "$version_code" "$output/signed"
(cd "$output/signed" && sha256sum --check --strict ./*.apk.sha256)
ln -s "signed/mirror-$version-foss.apk" "$output/foss.apk"
ln -s "signed/mirror-$version-play.apk" "$output/play.apk"

if MIRROR_RELEASE_CERT_SHA256=$(printf '%064d' 0) \
    scripts/sign-release-apks.sh "$version" "$version_code" "$output/wrong-signer" > "$scratch/wrong-signer.log" 2>&1; then
    echo 'Staging unexpectedly accepted an unapproved signing certificate.' >&2
    exit 1
fi
grep -Fx 'The signing certificate does not match MIRROR_RELEASE_CERT_SHA256.' "$scratch/wrong-signer.log"
test ! -e "$output/wrong-signer"

if scripts/sign-release-apks.sh "$version" "$((version_code + 1))" "$output/wrong-version" > "$scratch/wrong-version.log" 2>&1; then
    echo 'Staging unexpectedly accepted the wrong Android version code.' >&2
    exit 1
fi
grep -F 'Unexpected package or version' "$scratch/wrong-version.log"
test ! -e "$output/wrong-version"

# A lower-version package with the same ID and disposable signer exercises Android's update path.
older_version_code=$((version_code - 1))
test "$older_version_code" -gt 0
printf '%s\n' '<manifest xmlns:android="http://schemas.android.com/apk/res/android"' \
    "  package=\"com.georgebuilds.tvhome.pilot\" android:versionCode=\"$older_version_code\" android:versionName=\"update-fixture\">" \
    '  <uses-sdk android:minSdkVersion="26" android:targetSdkVersion="37" />' \
    '  <application android:hasCode="false" />' '</manifest>' > "$scratch/AndroidManifest.xml"
"$build_tools/aapt" package -M "$scratch/AndroidManifest.xml" -I "$ANDROID_HOME/platforms/android-37.0/android.jar" \
    -F "$scratch/older-unaligned.apk"
"$build_tools/zipalign" -f 4 "$scratch/older-unaligned.apk" "$scratch/older-unsigned.apk"
"$build_tools/apksigner" sign --ks "$MIRROR_RELEASE_KEYSTORE" --ks-key-alias "$MIRROR_RELEASE_KEY_ALIAS" \
    --ks-pass env:MIRROR_RELEASE_STORE_PASS --key-pass env:MIRROR_RELEASE_STORE_PASS \
    --v4-signing-enabled false --out "$output/older.apk" "$scratch/older-unsigned.apk"
