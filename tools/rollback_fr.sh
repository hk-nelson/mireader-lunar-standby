#!/usr/bin/env bash
# 小米多看 Pro：把 framework-res.apk 回退到指定版本（recovery 安装，设备重启）
#
# ★ 与设备端 App 完全解耦：签名、打包、recovery 触发都在电脑端完成。
#   即使设备上的 App 被卸载/损坏，这条链依然可用。
#
# 用法:
#   rollback_fr.sh <要安装的 framework-res.apk>
#   rollback_fr.sh                 # 默认回退到「今天可用状态」（含我们的 photo5..8）
set -uo pipefail

BASE="${MIREADER_HOME:-$HOME/.hermes/mireader}"
BT="$BASE/buildtools"
SIGN="$BASE/signing"
BUILDPKG="${MIREADER_BUILDPKG:-$HOME/.hermes/scripts/mireader/build_replace_fr2.py}"
REC="${MIREADER_RECOVERY:-$HOME/.hermes/scripts/recovery_run.sh}"
SER="${MIREADER_SER:-$(adb devices | awk '$2=="device"{print $1; exit}')}"

# 默认：2026-12-27 刷机前的可用状态（photo5..8 = 我们的日历图）
DEFAULT_FR="$BASE/backups/2026-12-27-pre_topbg/framework-res.current.apk"
FR="${1:-$DEFAULT_FR}"

say() { echo "[$(date +%H:%M:%S)] $*"; }

[ -f "$FR" ] || { say "!! 找不到 $FR"; exit 1; }
say "=== 回退 framework-res ==="
say "目标文件: $FR"
say "源 md5  : $(md5 -q "$FR")"

WORK="$BASE/work/rollback"
mkdir -p "$WORK"

say "1/4 platform 签名 ..."
"$BT/apksigner" sign --ks "$SIGN/platform.p12" --ks-type PKCS12 \
  --ks-pass pass:android --key-pass pass:android \
  --v2-signing-enabled true --out "$WORK/fr_rollback_signed.apk" "$FR" || {
  say "!! 签名失败"; exit 1; }

say "2/4 打包 recovery 安装包 ..."
python3 "$BUILDPKG" "$WORK/fr_rollback_signed.apk" "$WORK/install_rollback.zip" || {
  say "!! 打包失败"; exit 1; }

say "3/4 进 recovery 安装（设备会重启）..."
bash "$REC" "$WORK/install_rollback.zip" 360 || { say "!! recovery 执行异常"; exit 1; }

say "4/4 校验 ..."
sleep 8
WANT=$(md5 -q "$WORK/fr_rollback_signed.apk")
GOT=$(adb -s "$SER" shell "md5sum /system/framework/framework-res.apk 2>/dev/null" | tr -d '\r' | awk '{print $1}')
echo "期望=$WANT"
echo "实际=${GOT:-无}"
if [ "$GOT" = "$WANT" ]; then
  say "✅ 回退成功"
else
  say "!! 校验失败"
  exit 1
fi
say "=== 完成 ==="
