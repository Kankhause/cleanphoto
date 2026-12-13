#!/usr/bin/env bash
# 纯 JVM 算法测试：用真实照片跑一遍去元数据，并打印结果。
set -euo pipefail

APP_DIR="$(cd "$(dirname "$0")/.." && pwd)"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
PLATFORM="$SDK/platforms/android-34/android.jar"
OUT="$APP_DIR/build/test"

rm -rf "$OUT"
mkdir -p "$OUT"
javac -source 8 -target 8 -nowarn -encoding UTF-8 \
  -d "$OUT" \
  "$APP_DIR"/src/io/github/ccch1mneyyy/cleanphoto/MetaStripper.java \
  "$APP_DIR"/src/io/github/ccch1mneyyy/cleanphoto/OrientationProbe.java \
  "$APP_DIR"/src/io/github/ccch1mneyyy/cleanphoto/MinimalExif.java \
  "$APP_DIR"/tools/StripTest.java

java -cp "$OUT" io.github.ccch1mneyyy.cleanphoto.StripTest "$@"
