#!/usr/bin/env bash
set -euo pipefail

PROJECT_ROOT="$(cd "$(dirname "$0")" && pwd)"
cd "$PROJECT_ROOT"

SDK_ROOT="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$SDK_ROOT" ] || [ ! -d "$SDK_ROOT" ]; then
  echo "ERROR: Set ANDROID_HOME or ANDROID_SDK_ROOT before running build.sh" >&2
  exit 1
fi

BUILD_TOOLS="$(ls -d "$SDK_ROOT"/build-tools/* 2>/dev/null | sort -V | tail -n1)"
PLATFORM_DIR="$(ls -d "$SDK_ROOT"/platforms/android-* 2>/dev/null | sort -V | tail -n1)"

AAPT2="$BUILD_TOOLS/aapt2"
ZIPALIGN="$BUILD_TOOLS/zipalign"
D8_JAR="$BUILD_TOOLS/lib/d8.jar"
APKSIGNER_JAR="$BUILD_TOOLS/lib/apksigner.jar"
ANDROID_JAR="$PLATFORM_DIR/android.jar"

for f in "$AAPT2" "$ZIPALIGN" "$D8_JAR" "$APKSIGNER_JAR" "$ANDROID_JAR"; do
  if [ ! -f "$f" ]; then
    echo "ERROR: Missing SDK tool: $f" >&2
    exit 1
  fi
done

BUILD_DIR="$PROJECT_ROOT/build/apk"
DIST_DIR="$PROJECT_ROOT/dist"
rm -rf "$BUILD_DIR"
mkdir -p "$BUILD_DIR/gen" "$BUILD_DIR/classes" "$BUILD_DIR/dex" "$DIST_DIR"

echo "[1/6] aapt2 compile resources..."
"$AAPT2" compile --dir app/src/main/res -o "$BUILD_DIR/res.zip"

echo "[2/6] aapt2 link resources..."
"$AAPT2" link \
  -I "$ANDROID_JAR" \
  --manifest app/src/main/AndroidManifest.xml \
  --java "$BUILD_DIR/gen" \
  --min-sdk-version 26 \
  --target-sdk-version 34 \
  -o "$BUILD_DIR/unsigned.apk" \
  "$BUILD_DIR/res.zip"

echo "[3/6] Compile Java sources..."
mapfile -t JAVA_SOURCES < <(find app/src/main/java "$BUILD_DIR/gen" -name '*.java')
javac --release 8 -encoding UTF-8 -classpath "$ANDROID_JAR" -d "$BUILD_DIR/classes" "${JAVA_SOURCES[@]}"

echo "[4/6] D8 convert bytecode to DEX..."
mapfile -t CLASS_FILES < <(find "$BUILD_DIR/classes" -name '*.class')
java -cp "$D8_JAR" com.android.tools.r8.D8 \
  --lib "$ANDROID_JAR" \
  --min-api 26 \
  --release \
  --output "$BUILD_DIR/dex" \
  "${CLASS_FILES[@]}"

echo "[5/6] Pack classes.dex & zipalign..."
(cd "$BUILD_DIR/dex" && zip -q "$BUILD_DIR/unsigned.apk" classes.dex)
"$ZIPALIGN" -f -p 4 "$BUILD_DIR/unsigned.apk" "$BUILD_DIR/aligned.apk"

echo "[6/6] Sign APK (V1/V2/V3)..."
KEYSTORE="${KEYSTORE_PATH:-$DIST_DIR/signing.keystore}"
KS_PASS="${KEYSTORE_PASS:-android}"
KEY_ALIAS="${KEY_ALIAS:-tailctl}"
KEY_PASS="${KEY_PASS:-android}"

if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -v \
    -keystore "$KEYSTORE" \
    -alias "$KEY_ALIAS" \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass "$KS_PASS" -keypass "$KEY_PASS" \
    -dname "CN=TailCtl, OU=OpenSource, O=TailCtl, L=Unknown, ST=Unknown, C=US" >/dev/null 2>&1
fi

OUT_APK="$DIST_DIR/TailCtl.apk"
java -jar "$APKSIGNER_JAR" sign \
  --ks "$KEYSTORE" \
  --ks-key-alias "$KEY_ALIAS" \
  --ks-pass "pass:$KS_PASS" \
  --key-pass "pass:$KEY_PASS" \
  --out "$OUT_APK" \
  "$BUILD_DIR/aligned.apk"

echo "Build succeeded: $OUT_APK ($(du -h "$OUT_APK" | cut -f1))"
