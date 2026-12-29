#!/usr/bin/env bash
set -euo pipefail

# Ultra-fast offline APK builder for HotspotGuard (zero third-party dependencies).
PROJECT_DIR="$(cd "$(dirname "$0")" && pwd)"
SDK_DIR="${ANDROID_HOME:-/opt/android-sdk}"
BUILD_TOOLS="${SDK_DIR}/build-tools/35.0.0"
PLATFORM_JAR="${SDK_DIR}/platforms/android-35/android.jar"

APP_DIR="${PROJECT_DIR}/app"
SRC_DIR="${APP_DIR}/src/main"
OUT_DIR="${APP_DIR}/build/sdk-out"
RES_ZIP="${OUT_DIR}/compiled_res.zip"
GEN_DIR="${OUT_DIR}/gen"
CLASSES_DIR="${OUT_DIR}/classes"
DEX_DIR="${OUT_DIR}/dex"
UNSIGNED_APK="${OUT_DIR}/HotspotGuard-unsigned.apk"
ALIGNED_APK="${OUT_DIR}/HotspotGuard-aligned.apk"
SIGNED_APK="${APP_DIR}/build/outputs/apk/debug/app-debug.apk"
KEYSTORE="${HOME}/.android/hotspotguard-debug.keystore"

rm -rf "${OUT_DIR}"
mkdir -p "${GEN_DIR}" "${CLASSES_DIR}" "${DEX_DIR}" "$(dirname "${SIGNED_APK}")"

echo "[1/6] Compiling resources with aapt2..."
"${BUILD_TOOLS}/aapt2" compile \
  --dir "${SRC_DIR}/res" \
  -o "${RES_ZIP}"

echo "[2/6] Linking resources and generating R.java..."
STAGED_MANIFEST="${OUT_DIR}/AndroidManifest.xml"
sed 's|<manifest xmlns:android="http://schemas.android.com/apk/res/android">|<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.hotspotguard.app">|' \
  "${SRC_DIR}/AndroidManifest.xml" > "${STAGED_MANIFEST}"

"${BUILD_TOOLS}/aapt2" link \
  -I "${PLATFORM_JAR}" \
  --manifest "${STAGED_MANIFEST}" \
  --min-sdk-version 24 \
  --target-sdk-version 35 \
  --version-code 2 \
  --version-name "1.1.0" \
  --java "${GEN_DIR}" \
  -o "${UNSIGNED_APK}" \
  "${RES_ZIP}"

echo "[3/6] Compiling Java sources..."
mapfile -t JAVA_FILES < <(find "${SRC_DIR}/java" "${GEN_DIR}" -name "*.java" | sort)
javac \
  -source 11 -target 11 \
  -encoding UTF-8 \
  -cp "${PLATFORM_JAR}" \
  -d "${CLASSES_DIR}" \
  "${JAVA_FILES[@]}"

echo "[4/6] Converting bytecode to DEX with d8..."
mapfile -t CLASS_FILES < <(find "${CLASSES_DIR}" -name "*.class" | sort)
"${BUILD_TOOLS}/d8" \
  --min-api 24 \
  --lib "${PLATFORM_JAR}" \
  --output "${DEX_DIR}" \
  "${CLASS_FILES[@]}"

# Add classes.dex to the APK root
(cd "${DEX_DIR}" && zip -uj "${UNSIGNED_APK}" classes.dex)

echo "[5/6] Zipaligning APK..."
"${BUILD_TOOLS}/zipalign" -f -p 4 "${UNSIGNED_APK}" "${ALIGNED_APK}"

echo "[6/6] Signing debug APK..."
mkdir -p "$(dirname "${KEYSTORE}")"
if [ ! -f "${KEYSTORE}" ]; then
  keytool -genkeypair \
    -keystore "${KEYSTORE}" \
    -storepass android \
    -keypass android \
    -alias androiddebugkey \
    -dname "CN=Android Debug,O=Android,C=US" \
    -keyalg RSA \
    -keysize 2048 \
    -validity 10000 \
    >/dev/null 2>&1
fi

"${BUILD_TOOLS}/apksigner" sign \
  --ks "${KEYSTORE}" \
  --ks-pass pass:android \
  --key-pass pass:android \
  --ks-key-alias androiddebugkey \
  --out "${SIGNED_APK}" \
  "${ALIGNED_APK}"

echo "Verifying APK signature..."
"${BUILD_TOOLS}/apksigner" verify --print-certs "${SIGNED_APK}"

echo ""
ls -lh "${SIGNED_APK}"
echo "SUCCESS: ${SIGNED_APK}"
