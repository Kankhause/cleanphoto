#!/usr/bin/env bash
# Build the CleanPhoto APK without Gradle.
#
# Requires:
#   - JDK 17 (javac/keytool)
#   - Android SDK platform-34 (android.jar)
#   - Android build-tools (aapt2 / zipalign / apksigner), and d8.jar from Google build-tools
#
# Notes for Linux ARM hosts (e.g. Termux proot / Ubuntu arm64):
#   Google's build-tools binaries are x86_64 only, so on arm64 install the distro build-tools:
#     apt-get install android-sdk-build-tools
#   and this script will use /usr/lib/android-sdk/build-tools/29.0.3 when present.
#
# Signing key is kept OUTSIDE the repository:
#   default keystore: $HOME/.config/cleanphoto/keystore.jks
#   default password file: $HOME/.config/cleanphoto/pass.txt
#   override with CLEANPHOTO_KEYSTORE / CLEANPHOTO_STORE_PASS / CLEANPHOTO_KEY_ALIAS / CLEANPHOTO_KEY_DIR
set -euo pipefail

APP_DIR="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
PLATFORM="$SDK/platforms/android-34/android.jar"
D8_JAR="$SDK/build-tools/34.0.0/lib/d8.jar"

if [ -n "${BT_DIR:-}" ]; then
  BT="$BT_DIR"
elif [ -x /usr/lib/android-sdk/build-tools/29.0.3/aapt2 ]; then
  BT=/usr/lib/android-sdk/build-tools/29.0.3
else
  BT="$SDK/build-tools/34.0.0"
fi

KEY_DIR="${CLEANPHOTO_KEY_DIR:-$HOME/.config/cleanphoto}"
KEYSTORE="${CLEANPHOTO_KEYSTORE:-$KEY_DIR/keystore.jks}"
KEY_ALIAS="${CLEANPHOTO_KEY_ALIAS:-cleanphoto}"
PASS_FILE="$KEY_DIR/pass.txt"
BUILD="$APP_DIR/build"
OUT_DIR="${CLEANPHOTO_OUT_DIR:-}"
APK_NAME="cleanphoto-2.3.apk"

for tool in aapt2 zipalign apksigner; do
  if [ ! -x "$BT/$tool" ]; then
    echo "missing $BT/$tool (install Android build-tools; on arm64: apt-get install android-sdk-build-tools)" >&2
    exit 1
  fi
done
if [ ! -f "$PLATFORM" ] || [ ! -f "$D8_JAR" ]; then
  echo "missing Android platform-34 android.jar or d8.jar (see README → Build)" >&2
  exit 1
fi

STORE_PASS="${CLEANPHOTO_STORE_PASS:-}"
if [ -z "$STORE_PASS" ] && [ -f "$PASS_FILE" ]; then
  STORE_PASS="$(cat "$PASS_FILE")"
fi

rm -rf "$BUILD"
mkdir -p "$BUILD/classes" "$BUILD/dex" "$BUILD/gen"

echo "[1/7] compile resources"
"$BT/aapt2" compile --dir "$APP_DIR/res" -o "$BUILD/res.zip"

echo "[2/7] link resources + manifest"
"$BT/aapt2" link -o "$BUILD/app-unsigned.apk" \
  -I "$PLATFORM" \
  --manifest "$APP_DIR/AndroidManifest.xml" \
  -R "$BUILD/res.zip" \
  --auto-add-overlay \
  --java "$BUILD/gen" \
  --min-sdk-version 29 \
  --target-sdk-version 34 \
  --version-code 14 \
  --version-name 2.3

echo "[3/7] compile Java"
mapfile -t SOURCES < <(find "$APP_DIR/src" "$BUILD/gen" -name '*.java')
javac -source 8 -target 8 -nowarn -encoding UTF-8 \
  -bootclasspath "$PLATFORM" \
  -d "$BUILD/classes" \
  "${SOURCES[@]}"

echo "[4/7] dex"
(cd "$BUILD/classes" && jar cf "$BUILD/classes.jar" .)
java -cp "$D8_JAR" com.android.tools.r8.D8 \
  --lib "$PLATFORM" --min-api 29 \
  --output "$BUILD/dex" "$BUILD/classes.jar"

echo "[5/7] put classes.dex into APK"
python3 - "$BUILD/app-unsigned.apk" "$BUILD/dex/classes.dex" "$BUILD/app-dexed.apk" <<'PY'
import sys, zipfile

src, dex, dst = sys.argv[1], sys.argv[2], sys.argv[3]
with zipfile.ZipFile(src) as zin, zipfile.ZipFile(dst, "w", zipfile.ZIP_DEFLATED) as zout:
    for item in zin.infolist():
        zout.writestr(item, zin.read(item.filename))
    zout.write(dex, "classes.dex")
print("dex added:", dst)
PY

echo "[6/7] align + sign"
"$BT/zipalign" -f -p 4 "$BUILD/app-dexed.apk" "$BUILD/app-aligned.apk"
if [ ! -f "$KEYSTORE" ]; then
  mkdir -p "$KEY_DIR"
  chmod 700 "$KEY_DIR" 2>/dev/null || true
  if [ -z "$STORE_PASS" ]; then
    STORE_PASS="$(head -c 18 /dev/urandom | base64 | tr -d '/+=' | head -c 20)"
  fi
  echo "generating signing key: $KEYSTORE"
  keytool -genkeypair -keystore "$KEYSTORE" \
    -storepass "$STORE_PASS" -keypass "$STORE_PASS" \
    -alias "$KEY_ALIAS" -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=CleanPhoto, O=Local, C=CN" >/dev/null 2>&1
  printf '%s' "$STORE_PASS" > "$PASS_FILE"
  chmod 600 "$PASS_FILE" 2>/dev/null || true
fi
if [ -z "$STORE_PASS" ]; then
  echo "missing signing password: set CLEANPHOTO_STORE_PASS or create $PASS_FILE" >&2
  exit 1
fi
"$BT/apksigner" sign \
  --ks "$KEYSTORE" \
  --ks-pass "pass:$STORE_PASS" \
  --key-pass "pass:$STORE_PASS" \
  --ks-key-alias "$KEY_ALIAS" \
  --v1-signing-enabled true \
  --v2-signing-enabled true \
  --v3-signing-enabled true \
  --out "$BUILD/$APK_NAME" \
  "$BUILD/app-aligned.apk"
"$BT/apksigner" verify --verbose "$BUILD/$APK_NAME" | head -4

echo "[7/7] done"
if [ -n "$OUT_DIR" ] && mkdir -p "$OUT_DIR" 2>/dev/null \
   && cp -f "$BUILD/$APK_NAME" "$OUT_DIR/$APK_NAME" 2>/dev/null; then
  echo "APK: $OUT_DIR/$APK_NAME"
else
  echo "APK: $BUILD/$APK_NAME"
fi
