#!/usr/bin/env bash
# ============================================================
# APK 元信息检查：版本号 / 签名指纹 / label / 包名
#
# 用途：装之前先确认装的确实是「熄屏壁纸」正式版，
#       且签名与设备上已有的是同一个（system uid 要求同签名）。
#
# 用法：bash tools/verify_apk_meta.sh [apk路径]
# ============================================================
set -uo pipefail

PROJ="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APK="${1:-$PROJ/build/calendar-lock.apk}"
EXP_SHA="c8a2e9bccf597c2fb6dc66bee293fc13f2fc47ec77bc6b2b0d52c11f51192ab8"
EXP_PKG="com.duokan.calendar"
EXP_VER="1.0.0"
EXP_CODE="10000"

[ -f "$APK" ] || { echo "❌ 找不到 APK: $APK"; exit 1; }

MIREADER_HOME="$(cd "$PROJ/../.." && pwd)"

# 找 aapt / apksigner
AAPT="$(find "$MIREADER_HOME/buildtools" "$PROJ/toolchain/buildtools" \
        -maxdepth 2 -name aapt -type f 2>/dev/null | head -1)"
APKSIGNER="$(find "$MIREADER_HOME/buildtools" "$PROJ/toolchain/buildtools" \
        -maxdepth 2 -name apksigner -type f 2>/dev/null | head -1)"

fail=0
chk() { if [ "$2" = "$3" ]; then echo "  ✅ $1: $2"; else echo "  ❌ $1: 期望 $3，实际 $2"; fail=1; fi; }

echo "=== APK: $APK ==="
echo "  大小: $(stat -f%z "$APK" 2>/dev/null || stat -c%s "$APK") 字节"

# --- 包名 / 版本 / label ---
if [ -n "$AAPT" ]; then
  BADGING="$("$AAPT" dump badging "$APK" 2>/dev/null)"
  PKG="$(echo "$BADGING" | sed -n "s/.*name='\([^']*\)'.*/\1/p" | head -1)"
  VER="$(echo "$BADGING" | sed -n "s/.*versionName='\([^']*\)'.*/\1/p" | head -1)"
  CODE="$(echo "$BADGING" | sed -n "s/.*versionCode='\([^']*\)'.*/\1/p" | head -1)"
  # label 有两个来源：
  #   application: label=''            ← 资源引用型，aapt 常解析为空
  #   launchable-activity: label='熄屏壁纸'  ← 实际显示名
  # 两个都取，取到非空的那个。
  LABEL="$(echo "$BADGING" | sed -n "s/^application: label='\([^']*\)'.*/\1/p" | head -1)"
  if [ -z "$LABEL" ]; then
    LABEL="$(echo "$BADGING" | sed -n "s/^launchable-activity:.*label='\([^']*\)'.*/\1/p" | head -1)"
  fi
  echo "--- 包信息 ---"
  chk "包名"   "$PKG"  "$EXP_PKG"
  chk "版本号" "$VER"  "$EXP_VER"
  chk "版本码" "$CODE" "$EXP_CODE"
  chk "应用名" "$LABEL" "熄屏壁纸"
else
  echo "  ⚠️  找不到 aapt，跳过包信息检查"
fi

# --- 签名指纹 ---
echo "--- 签名 ---"
SHA=""
if [ -n "$APKSIGNER" ]; then
  SHA="$("$APKSIGNER" verify --print-certs "$APK" 2>/dev/null \
        | grep -i "SHA-256 digest:" | head -1 | sed 's/.*digest: //')"
fi
if [ -z "$SHA" ]; then
  # 退路：直接读 META-INF 的证书
  SHA="$(unzip -p "$APK" META-INF/*.RSA 2>/dev/null | openssl pkcs7 -inform DER -print_certs 2>/dev/null \
        | openssl x509 -noout -fingerprint -sha256 2>/dev/null | sed 's/.*= *//; s/://g' | tr 'A-F' 'a-f')"
fi
if [ -n "$SHA" ]; then
  chk "签名指纹" "$(echo "$SHA" | tr 'A-F' 'a-f')" "$(echo "$EXP_SHA" | tr 'A-F' 'a-f')"
  if [ "$SHA" = "$EXP_SHA" ]; then
    echo "  → 与设备上 App 同签名（system uid 可覆盖安装）"
  fi
else
  echo "  ⚠️  读不到签名指纹"
fi

echo
if [ $fail -eq 0 ]; then
  echo "结果：全部通过"
else
  echo "结果：存在问题"
fi
exit $fail
