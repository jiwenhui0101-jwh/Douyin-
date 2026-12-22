#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
INPUT="${1:-$ROOT/input/DouyinAudienceCounter-0.5.1-Aibo.apk}"
DIST="${2:-$ROOT/dist}"
WORK="$ROOT/build/patch-work"
DECODED="$WORK/decoded"
APK_NAME="DouyinAudienceCounter-0.5.6-adaptive-viewer-overlay-auto-open-fix.apk"
EXPECTED_CERT_SHA256="f048c8033d225722bf1a841427d2a42f792861f30de68b96e80db58268fbd425"

if [[ ! -f "$INPUT" ]]; then
  echo "ERROR: input APK not found: $INPUT" >&2
  exit 2
fi

: "${ANDROID_KEYSTORE_BASE64:?Missing ANDROID_KEYSTORE_BASE64 GitHub Actions secret}"
: "${ANDROID_KEYSTORE_PASSWORD:?Missing ANDROID_KEYSTORE_PASSWORD GitHub Actions secret}"
: "${ANDROID_KEY_ALIAS:?Missing ANDROID_KEY_ALIAS GitHub Actions secret}"
: "${ANDROID_KEY_PASSWORD:?Missing ANDROID_KEY_PASSWORD GitHub Actions secret}"
if [[ "$ANDROID_KEY_ALIAS" != "aibo-release" ]]; then
  echo "ERROR: ANDROID_KEY_ALIAS must be aibo-release." >&2
  exit 6
fi

mkdir -p "$WORK" "$DIST"
rm -rf "$DECODED"
KS="$WORK/release.keystore"
trap 'rm -f "$KS"' EXIT
# Normalize pasted line breaks/spaces, then validate without ever printing the secret.
KEYSTORE_B64_CLEAN="$(printf '%s' "$ANDROID_KEYSTORE_BASE64" | tr -d '[:space:]')"
STORE_PASS="$(printf '%s' "$ANDROID_KEYSTORE_PASSWORD" | tr -d '[:space:]')"
KEY_PASS="$(printf '%s' "$ANDROID_KEY_PASSWORD" | tr -d '[:space:]')"
if [[ ! "$KEYSTORE_B64_CLEAN" =~ ^[A-Za-z0-9+/]*={0,2}$ ]] || (( ${#KEYSTORE_B64_CLEAN} % 4 != 0 )); then
  echo "ERROR: ANDROID_KEYSTORE_BASE64 is incomplete or contains non-Base64 characters. Re-copy the entire value into that GitHub secret." >&2
  exit 8
fi
if ! printf '%s' "$KEYSTORE_B64_CLEAN" | base64 --decode > "$KS"; then
  rm -f "$KS"
  echo "ERROR: ANDROID_KEYSTORE_BASE64 could not be decoded. Re-copy the full Base64 value." >&2
  exit 8
fi
unset KEYSTORE_B64_CLEAN
if [[ ! -s "$KS" ]]; then
  echo "ERROR: decoded signing keystore is empty." >&2
  exit 8
fi
if ! keytool -list -keystore "$KS" -storepass "$STORE_PASS" >/dev/null 2>&1; then
  echo "ERROR: ANDROID_KEYSTORE_PASSWORD is incorrect for the decoded keystore. Re-copy the SECOND Value from the signing kit." >&2
  exit 8
fi
if ! keytool -list -keystore "$KS" -storepass "$STORE_PASS" -alias "$ANDROID_KEY_ALIAS" >/dev/null 2>&1; then
  echo "ERROR: ANDROID_KEY_ALIAS was not found in the decoded keystore." >&2
  exit 8
fi

apktool d -f "$INPUT" -o "$DECODED"
python3 "$ROOT/tools/patch_manifest.py" "$DECODED"
python3 "$ROOT/overlay-patch/patch_manifest_accessibility.py" "$DECODED"
python3 "$ROOT/ci/update_apktool_version.py" "$DECODED"
python3 "$ROOT/ci/set_client_version.py" "$DECODED"
python3 "$ROOT/tools/patch_appearance_smali.py" "$DECODED"
python3 "$ROOT/tools/patch_auto_open_douyin.py" "$DECODED"

gradle --no-daemon --stacktrace --max-workers=2 -p "$ROOT/LicenseGate" :app:assembleRelease
mapfile -t DEX_FILES < <(find "$ROOT/LicenseGate/app/build/intermediates/dex/release" -type f -name '*.dex' | sort -V)
if [[ ${#DEX_FILES[@]} -lt 1 ]]; then
  echo "ERROR: R8 did not produce a DEX file" >&2
  exit 3
fi
if [[ ${#DEX_FILES[@]} -gt 8 ]]; then
  echo "ERROR: unexpected number of gate DEX files: ${#DEX_FILES[@]}" >&2
  exit 3
fi

apktool b "$DECODED" -o "$WORK/audience-unsigned.apk"
mkdir -p "$WORK/dex-stage"
rm -f "$WORK/dex-stage"/*.dex
for i in "${!DEX_FILES[@]}"; do
  index=$((i + 4))
  if [[ $index -eq 1 ]]; then name="classes.dex"; else name="classes${index}.dex"; fi
  cp "${DEX_FILES[$i]}" "$WORK/dex-stage/$name"
done
(cd "$WORK/dex-stage" && zip -q -0 "$WORK/audience-unsigned.apk" *.dex)
for i in "${!DEX_FILES[@]}"; do
  expected=$((i + 4))
  if [[ $expected -eq 1 ]]; then name="classes.dex"; else name="classes${expected}.dex"; fi
  if ! unzip -Z1 "$WORK/audience-unsigned.apk" | grep -Fxq "$name"; then
    echo "ERROR: injected DEX entry missing from APK root: $name" >&2
    exit 4
  fi
done
unzip -t "$WORK/audience-unsigned.apk" >/dev/null

SDK_ROOT="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
BUILD_TOOLS="$SDK_ROOT/build-tools/35.0.0"
"$BUILD_TOOLS/zipalign" -f -p 4 "$WORK/audience-unsigned.apk" "$WORK/audience-aligned.apk"
"$BUILD_TOOLS/apksigner" sign --ks "$KS" --ks-key-alias "$ANDROID_KEY_ALIAS" \
  --ks-pass "pass:$STORE_PASS" --key-pass "pass:$KEY_PASS" \
  --out "$DIST/$APK_NAME" "$WORK/audience-aligned.apk"

VERIFY_OUTPUT="$("$BUILD_TOOLS/apksigner" verify --verbose --print-certs "$DIST/$APK_NAME")"
printf '%s\n' "$VERIFY_OUTPUT"
printf '%s\n' "$VERIFY_OUTPUT" | grep -F "Signer #1 certificate SHA-256 digest: $EXPECTED_CERT_SHA256" >/dev/null || {
  echo "ERROR: APK release certificate fingerprint does not match the locked Aibo release certificate." >&2
  exit 7
}

BADGING="$("$BUILD_TOOLS/aapt" dump badging "$DIST/$APK_NAME")"
printf '%s\n' "$BADGING" | grep -F "package: name='com.jiwenhui.audiencecounter' versionCode='15' versionName='0.5.6-adaptive-viewer-overlay-auto-open-fix'" >/dev/null || {
  echo "ERROR: final APK package/version metadata does not match the expected release version." >&2
  printf '%s\n' "$BADGING" | head -5 >&2
  exit 5
}

gradle --no-daemon --stacktrace --max-workers=2 -p "$ROOT/LicenseRegistrar" :app:assembleRelease
REGISTRAR_GRADLE_APK="$ROOT/LicenseRegistrar/app/build/outputs/apk/release/app-release.apk"
if [[ ! -s "$REGISTRAR_GRADLE_APK" ]]; then
  echo "ERROR: registrar release APK was not produced." >&2
  exit 9
fi
# Gradle currently emits the registrar with its default debug certificate.
# Re-align and replace that signature with the same fixed owner release key used by the customer APK.
"$BUILD_TOOLS/zipalign" -f -p 4 "$REGISTRAR_GRADLE_APK" "$WORK/registrar-aligned.apk"
"$BUILD_TOOLS/apksigner" sign --ks "$KS" --ks-key-alias "$ANDROID_KEY_ALIAS" \
  --ks-pass "pass:$STORE_PASS" --key-pass "pass:$KEY_PASS" \
  --out "$DIST/AiboLicenseRegistrar.apk" "$WORK/registrar-aligned.apk"
REGISTRAR_VERIFY_OUTPUT="$("$BUILD_TOOLS/apksigner" verify --verbose --print-certs "$DIST/AiboLicenseRegistrar.apk")"
printf '%s\\n' "$REGISTRAR_VERIFY_OUTPUT"
printf '%s\\n' "$REGISTRAR_VERIFY_OUTPUT" | grep -F "Signer #1 certificate SHA-256 digest: $EXPECTED_CERT_SHA256" >/dev/null || {
  echo "ERROR: registrar APK certificate fingerprint does not match the locked Aibo release certificate." >&2
  exit 10
}
{
  printf 'Signing mode: fixed owner release keystore for both APKs\\n'
  printf 'Release certificate SHA-256: %s\\n' "$EXPECTED_CERT_SHA256"
  printf 'Customer APK version: 0.5.6 / versionCode 15\\n'
  printf 'Registrar APK signing: verified against the same release certificate\\n'
} > "$DIST/BUILD-NOTES.txt"
sha256sum "$DIST"/*.apk > "$DIST/SHA256SUMS"
ls -lh "$DIST"
