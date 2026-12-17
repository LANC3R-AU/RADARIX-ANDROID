#!/usr/bin/env bash
# Run in the artifact extraction directory on a protected tag.
set -euo pipefail
umask 077
tag="${GITHUB_REF_NAME:?}"
[[ "$tag" =~ ^v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)(-(alpha|beta|rc)\.[1-9][0-9]*)?$ ]]
test "$tag" = "${APPROVED_TAG:?Set the reviewed tag in the release environment}"
trap 'rm -f "$RUNNER_TEMP/radarix.jks"' EXIT
printf %s "${KEYSTORE:?Missing Android signing secrets}" | base64 --decode > "$RUNNER_TEMP/radarix.jks"
tools=$(dirname "$(find "$ANDROID_HOME/build-tools" -name apksigner | sort -V | tail -1)")
apk="RADARIX-$tag.apk"
"$tools/apksigner" sign --ks "$RUNNER_TEMP/radarix.jks" --ks-key-alias "${KEY_ALIAS:?}" \
    --ks-pass env:STORE_PASSWORD --key-pass env:KEY_PASSWORD --out "$apk" apk/release/app-release-unsigned.apk
"$tools/apksigner" verify --verbose --print-certs "$apk" > "$RUNNER_TEMP/certificate.txt"
fingerprint=$(awk '/^Signer #1 certificate SHA-256 digest:/{print $NF}' "$RUNNER_TEMP/certificate.txt")
test -n "$fingerprint"
test "$fingerprint" = "${SIGNER_SHA256:?Expected SHA-256 certificate digest required}"
"$tools/aapt" dump badging "$apk" > "$RUNNER_TEMP/badging.txt"
grep -Fq "package: name='com.radarix.app'" "$RUNNER_TEMP/badging.txt"
grep -Fq "versionName='${tag#v}'" "$RUNNER_TEMP/badging.txt"
if grep -q application-debuggable "$RUNNER_TEMP/badging.txt"; then exit 1; fi
"$tools/zipalign" -c 4 "$apk"
sha256sum "$apk" > SHA256SUMS
sha256sum -c SHA256SUMS
