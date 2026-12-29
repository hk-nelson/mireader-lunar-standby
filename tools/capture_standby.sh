#!/usr/bin/env bash
# 抓取真实息屏画面（screenrecord → ffmpeg 抽帧）
#
# 用法: capture_standby.sh <输出目录前缀> [熄屏前等待秒]
#
# 原理：
#   e-ink 熄屏后 screencap 只能拿到全黑 framebuffer；
#   screenrecord 走 SurfaceFlinger 合成器，能抓到真实息屏画面。
#   必须在录制有效区间内完成熄屏，所以先唤醒→稍等→再熄屏。
set -uo pipefail

PREFIX="${1:?用法: capture_standby.sh <输出前缀> [等待秒]}"
WAIT="${2:-4}"
SER="${MIREADER_SER:-CHANGE_ME_ADB_SERIAL}"
ADB=(adb -s "$SER")
OUTDIR="$(dirname "$PREFIX")"
mkdir -p "$OUTDIR"

REMOTE="/data/local/tmp/$(basename "$PREFIX").mp4"

echo "==> 唤醒并清屏"
"${ADB[@]}" shell "input keyevent KEYCODE_WAKEUP" >/dev/null 2>&1
sleep 2
"${ADB[@]}" shell "rm -f $REMOTE"

echo "==> 开始录制 (20s)"
"${ADB[@]}" shell "screenrecord --time-limit 20 --size 1404x1872 --bit-rate 10000000 $REMOTE" &
REC_PID=$!

sleep 4
echo "==> 熄屏"
# ★ 用 keyevent 26（KEYCODE_POWER 的数字码），不用 KEYCODE_POWER 名字。
#   2026-12-27 实测：这台设备上 KEYCODE_POWER 按了没反应
#   （dumpsys power 的 mWakefulness 仍是 Awake），26 才真的熄屏。
#   熄屏没生效 → e-ink 不刷新 → screenrecord 录不到新帧
#   → 抽出来全是熄屏前的亮屏帧（mean≈235）。
"${ADB[@]}" shell "input keyevent 26" >/dev/null 2>&1
sleep 3
"${ADB[@]}" shell "dumpsys power" 2>&1 | tr -d '\r' | grep mWakefulness= || true

# ★ 检查熄屏是否真的生效。没生效的话后面抽出来的全是亮屏帧，白跑一趟。
WL=$("${ADB[@]}" shell "dumpsys power" 2>&1 | tr -d '\r' | grep -o 'mWakefulness=[A-Za-z]*' | head -1)
if [ "$WL" != "mWakefulness=Asleep" ]; then
  echo "!! 警告：熄屏未生效（${WL}），抽出来的会是亮屏帧"
fi

wait $REC_PID 2>/dev/null || true

echo "==> 拉取并抽帧"
"${ADB[@]}" pull "$REMOTE" "${PREFIX}.mp4" >/dev/null 2>&1
rm -rf "${PREFIX}_f"; mkdir -p "${PREFIX}_f"
ffmpeg -v error -i "${PREFIX}.mp4" -vf "fps=2" "${PREFIX}_f/f%03d.png" 2>/dev/null
echo "帧数: $(ls "${PREFIX}_f" | wc -l | tr -d ' ')  →  ${PREFIX}_f/"
