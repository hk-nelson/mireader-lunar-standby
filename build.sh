#!/bin/bash
# 构建「息屏农历日历」设备端 App
#
# 关键点：
#   - classes.dex 必须在 APK 根目录（aapt add 时用相对路径，不能带目录前缀）
#   - 用 platform key 签名，以获得 INSTALL_PACKAGES / REBOOT 等权限
#   - 以 android.uid.system 共享 UID 运行（= uid 1000）
#
# 前置：
#   1) 跑 tools/fetch_toolchain.sh 下载 buildtools 与 android.jar
#   2) 准备 platform 签名密钥（见 docs/SIGNING.md）
#
# 用法: ./build.sh [签名密钥路径]
set -euo pipefail

PROJ="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
MIREADER_HOME="${MIREADER_HOME:-$PROJ/../..}"   # → ~/.hermes/mireader

# toolchain 查找顺序（前者优先）：
#   1) 环境变量
#   2) 项目内 toolchain/（tools/fetch_toolchain.sh 下载的默认位置）
#   3) ~/.hermes/mireader/toolchain/（本机实际位置）
find_first() {
  for c in "$@"; do
    [ -e "$c" ] && { echo "$c"; return; }
  done
  echo ""
}

BT="${MIREADER_BUILDTOOLS:-$(find_first "$PROJ/toolchain/buildtools" "$MIREADER_HOME/buildtools")}"
KS="${1:-${MIREADER_PLATFORM_KEY:-$(find_first "$MIREADER_HOME/signing/platform.p12" "$PROJ/signing/platform.p12")}}"
KS_PASS="${MIREADER_KEY_PASS:-android}"
KS_ALIAS="${MIREADER_KEY_ALIAS:-platform}"
ANDROID_JAR="${ANDROID_JAR:-$(find_first "$PROJ/toolchain/android.jar" "$MIREADER_HOME/toolchain/android.jar")}"

OUT="$PROJ/build"

if [ -z "$KS" ]; then
  echo "!! 未指定签名密钥。用法: ./build.sh <platform.p12>"
  echo "   或设置环境变量 MIREADER_PLATFORM_KEY"
  echo "   见 docs/SIGNING.md"
  exit 1
fi
if [ -z "$ANDROID_JAR" ]; then
  echo "!! 找不到 android.jar。任选其一："
  echo "   - 跑 tools/fetch_toolchain.sh"
  echo "   - 设 ANDROID_JAR=/path/to/android.jar"
  echo "   - 放到 $MIREADER_HOME/toolchain/android.jar"
  exit 1
fi
for f in "$KS" "$ANDROID_JAR"; do
  [ -f "$f" ] || { echo "!! 缺少文件: $f"; exit 1; }
done
for t in aapt aapt2 d8 zipalign apksigner; do
  [ -x "$BT/$t" ] || { echo "!! 缺少工具: $BT/$t （跑 tools/fetch_toolchain.sh）"; exit 1; }
done

echo "==> toolchain"
echo "    buildtools : $BT"
echo "    android.jar: $ANDROID_JAR"
echo "    签名密钥  : $KS"

rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/gen" "$OUT/dex"

echo "==> 1/5 编译 Java"
javac -encoding UTF-8 -source 8 -target 8 \
  -bootclasspath "$ANDROID_JAR" -cp "$ANDROID_JAR" \
  -d "$OUT/classes" \
  $(find "$PROJ/app/src" -name '*.java')

echo "==> 2/5 资源与 Manifest"
"$BT/aapt" package -f -M "$PROJ/app/AndroidManifest.xml" \
  -I "$ANDROID_JAR" -F "$OUT/unsigned.apk" -J "$OUT/gen"

echo "==> 2b/5 assets"
rm -rf "$OUT/astage"
mkdir -p "$OUT/astage/assets"
cp "$PROJ/app/assets/"* "$OUT/astage/assets/"
cd "$OUT/astage"
for f in assets/*; do "$BT/aapt" add -f "$OUT/unsigned.apk" "$f"; done

echo "==> 3/5 dex"
cd "$PROJ"
"$BT/d8" --min-api 24 --lib "$ANDROID_JAR" \
  --output "$OUT/dex" \
  $(find "$OUT/classes" -name '*.class')

echo "==> 4/5 合并（classes.dex 放根目录）"
cd "$OUT"
cp dex/classes.dex .
"$BT/aapt" add -f unsigned.apk classes.dex

echo "==> 5/5 对齐 + 签名"
"$BT/zipalign" -f 4 unsigned.apk aligned.apk
"$BT/apksigner" sign \
  --ks "$KS" --ks-type PKCS12 \
  --ks-pass pass:"$KS_PASS" --key-pass pass:"$KS_PASS" \
  --ks-key-alias "$KS_ALIAS" \
  --out calendar-lock.apk aligned.apk

echo
echo "完成: $OUT/calendar-lock.apk"
unzip -l calendar-lock.apk | grep -E "classes.dex|AndroidManifest"
"$BT/apksigner" verify --print-certs calendar-lock.apk 2>&1 | grep "SHA-256 digest"
echo
echo "提示: assets/ota_update.zip 需另行用 tools/build_ota.py 生成（见 docs/DEPLOY.md）"
