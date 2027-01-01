#!/usr/bin/env bash
# =============================================================================
# Build, 16K-align, v1+v2 sign (NO v3/v4), and verify SYNTHETICA ReV Manager APK
# =============================================================================
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
MGR_DIR="$REPO_ROOT/manager"
RELEASE_DIR="/home/antigravity/mockingjay-release"
OUT_APK="$RELEASE_DIR/SYNTHETICA-ReV-1.2-Mockingjay-Manager.apk"
PIN_JSON="$REPO_ROOT/configs/manager-pin.json"
KS_DIR="/home/antigravity/.secrets/mockingjay-keystore"
KS_FILE="$KS_DIR/mockingjay-manager.jks"
KS_ENV="$KS_DIR/keystore.env"
DONOR_KSUD="/tmp/build-cache/donors/libksud.so"
DONOR_REZYGISK="/tmp/build-cache/donors/ReZygisk-v1.0.0-release.zip"
EXPECTED_KSUD_SHA="c305965796afb55ae8dad3a122935c995a818e07c637a9ef4c3e375202e4a427"
EXPECTED_REZYGISK_SHA="7904649b8dcaf2b060c3432df4fee302aeb1258da199d2b425335e82d49510e6"
BUILD_TOOLS="/opt/android-sdk/build-tools/35.0.0"

export ANDROID_HOME="/opt/android-sdk"
export ANDROID_SDK_ROOT="/opt/android-sdk"

mkdir -p "$RELEASE_DIR" "$MGR_DIR/app/src/main/jniLibs/arm64-v8a" "$MGR_DIR/app/src/main/assets/modules"
[ -f "$DONOR_KSUD" ] || { echo "ERROR: missing donor libksud.so at $DONOR_KSUD" >&2; exit 1; }
echo "$EXPECTED_KSUD_SHA  $DONOR_KSUD" | sha256sum -c -
cp -f "$DONOR_KSUD" "$MGR_DIR/app/src/main/jniLibs/arm64-v8a/libksud.so"

if [ ! -f "$DONOR_REZYGISK" ]; then
  echo "Downloading ReZygisk v1.0.0 donor..."
  curl -fsSL -o "$DONOR_REZYGISK" "https://github.com/PerformanC/ReZygisk/releases/download/v1.0.0/ReZygisk-v1.0.0-release.zip"
fi
echo "$EXPECTED_REZYGISK_SHA  $DONOR_REZYGISK" | sha256sum -c -
cp -f "$DONOR_REZYGISK" "$MGR_DIR/app/src/main/assets/modules/ReZygisk-v1.0.0-release.zip"

[ -f "$KS_FILE" ] && [ -f "$KS_ENV" ] || { echo "ERROR: missing exclusive keystore in $KS_DIR" >&2; exit 1; }
set -a
# shellcheck disable=SC1090
source "$KS_ENV"
set +a

cd "$MGR_DIR"
chmod +x ./gradlew
GRADLE_INIT_ARGS=()
[ -f /tmp/build-cache/mirror.init.gradle ] && GRADLE_INIT_ARGS=(-I /tmp/build-cache/mirror.init.gradle)
./gradlew "${GRADLE_INIT_ARGS[@]}" assembleRelease --no-daemon

UNSIGNED_APK="$(find "$MGR_DIR/app/build/outputs/apk/release" -name '*-unsigned.apk' | head -n 1)"
[ -n "$UNSIGNED_APK" ] && [ -f "$UNSIGNED_APK" ] || { echo "ERROR: unsigned release APK not found" >&2; exit 1; }

ALIGNED_APK="/tmp/build-cache/SYNTHETICA-ReV-aligned.apk"
rm -f "$ALIGNED_APK" "$OUT_APK" "$OUT_APK.idsig" "$RELEASE_DIR/SYNTHETICA-ReV-1.0-Mockingjay-Manager.apk"
"$BUILD_TOOLS/zipalign" -f -P 16 4 "$UNSIGNED_APK" "$ALIGNED_APK"

"$BUILD_TOOLS/apksigner" sign \
  --ks "$KS_FILE" \
  --ks-key-alias "$KS_ALIAS" \
  --ks-pass env:KS_PASS \
  --key-pass env:KS_PASS \
  --v1-signing-enabled true \
  --v2-signing-enabled true \
  --v3-signing-enabled false \
  --v4-signing-enabled false \
  --out "$OUT_APK" \
  "$ALIGNED_APK"

echo "=== Verifying 16 KiB alignment ==="
"$BUILD_TOOLS/zipalign" -c -P 16 4 "$OUT_APK"

echo "=== Verifying APK Signature Schemes (must be v2=true, v3=false) ==="
VERIFY_OUT="$("$BUILD_TOOLS/apksigner" verify -v --print-certs "$OUT_APK")"
echo "$VERIFY_OUT"
echo "$VERIFY_OUT" | grep -q "Verified using v2 scheme (APK Signature Scheme v2): true"
echo "$VERIFY_OUT" | grep -q "Verified using v3 scheme (APK Signature Scheme v3): false"

EXPECTED_CERT="$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["cert_sha256"])' "$PIN_JSON")"
ACTUAL_CERT="$(echo "$VERIFY_OUT" | grep -m1 'SHA-256 digest:' | awk '{print $NF}' | tr -d ': ' | tr '[:upper:]' '[:lower:]')"
echo "Expected cert SHA-256: $EXPECTED_CERT"
echo "Actual   cert SHA-256: $ACTUAL_CERT"
[ "$ACTUAL_CERT" = "$EXPECTED_CERT" ] || { echo "ERROR: certificate SHA-256 mismatch!" >&2; exit 1; }

echo "=== Verifying bundled arm64-v8a native libraries & offline ReZygisk ==="
python3 - "$OUT_APK" "$EXPECTED_KSUD_SHA" "$EXPECTED_REZYGISK_SHA" <<'PY'
import hashlib, sys, zipfile
apk, exp_sha, exp_rz = sys.argv[1], sys.argv[2], sys.argv[3]
with zipfile.ZipFile(apk) as z:
    names = set(z.namelist())
    for req in ("lib/arm64-v8a/libksud.so", "lib/arm64-v8a/libkernelsu.so", "lib/arm64-v8a/libmjsusfs.so"):
        assert req in names, f"Missing {req}"
        zi = z.getinfo(req)
        data = z.read(req)
        print(f"  {req}: size={len(data)} bytes, compress_type={zi.compress_type}, sha256={hashlib.sha256(data).hexdigest()}")
    ksud_info = z.getinfo("lib/arm64-v8a/libksud.so")
    ksud_data = z.read("lib/arm64-v8a/libksud.so")
    assert ksud_info.compress_type in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED), f"Unexpected compression type: {ksud_info.compress_type}"
    assert hashlib.sha256(ksud_data).hexdigest() == exp_sha, "libksud.so was modified or stripped!"
    rz_name = "assets/modules/ReZygisk-v1.0.0-release.zip"
    assert rz_name in names, f"Missing {rz_name}"
    rz_data = z.read(rz_name)
    assert hashlib.sha256(rz_data).hexdigest() == exp_rz, "ReZygisk zip hash mismatch!"
    print(f"  {rz_name}: size={len(rz_data)} bytes, sha256={exp_rz}")
    print("OK: All native libraries and offline ReZygisk verified intact.")
PY

ls -lh "$OUT_APK"
echo "MANAGER APK BUILD & VERIFICATION COMPLETE: $OUT_APK"
