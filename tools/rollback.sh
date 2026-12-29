#!/bin/bash
# 正式版 v1.0.0 —— 一键回退脚本（2026-12-29）
#
# 用途：路线丙研究过程中一旦正式版出问题，立刻回到 v1.0.0 已知良好状态。
#
# 分层回退（从轻到重，逐级加重）：
#   1) apk    仅回退设备端 App（保留 vdex 灰度补丁）
#   2) state  清空 App 状态（壁纸种类开关等）回到默认值
#   3) full   完整回退：App + services.vdex 原版（回到未打补丁的出厂态）
#
# ★ 重要：full 会覆盖 vdex 灰度补丁（那个补丁让 4 张壁纸都走灰色分支）。
#   只有在确认灰度补丁本身是问题源头时才用 full。
#   日常研究出错用 apk 或 state 就够。
#
# 用法：
#   ./rollback.sh apk                 # 只换 App
#   ./rollback.sh state               # 只清状态
#   ./rollback.sh full                # 完整回退（含 vdex）
#   ./rollback.sh check               # 只看当前状态，不动任何东西
#
# 环境变量：
#   MIREADER_SER   adb 设备序列号（不设则自动取第一台设备）

set -uo pipefail

PROJ="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
MIREADER_HOME="${MIREADER_HOME:-$PROJ/../..}"

# 正式版 v1.0.0 锚点
V_TAG="v1.0.0"
V_APK="${MIREADER_HOME}/backups/2026-12-29-v1.0.0-baseline/calendar-lock-v1.0.0.apk"

# 原始 services.vdex 备份（回退 full 时用）
ORIG_VDEX="${MIREADER_HOME}/backups/2026-12-29-pre-vdex-patch/services.vdex"

# 回退用 OTA（原始 vdex）
ROLLBACK_OTA="${MIREADER_HOME}/backups/2026-12-29-pre-vdex-patch/ota_rollback_vdex.zip"

PKG="com.duokan.calendar"

say()  { echo "$@"; }
warn() { echo "!!! $*" >&2; }
die()  { warn "$*"; exit 1; }

find_serial() {
  if [ -n "${MIREADER_SER:-}" ]; then
    echo "$MIREADER_SER"
    return
  fi
  local s
  s="$(adb devices | awk 'NR>1 && $2=="device" {print $1; exit}')"
  [ -n "$s" ] || return 1
  echo "$s"
}

adb_do() {
  local serial="$1"; shift
  adb -s "$serial" "$@"
}

show_state() {
  say "=== 设备状态 ==="
  local serial
  if ! serial="$(find_serial)"; then
    warn "没有可用设备（adb devices 无 device 状态）"
    say "  → 设备可能未插线或未授权"
    return 1
  fi
  say "  设备: $serial"
  say "  系统: $(adb_do "$serial" shell getprop ro.build.incremental 2>/dev/null | tr -d '\r')"

  # App 版本
  local ver
  ver="$(adb_do "$serial" shell dumpsys package "$PKG" 2>/dev/null \
         | grep -m1 versionName | tr -d '\r')"
  say "  App : ${ver:-未安装}"

  # 壁纸种类开关
  local wall
  wall="$(adb_do "$serial" shell "run-as $PKG cat /data/data/$PKG/shared_prefs/calendar_state.xml 2>/dev/null | grep wallpaper_type" 2>/dev/null | tr -d '\r')"
  if [ -z "$wall" ]; then
    say "  壁纸: （读不到，默认=日历）"
  else
    say "  壁纸: $wall"
  fi

  # vdex 补丁状态
  say ""
  say "=== 备份文件 ==="
  [ -f "$V_APK" ] && say "  v1.0.0 APK : $V_APK" || warn "  找不到 v1.0.0 APK"
  [ -f "$ORIG_VDEX" ] && say "  原始 vdex  : $ORIG_VDEX" || warn "  找不到原始 vdex"
  [ -f "$ROLLBACK_OTA" ] && say "  回退 OTA  : $ROLLBACK_OTA" || warn "  找不到回退 OTA"
  return 0
}

do_apk() {
  [ -f "$V_APK" ] || die "找不到 v1.0.0 APK：$V_APK"
  local serial
  serial="$(find_serial)" || die "没有可用设备"
  say "==> 回退 App 到 v1.0.0"
  adb_do "$serial" install -r -d "$V_APK" || die "安装失败"
  say "    完成。"
}

do_state() {
  local serial
  serial="$(find_serial)" || die "没有可用设备"
  say "==> 清空 App 状态（壁纸种类回到默认=日历）"
  adb_do "$serial" shell "pm clear $PKG" || die "清理失败"
  say "    完成。重新打开 App 会重新排每日闹钟。"
}

do_full() {
  local serial
  serial="$(find_serial)" || die "没有可用设备"
  say "==> 完整回退（App + services.vdex 原版）"
  warn "这会覆盖 services.vdex 灰度补丁（4 张壁纸全灰的修复）"
  read -r -p "    确认继续？输入 yes： " ans
  [ "$ans" = "yes" ] || die "已取消"
  [ -f "$ROLLBACK_OTA" ] || die "找不到回退 OTA：$ROLLBACK_OTA"
  say "    用 recovery sideload 刷回原版 vdex…"
  bash "${MIREADER_HOME}/scripts/recovery_run.sh" "$ROLLBACK_OTA" 300 \
    || die "recovery 刷入失败"
  say "    vdex 已回退。再装一次 App："
  do_apk
}

case "${1:-check}" in
  apk)   do_apk ;;
  state) do_state ;;
  full)  do_full ;;
  check) show_state ;;
  *)     say "用法: $0 {apk|state|full|check}"; exit 1 ;;
esac
