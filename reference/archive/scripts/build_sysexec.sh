#!/bin/bash
# 构建并签名 uid 1000 (android.uid.system) 的 SysExec APK
set -euo pipefail

SDK=/tmp/sdk
BT=/tmp/btm/android-13
SRC=/tmp/sysexec
OUT=/tmp/sysexec_out
KEYDIR=/tmp/aospplat

rm -rf "$SRC/build" "$OUT"
mkdir -p "$SRC/build" "$OUT"

echo "== javac =="
mkdir -p "$SRC/build/classes"
javac -source 8 -target 8 -nowarn \
  -bootclasspath "$SDK/platforms/android-27/android.jar" \
  -classpath "$SDK/platforms/android-27/android.jar" \
  -d "$SRC/build/classes" \
  "$SRC"/com/mgs/sysexec/*.java 2>&1 | grep -v "bootstrap class path\|source value\|target value\|deprecat" || true

echo "== d8 =="
"$BT/d8" --min-api 27 --output "$SRC/build" --lib "$SDK/platforms/android-27/android.jar" \
  "$SRC"/build/classes/com/mgs/sysexec/*.class

echo "== aapt2 compile =="
"$BT/aapt2" compile --dir "$SRC/res" -o "$SRC/build/compiled.zip" 2>/dev/null || true
echo "// placeholder" > "$SRC/build/empty.txt"
"$BT/aapt2" link \
  -I "$SDK/platforms/android-27/android.jar" \
  --manifest "$SRC/AndroidManifest.xml" \
  -o "$SRC/build/base.apk" \
  --java "$SRC/build/gen" \
  "$SRC/build/compiled.zip" 2>&1 | head -20

echo "== add dex =="
cd "$SRC/build"
cp base.apk "$OUT/base.apk"
zip -q -X "$OUT/base.apk" classes.dex

echo "== sign (v1, AOSP platform key) =="
"$BT/apksigner" sign \
  --ks "$KEYDIR/platform.p12" \
  --ks-type PKCS12 \
  --ks-pass pass:android \
  --key-pass pass:android \
  --v1-signing-enabled true \
  --v2-signing-enabled false \
  --out "$OUT/sysexec.apk" \
  "$OUT/base.apk"

echo "== verify =="
"$BT/apksigner" verify --print-certs "$OUT/sysexec.apk" | head -12
ls -la "$OUT/sysexec.apk"
