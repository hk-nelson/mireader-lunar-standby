#!/usr/bin/env bash
# 下载构建所需工具链。
#
#   toolchain/buildtools/   aapt, aapt2, d8, zipalign, apksigner, ...
#   toolchain/android.jar   android-27 的 framework 桩（编译期 API）
#
# 用法: bash tools/fetch_toolchain.sh
set -euo pipefail

PROJ="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TC="$PROJ/toolchain"
BT="$TC/buildtools"

mkdir -p "$BT"

# ---------------------------------------------------------------- buildtools
# Android SDK build-tools（Linux 版，含 d8/zipalign/apksigner）
BT_VER="${MIREADER_BT_VER:-30.0.3}"
BT_URL="https://dl.google.com/android/repository/build-tools_r${BT_VER}-linux.zip"

if [ ! -x "$BT/aapt" ]; then
  echo "==> 下载 build-tools ${BT_VER} ..."
  TMP=$(mktemp -d)
  curl -fL "$BT_URL" -o "$TMP/bt.zip"
  unzip -q "$TMP/bt.zip" -d "$TMP/bt"
  # 解压出来是 android-<ver>/ 目录
  SRC=$(find "$TMP/bt" -maxdepth 1 -type d -name "android-*" | head -1)
  [ -n "$SRC" ] || { echo "!! 解压结构异常"; exit 1; }
  cp -R "$SRC/." "$BT/"
  chmod +x "$BT"/* 2>/dev/null || true
  rm -rf "$TMP"
fi
echo "✓ buildtools: $(ls "$BT" | wc -l | tr -d ' ') 个文件"

# ---------------------------------------------------------------- android.jar
AJ="$TC/android.jar"
if [ ! -f "$AJ" ]; then
  echo "==> 下载 android-27 android.jar ..."
  TMP=$(mktemp -d)
  # 用 platform-27 的 android.jar（Google 官方发布物）
  curl -fL "https://dl.google.com/android/repository/platform-27_r03.zip" -o "$TMP/plat.zip"
  unzip -q "$TMP/plat.zip" -d "$TMP/plat"
  find "$TMP/plat" -name "android.jar" | head -1 | while read j; do
    cp "$j" "$AJ"
  done
  rm -rf "$TMP"
fi
[ -f "$AJ" ] || { echo "!! android.jar 下载失败"; exit 1; }
echo "✓ android.jar: $(stat -f%z "$AJ" 2>/dev/null || stat -c%s "$AJ") bytes"

echo
echo "完成。接下来:"
echo "  1) 准备 platform 签名密钥（见 docs/SIGNING.md）"
echo "  2) ./build.sh <platform.p12>"
