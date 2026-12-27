#!/usr/bin/env bash
# Stage both checked APKs and their checksums using a keystore held outside the repository.
set +x
set -euo pipefail
umask 077

version=${1:?Usage: $0 VERSION VERSION_CODE OUTPUT_DIR}
version_code=${2:?Usage: $0 VERSION VERSION_CODE OUTPUT_DIR}
output_dir=${3:?Usage: $0 VERSION VERSION_CODE OUTPUT_DIR}
[[ "$version" =~ ^[0-9][0-9A-Za-z.-]*$ && "$version_code" =~ ^[1-9][0-9]*$ ]] || {
    echo 'Expected a filename-safe version and a positive Android version code.' >&2
    exit 1
}
[[ ! -e "$output_dir" && ! -L "$output_dir" ]] || {
    echo 'Choose a new output directory.' >&2
    exit 1
}
[[ -z "$(git status --porcelain)" ]] || {
    echo 'Stage release APKs from a clean checkout.' >&2
    exit 1
}
revision=$(git rev-parse --verify HEAD)
build_tools=${ANDROID_HOME:?}/build-tools/36.0.0
keystore=${MIRROR_RELEASE_KEYSTORE:?Set the path to the approved keystore outside the repository}
alias=${MIRROR_RELEASE_KEY_ALIAS:-mirror-release}
expected_cert=${MIRROR_RELEASE_CERT_SHA256:?Set the approved signing certificate SHA-256 fingerprint}
: "${MIRROR_RELEASE_STORE_PASS:?Load the keystore password into the environment}"
export MIRROR_RELEASE_KEY_PASS=${MIRROR_RELEASE_KEY_PASS:-$MIRROR_RELEASE_STORE_PASS}

keystore_cert=$(keytool -exportcert -keystore "$keystore" -alias "$alias" \
    -storepass:env MIRROR_RELEASE_STORE_PASS | sha256sum | cut -d ' ' -f 1)
if [[ "$keystore_cert" != "$expected_cert" ]]; then
    echo 'The signing certificate does not match MIRROR_RELEASE_CERT_SHA256.' >&2
    exit 1
fi

python3 -E scripts/check-variant-apks.py --release-only
staging=$(mktemp -d "$output_dir.tmp.XXXXXX")
trap 'rm -rf -- "$staging"' EXIT

for flavor in foss play; do
    input="app/build/outputs/apk/$flavor/release/app-$flavor-release-unsigned.apk"
    filename="mirror-$version-$flavor.apk"
    badging=$("$build_tools/aapt" dump badging "$input")
    if ! printf '%s\n' "$badging" | grep -F \
        "package: name='com.georgebuilds.tvhome.pilot' versionCode='$version_code' versionName='$version' " >/dev/null; then
        echo "Unexpected package or version in $input." >&2
        exit 1
    fi
    if ! unzip -p "$input" META-INF/version-control-info.textproto | grep -Fx "  revision: \"$revision\"" >/dev/null; then
        echo "The embedded source revision in $input does not match HEAD." >&2
        exit 1
    fi
    "$build_tools/zipalign" -c 4 "$input"
    "$build_tools/apksigner" sign --ks "$keystore" --ks-key-alias "$alias" \
        --ks-pass env:MIRROR_RELEASE_STORE_PASS --key-pass env:MIRROR_RELEASE_KEY_PASS \
        --v4-signing-enabled false --out "$staging/$filename" "$input"
    signer=$("$build_tools/apksigner" verify --print-certs "$staging/$filename" |
        sed -n 's/^Signer #[0-9][0-9]* certificate SHA-256 digest: //p')
    if [[ "$signer" != "$expected_cert" ]]; then
        echo "Unexpected APK signer for $filename." >&2
        exit 1
    fi
    (cd "$staging" && sha256sum "$filename" > "$filename.sha256")
done

mv -T -n -- "$staging" "$output_dir"
[[ ! -e "$staging" ]] || { echo 'The output directory already exists.' >&2; exit 1; }
printf 'Staged FOSS and Play APKs with signer SHA-256 %s\n' "$expected_cert"
