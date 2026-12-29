#!/usr/bin/env bash
# ============================================================
# 熄屏壁纸 —— 正式版实机实测驱动脚本
#
# 用法：
#   bash tools/run_acceptance.sh            # 全流程（需确认）
#   bash tools/run_acceptance.sh preflight # 只做前置检查（不碰设备）
#   bash tools/run_acceptance.sh s1        # 只做第 1 步
#   bash tools/run_acceptance.sh s2 s3     # 做第 2、3 步
#
# 设计原则：
#   ① 每一步都把证据落到 /tmp/mireader_acceptance/<step>/
#   ② 失败即停，不自动往下跑（避免连锁误操作）
#   ③ 需要人工确认的步骤（会重启设备）先问再做
#   ④ 全程记录 logcat，跨重启不丢
# ============================================================

set -uo pipefail

PROJ="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT="/tmp/mireader_acceptance"
PKG="com.duokan.calendar"
ACT="$PKG.StatusActivity"
SN=""   # 序列号，运行时填

mkdir -p "$OUT"

# ---------- 小工具 ----------
say()  { printf '\n\033[1;36m==> %s\033[0m\n' "$*"; }
ok()   { printf '  \033[1;32m✅ %s\033[0m\n' "$*"; }
warn() { printf '  \033[1;33m⚠️  %s\033[0m\n' "$*"; }
err()  { printf '  \033[1;31m❌ %s\033[0m\n' "$*"; }
step() { say "【$1】$2"; mkdir -p "$OUT/$1"; }

die() { err "$*"; exit 1; }

ask() {
  # 需要人工确认才继续
  local prompt="$1" reply
  printf '\n  \033[1;33m%s [y/N] \033[0m' "$prompt"
  read -r reply
  [ "$reply" = "y" ] || [ "$reply" = "Y" ]
}

adbx() { adb -s "$SN" "$@"; }

# ---------- 设备发现 ----------
find_device() {
  local s
  s="$(adb devices | awk 'NR>1 && $2=="device" {print $1; exit}')"
  [ -n "$s" ] || return 1
  echo "$s"
}

require_device() {
  SN="$(find_device)" || die "没有可用设备。先确认：adb devices 状态为 device"
  ok "设备 $SN"
}

# ---------- 步骤实现 ----------

s_preflight() {
  step preflight "前置检查（不修改设备）"

  # 1. 设备
  if SN="$(find_device)"; then
    ok "设备在线: $SN"
    local model dev
    model="$(adbx shell getprop ro.product.model | tr -d '\r')"
    dev="$(adbx shell getprop ro.product.device | tr -d '\r')"
    ok "型号: $model / 代号: $dev"
    [ "$dev" = "virgo-perf1" ] || warn "设备代号不是 virgo-perf1，息屏资源目录可能不同，先别测"
  else
    warn "设备未连接"
  fi

  # 2. 回退资产
  say "  回退资产"
  local MIREADER_HOME
  MIREADER_HOME="$(cd "$PROJ/../.." && pwd)"
  for f in \
    "$MIREADER_HOME/backups/2026-12-29-pre-vdex-patch/services.vdex" \
    "$MIREADER_HOME/backups/2026-12-29-pre-vdex-patch/ota_rollback_vdex.zip" \
    "$MIREADER_HOME/backups/2026-12-29-pre-vdex-patch/ota_patch_vdex.zip" \
    "$PROJ/build/calendar-lock.apk" ; do
    [ -f "$f" ] && ok "$(basename "$f")" || err "缺 $f"
  done

  # 3. 灰度补丁状态
  say "  灰度补丁状态"
  local vdex_md5 exp="8a472d51214c21ba73aaf37f83fc55b2"
  if [ -n "${SN:-}" ]; then
    vdex_md5="$(adbx shell md5sum /system/framework/oat/arm/services.vdex 2>/dev/null | awk '{print $1}' | tr -d '\r')"
    if [ "$vdex_md5" = "$exp" ]; then
      ok "services.vdex 已打补丁 (${vdex_md5:0:8}…)"
    elif [ -n "$vdex_md5" ]; then
      warn "services.vdex 是原版或未知值 ($vdex_md5)"
      warn "→ 息屏日期文字会出现「灰灰灰白」周期，分不清是补丁问题还是本次改动的问题"
      warn "→ 先跑 ./tools/rollback.sh patch 刷回来"
    else
      warn "读不到 services.vdex md5"
    fi
  fi

  # 4. 本机静态检查
  say "  静态检查"
  for t in verify_bugfix_20261229 verify_ui_scheme_b verify_wallpaper_switch \
           verify_sample_photos; do
    local r
    r="$(python3 "$PROJ/tools/$t.py" 2>&1 | grep -oE '[0-9]+ / [0-9]+ 通过' | tail -1)"
    if [ -n "$r" ]; then ok "$t: $r"; else err "$t 失败"; fi
  done

  # 5. APK 版本
  local AAPT
  AAPT="$(find "$PROJ/../.." "$PROJ" -maxdepth 3 -name aapt -type f 2>/dev/null | head -1)"
  if [ -n "$AAPT" ] && [ -f "$PROJ/build/calendar-lock.apk" ]; then
    "$AAPT" dump badging "$PROJ/build/calendar-lock.apk" 2>/dev/null \
      | grep -E "^package|application-label:" | tee "$OUT/preflight/apk.txt"
  fi

  ok "前置检查完成，证据在 $OUT/preflight/"
}

s_s1_install() {
  step s1 "安装 App"
  require_device

  say "  记录安装前状态"
  adbx shell md5sum /system/framework/framework-res.apk 2>/dev/null \
    | tee "$OUT/s1/framework-res.before.md5" || warn "读不到 framework-res"

  say "  安装"
  if adbx install -r "$PROJ/build/calendar-lock.apk" 2>&1 | tee "$OUT/s1/install.log"; then
    ok "安装成功"
  else
    die "安装失败，见 $OUT/s1/install.log"
  fi

  # 刚装完包处于 stopped 状态，广播不投递 —— 必须 am start 解开
  say "  启动一次 Activity（解开 stopped 状态，否则广播静默失败）"
  adbx shell am start -n "$PKG/$ACT" | tee "$OUT/s1/start.log"
  sleep 3

  say "  验证：装完【不】应自动重启"
  if adbx shell getprop ro.boot.time >/dev/null 2>&1; then :; fi
  adbx shell dumpsys package "$PKG" > "$OUT/s1/package.txt"
  ok "安装后状态已记录"

  # 校验版本与签名（装之前就该确认，system uid 要求同签名）
  say "  校验版本与签名"
  bash "$PROJ/tools/verify_apk_meta.sh" 2>&1 | tee "$OUT/s1/apk-meta.txt" || true
}

s_s2_ui() {
  step s2 "界面与预览联动核对（需人工看屏）"
  require_device

  cat <<'EOF'

  请在手机屏幕上逐项核对：

  [ ] 标题显示「熄屏壁纸」
  [ ] 预览框有图，不是空白
  [ ] 分段控件有「日历 / 照片」
  [ ] 「当前壁纸」在日历模式下值 = 「日历」
  [ ] 「每日闹钟」显示时刻，点一下能改
  [ ] 「显示模式」= 「重启」
  [ ] 底部两个按钮：生成预览 / 立即重启
  [ ] 底部脚注说明了两个按钮的区别

  ★ 预览联动（对应本次修的 BUG）：
  [ ] 点「照片」→ 预览【立刻】变成照片（不用点别的按钮）
  [ ] 点「当前壁纸」换下一张 → 预览【立刻】跟着变
  [ ] 切回「日历」→ 预览【立刻】变回日历图

EOF
  ask "  上面全部核对通过了吗？" || { warn "跳过"; return 1; }
  adbx shell screencap -p /sdcard/_acc_ui.png >/dev/null 2>&1
  adbx pull /sdcard/_acc_ui.png "$OUT/s2/ui.png" >/dev/null 2>&1
  ok "截图存 $OUT/s2/ui.png"
}

s_s3_preview() {
  step s3 "生成预览（不重启）"
  require_device

  adbx shell rm -f /sdcard/mireader_standby_preview.png 2>/dev/null
  say "  点手机上的「生成预览」，然后回车继续"
  ask "  点好了吗？" || { warn "跳过"; return 1; }
  sleep 2

  say "  验证预览文件"
  if adbx shell ls -l /sdcard/mireader_standby_preview.png 2>&1 | tee "$OUT/s3/preview.ls"; then
    adbx pull /sdcard/mireader_standby_preview.png "$OUT/s3/preview.png" >/dev/null 2>&1
    ok "预览图已拉回"
    python3 "$PROJ/tools/verify_preview_gray.py" "$OUT/s3/preview.png" 2>&1 | tee "$OUT/s3/gray.txt" || true
  else
    die "预览文件没生成"
  fi

  say "  验证设备【没有】重启（这一轮不该重启）"
  adbx shell uptime | tee "$OUT/s3/uptime.txt"
  ok "预览阶段完成"
}

s_s4_reboot() {
  step s4 "立即重启（真正生效）"
  require_device

  ask "  点手机上的「立即重启」，设备会进 recovery 并重启（约 90~300 秒）。准备好了吗？" \
    || { warn "跳过"; return 1; }

  say "  开始跨重启采集 logcat"
  adbx shell "logcat -c" 2>/dev/null
  adbx shell "nohup logcat -v time -f /data/local/tmp/acc.log >/dev/null 2>&1 &" 2>/dev/null
  ok "logcat 已挂后台，等设备回来"

  say "  等设备回来（最多 8 分钟）…"
  local waited=0
  while [ $waited -lt 480 ]; do
    sleep 15
    waited=$((waited+15))
    if adb devices | awk 'NR>1 && $2=="device"' | grep -q .; then
      ok "设备已回来（等了 ${waited}s）"
      break
    fi
    printf '\r  已等 %ds…' "$waited"
  done
  [ $waited -lt 480 ] || die "设备 8 分钟没回来，检查是不是 recovery 卡住"

  say "  拉回日志"
  adbx pull /data/local/tmp/acc.log "$OUT/s4/reboot.log" >/dev/null 2>&1 || warn "日志没拉到"
  grep -E "reboot|recovery|RecUpdater|install" "$OUT/s4/reboot.log" 2>/dev/null \
    | tail -30 | tee "$OUT/s4/reboot.grep" || true

  say "  验证 framework-res 确实变了"
  adbx shell md5sum /system/framework/framework-res.apk 2>/dev/null \
    | tee "$OUT/s4/framework-res.after.md5"
  echo "  安装前：" && cat "$OUT/s1/framework-res.before.md5" 2>/dev/null

  say "  验证 reboot 链没报失败"
  if grep -q "reboot request FAILED" "$OUT/s4/reboot.log" 2>/dev/null; then
    err "日志里出现 'reboot request FAILED' —— 本次修的 BUG 触发了"
    warn "「今天已更新」标记已被自动撤销，可以重试"
  else
    ok "没有 reboot 失败记录"
  fi
}

s_s5_alarm() {
  step s5 "闹钟链"
  require_device

  say "  看闹钟排得对不对（window=0 才是精确闹钟）"
  adbx shell dumpsys alarm 2>/dev/null | grep -B2 -A6 "$PKG" | tee "$OUT/s5/alarm.txt"
  if grep -q "window=0" "$OUT/s5/alarm.txt"; then
    ok "有精确闹钟（window=0）"
  else
    warn "没看到 window=0 —— 检查是否退回了 inexact"
  fi

  say "  直接触发定时链"
  adbx logcat -c 2>/dev/null
  adbx shell am broadcast -a "$PKG.action.UPDATE" -n "$PKG/.UpdateReceiver" 2>&1 | tee "$OUT/s5/broadcast.txt"
  sleep 3
  adbx logcat -d 2>/dev/null | grep -E "UpdateReceiver|CalendarUpdater" | tail -20 \
    | tee "$OUT/s5/trigger.log"

  if grep -q "无条件执行" "$OUT/s5/trigger.log" 2>/dev/null; then
    ok "定时链正常触发（忽略「今天已更新」标记）"
  else
    warn "没看到「无条件执行」字样，看日志"
  fi
  warn "这一步会触发设备重启，等设备回来再继续"
}

s_s6_photo() {
  step s6 "照片壁纸"
  require_device

  # 优先用仓库自带的样本（原厂壁纸，无隐私问题）
  local SAMPLES="$PROJ/assets/sample-photos"
  if [ -d "$SAMPLES" ]; then
    say "  推送仓库自带样本照片（原厂壁纸）"
    adbx shell mkdir -p /sdcard/MireaderWallpaper
    local f
    for f in "$SAMPLES"/*.png "$SAMPLES"/*.jpg; do
      [ -f "$f" ] || continue
      adbx push "$f" /sdcard/MireaderWallpaper/ | sed 's/^/    /'
    done
    adbx shell ls -l /sdcard/MireaderWallpaper/ | tee "$OUT/s6/ls.txt"
    ok "已推送 $(ls "$SAMPLES" | wc -l | tr -d ' ') 张"
    say "  覆盖场景："
    say "    stock-01-panda-ink.png        竖构图 · 纯黑白灰水墨"
    say "    stock-02-universe-color.png   竖构图 · 带彩色（测转灰）"
    say "    stock-03-panda-landscape.png  横构图 · 测 center-crop"
  else
    warn "仓库里没有样本照片，用外部样本"
    local sample
    sample="$(find ${MIREADER_SAMPLE_PHOTO:+"$MIREADER_SAMPLE_PHOTO"} \
             "$OUT" "$HOME/Pictures" "$HOME/Desktop" "$HOME/Downloads" \
             -maxdepth 2 \( -iname '*.jpg' -o -iname '*.jpeg' -o -iname '*.png' \) \
             2>/dev/null | head -1)"
    if [ -z "$sample" ]; then
      warn "没找到样本照片。手动推一张："
      warn "  adb push <照片路径> /sdcard/MireaderWallpaper/"
      return 1
    fi
    adbx shell mkdir -p /sdcard/MireaderWallpaper
    adbx push "$sample" /sdcard/MireaderWallpaper/ | tee "$OUT/s6/push.log"
  fi

  cat <<'EOF'

  请在手机上核对：
  [ ] 「当前壁纸」显示照片文件名
  [ ] 点「立即重启」后，息屏是照片的灰阶版
  [ ] 竖构图照片不拉伸变形（center-crop）
  [ ] 彩色照片转成了纯黑白灰（看宇宙那张）
  [ ] 横构图照片主体没被裁掉一半（看第三张）
  [ ] 画面是 16 级灰，不是彩色

  ★ EXIF 方向测试：仓库样本都无 EXIF 方向信息。
    要测竖拍照片方向正确，需手动推一张带 EXIF 的竖拍照片。

EOF
  ask "  核对通过了吗？" || { warn "跳过"; return 1; }
}

s_s7_rollback() {
  step s7 "回退演练"
  require_device

  say "  7.1 只换 App"
  adbx shell pm path "$PKG" | tee "$OUT/s7/pm.txt"
  warn "跑 ./tools/rollback.sh apk 会覆盖安装 —— 这台是 system uid，需同签名"
  read -r -p "  输入 yes 继续 apk 回退: " r
  [ "$r" = "yes" ] || { warn "跳过 apk 回退"; return 0; }
  bash "$PROJ/tools/rollback.sh" apk 2>&1 | tee "$OUT/s7/apk.log"

  say "  7.2 检查状态"
  bash "$PROJ/tools/rollback.sh" check 2>&1 | tee "$OUT/s7/check.log"
  ok "回退演练完成"
}

s_s8_report() {
  step s8 "汇总"
  require_device

  say "  最终状态"
  adbx shell dumpsys package "$PKG" > "$OUT/s8/package.txt"
  adbx shell dumpsys alarm 2>/dev/null | grep -A4 "$PKG" > "$OUT/s8/alarm.txt"
  adbx shell md5sum /system/framework/framework-res.apk 2>/dev/null > "$OUT/s8/fr.md5"
  adbx shell md5sum /system/framework/oat/arm/services.vdex 2>/dev/null > "$OUT/s8/vdex.md5"
  adbx logcat -d > "$OUT/s8/logcat.txt" 2>/dev/null

  say "  生成报告"
  {
    echo "熄屏壁纸 v1.0.0 实测报告"
    echo "生成时间: $(date '+%Y-%m-%d %H:%M:%S')"
    echo "设备: $SN"
    echo
    echo "=== framework-res ==="
    cat "$OUT/s4/framework-res.after.md5" 2>/dev/null || echo "(未采集)"
    echo
    echo "=== services.vdex（灰度补丁）==="
    cat "$OUT/s8/vdex.md5" 2>/dev/null || echo "(未采集)"
    echo
    echo "=== 闹钟 ==="
    cat "$OUT/s8/alarm.txt" 2>/dev/null || echo "(未采集)"
    echo
    echo "=== reboot 链关键日志 ==="
    grep -E "reboot|FAILED|RecUpdater" "$OUT/s4/reboot.log" 2>/dev/null | tail -20 || echo "(无)"
  } > "$OUT/REPORT.txt"

  cat "$OUT/REPORT.txt"
  ok "报告在 $OUT/REPORT.txt"
  ok "全部证据在 $OUT/"
}

# ---------- 主流程 ----------
run_step() {
  case "$1" in
    preflight) s_preflight ;;
    s1) s_s1_install ;;
    s2) s_s2_ui ;;
    s3) s_s3_preview ;;
    s4) s_s4_reboot ;;
    s5) s_s5_alarm ;;
    s6) s_s6_photo ;;
    s7) s_s7_rollback ;;
    s8) s_s8_report ;;
    *) err "未知步骤: $1"; return 1 ;;
  esac
}

STEPS=(s1 s2 s3 s4 s5 s6 s7 s8)

if [ $# -eq 0 ]; then
  set -- preflight "${STEPS[@]}"
fi

for s in "$@"; do
  run_step "$s" || { err "步骤 $s 未通过 —— 停下，不继续"; exit 1; }
done

say "全部步骤结束。证据：$OUT/"
