#!/bin/bash
# 正式版 v1.0.0 —— 一键回退脚本（2026-12-29）
#
# 用途：路线丙研究过程中一旦正式版出问题，立刻回到 v1.0.0 已知良好状态。
#
# 分层回退（从轻到重，逐级加重）：
#   1) apk    仅回退设备端 App（保留 vdex 灰度补丁）
#   2) state  清空 App 状态（壁纸种类开关等）回到默认值
#   3) full   完整回退：App + services.vdex 原版（回到未打补丁的出厂态）
#   4) patch  重刷灰度补丁：services.vdex 补丁版（full 之后的反向操作）
#
# ★★★ full 会【抹掉】vdex 灰度补丁 ★★★
#   灰度补丁 = 单字节 dex 补丁，让息屏日期文字 4 张壁纸全走灰色分支
#   （修掉「灰灰灰白」周期问题）。
#   一旦 full，息屏日期文字会重新出现「第 4 次纯白」的周期性亮暗。
#   → 日常研究出错用 apk 或 state 就够，别用 full。
#   → 真的用了 full 之后，用 patch 刷回来。
#
# 用法：
#   ./rollback.sh check               # 只看当前状态，不动任何东西
#   ./rollback.sh apk                 # 只换 App
#   ./rollback.sh state               # 只清状态
#   ./rollback.sh full                # 完整回退（含 vdex 原版）
#   ./rollback.sh patch               # 重刷灰度补丁
#
# 环境变量：
#   MIREADER_SER   adb 设备序列号（不设则自动取第一台 device 状态设备）
#   MIREADER_HOME  mireader 根目录（默认：发布仓上两级）

set -uo pipefail

PROJ="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

# MIREADER_HOME = 存放 backups/ 的那层目录（~/.hermes/mireader）
# 发布仓路径结构：  ~/.hermes/mireader/publish/<repo>/tools/  →  上三级才是 mireader
# 但发布仓也可能被 clone 到别处 → 自动向上探测，找带 backups/ 的祖先目录。
detect_mireader_home() {
  local d="$PROJ"
  for _ in 1 2 3 4 5; do
    d="$(dirname "$d")"
    if [ -d "$d/backups" ] || [ -d "$d/signing" ]; then
      echo "$d"; return 0
    fi
  done
  echo "$PROJ/../.."   # 兜底
}

if [ -n "${MIREADER_HOME:-}" ]; then
  MIREADER_HOME="$(cd "$MIREADER_HOME" 2>/dev/null && pwd || echo "$MIREADER_HOME")"
else
  MIREADER_HOME="$(detect_mireader_home)"
fi

# ---- 正式版 v1.0.0 锚点 ----
V_TAG="v1.0.0"
# ★ 2026-12-29 修 BUG：回退目标原来固定指向
#   backups/2026-12-29-v1.0.0-baseline/calendar-lock-v1.0.0.apk
#   那个是【旧基线】，不含后来修的一批 BUG（预览不刷新、
#   EXIF 方向缺失、装 APK 触发自动重启、reboot 失败误判成功等）。
#   一旦用它回退，等于把已修的 BUG 又装回设备。
#
#   现在改成：优先用【当前正式版构建产物】（仓库 build/ 目录，
#   即最新已验证的代码）；找不到才退回旧基线。
V_APK_BASELINE="${MIREADER_HOME}/backups/2026-12-29-v1.0.0-baseline/calendar-lock-v1.0.0.apk"
V_APK_CURRENT="${PROJ}/../build/calendar-lock.apk"
if [ -f "$V_APK_CURRENT" ]; then
  V_APK="$V_APK_CURRENT"
  V_APK_WHICH="当前正式版构建产物"
else
  V_APK="$V_APK_BASELINE"
  V_APK_WHICH="旧基线（不含后续 BUG 修复，仅作兜底）"
fi

# ---- services.vdex 灰度补丁相关 ----
BACKUP_DIR="${MIREADER_HOME}/backups/2026-12-29-pre-vdex-patch"
ORIG_VDEX="${BACKUP_DIR}/services.vdex"          # 原版
ROLLBACK_OTA="${BACKUP_DIR}/ota_rollback_vdex.zip" # 回退包（原版）
PATCH_OTA="${BACKUP_DIR}/ota_patch_vdex.zip"      # 补丁包

# 已刷入设备的补丁版 vdex 的 MD5（用于 check 判断当前状态）
PATCHED_VDEX_MD5="8a472d51214c21ba73aaf37f83fc55b2"
ORIG_VDEX_MD5="88c77c4ecf0c164fc342acd58b425e25"

# recovery 执行脚本：优先用发布仓同目录那份（序列号参数化）
RECOVERY_RUN="${PROJ}/recovery_run.sh"
if [ ! -f "$RECOVERY_RUN" ]; then
  # 兜底：本机脚本目录 / skill 目录
  for cand in \
      "${MIREADER_HOME}/publish/mireader-lunar-standby/tools/recovery_run.sh" \
      "$HOME/.hermes/scripts/recovery_run.sh" \
      "$HOME/.hermes/skills/tech-support/ereader-customization/scripts/recovery_run.sh"; do
    [ -f "$cand" ] && { RECOVERY_RUN="$cand"; break; }
  done
fi

PKG="com.duokan.calendar"
TARGET_VDEX="/system/framework/oat/arm/services.vdex"

say()  { echo "$@"; }
warn() { echo "!!! $*" >&2; }
die()  { warn "$*"; exit 1; }

find_serial() {
  # 环境变量优先，但【必须验证该设备真的在线且已授权】
  # 否则会对不存在的设备发命令，错误信息会误导排查方向。
  if [ -n "${MIREADER_SER:-}" ]; then
    local st
    st="$(adb -s "$MIREADER_SER" get-state 2>/dev/null | tr -d '\r')"
    if [ "$st" = "device" ]; then
      echo "$MIREADER_SER"
      return 0
    fi
    warn "MIREADER_SER=$MIREADER_SER 当前状态为 '${st:-未连接}'，不可用"
    if [ "$st" = "unauthorized" ]; then
      warn "  → 设备上需要确认「始终允许这台电脑进行调试」"
    fi
    warn "  → 继续尝试自动寻找其它设备…"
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

# 设备上 services.vdex 的 md5（读不到返回空）
device_vdex_md5() {
  local serial="$1"
  adb_do "$serial" shell md5sum "$TARGET_VDEX" 2>/dev/null \
    | awk '{print $1}' | tr -d '\r'
}

# ---- 明确告诉用户这次操作会动什么 ----
print_impact_full() {
  warn ""
  warn "════════════════════════════════════════════════════"
  warn " 本次操作会做以下【不可逆】改动："
  warn ""
  warn "   1. services.vdex 换回【原版】"
  warn "      → 灰度补丁被抹掉（息屏日期文字会重新出现「灰灰灰白」周期）"
  warn "      → 之后可用 ./rollback.sh patch 刷回来"
  warn "   2. 设备会重启进 recovery 并自动重启回 Android（约 90~300 秒）"
  warn "   3. App 重装为 v1.0.0"
  warn ""
  warn " ★ 日常研究出错请用 apk / state，【不要】用 full"
  warn "════════════════════════════════════════════════════"
  warn ""
}

print_impact_patch() {
  warn ""
  warn " 本次操作会："
  warn "   1. services.vdex 刷成【灰度补丁版】"
  warn "   2. 设备重启进 recovery 并自动重启回 Android（约 90~300 秒）"
  warn ""
}

confirm_yes() {
  local prompt="$1" ans
  read -r -p "$prompt" ans
  [ "$ans" = "yes" ]
}

show_state() {
  say "=== 设备状态 ==="
  local serial
  if ! serial="$(find_serial)"; then
    warn "没有可用设备（adb devices 无 device 状态）"
    say "  → 设备可能未插线或未授权"
    echo
    show_backups
    return 1
  fi
  say "  设备: $serial"
  # ★ 2026-12-29 修正：原来用 ro.build.incremental（这台机器上取不到），
  #   改用 ro.build.display.id（实测有值：OPM1.171019.026.20220615-182206）。
  #   两个都试，取第一个非空的。
  local sysid
  sysid="$(adb_do "$serial" shell "getprop ro.build.display.id" 2>/dev/null | tr -d '\r\n')"
  if [ -z "$sysid" ]; then
    sysid="$(adb_do "$serial" shell "getprop ro.build.incremental" 2>/dev/null | tr -d '\r\n')"
  fi
  say "  系统: ${sysid:-未知}"

  local ver
  ver="$(adb_do "$serial" shell dumpsys package "$PKG" 2>/dev/null \
         | grep -m1 versionName | tr -d '\r')"
  say "  App : ${ver:-未安装}"

  # App 状态（模式 / 壁纸种类）
  #
  # ★ 2026-12-29 修正：原来用 run-as 读 shared_prefs，
  #   但本 App 跑在 android.uid.system —— run-as 直接报
  #   "package not an application"，永远读不到。
  #   改走 App 自己的查询广播（SetTimeReceiver），
  #   从 logcat 里取一行状态输出。
  local wall mode=""
  # ★ 先清 logcat 缓冲再发查询广播，
  #   否则 grep -m1 会抓到上一轮的旧输出（实测踩过）。
  adb_do "$serial" shell "logcat -c" >/dev/null 2>&1
  adb_do "$serial" shell "am broadcast -a com.duokan.calendar.action.SET_TIME -n com.duokan.calendar/.SetTimeReceiver" >/dev/null 2>&1
  sleep 2
  wall="$(adb_do "$serial" shell "logcat -d -s SetTimeReceiver:I 2>/dev/null | grep -m1 'current settings'" 2>/dev/null | tr -d '\r')"
  if [ -n "$wall" ]; then
    mode="$(printf '%s' "$wall" | sed -n 's/.*mode=\([a-z]*\).*/\1/p')"
    local wtype
    wtype="$(printf '%s' "$wall" | sed -n 's/.*wallpaper=\([a-z]*\).*/\1/p')"
    say "  模式: ${mode:-未知}（$([ "$mode" = noreboot ] && echo 免重启 || echo 重启)）"
    if [ "$wtype" = photo ]; then
      local pidx
      pidx="$(printf '%s' "$wall" | sed -n 's/.*photo=\([0-9]*\).*/\1/p')"
      say "  壁纸: 照片（第 ${pidx:-?} 张）"
    else
      say "  壁纸: 日历"
    fi
  else
    say "  模式: （读不到）"
    say "  壁纸: （读不到）"
  fi

  # services.vdex 补丁状态
  say ""
  say "=== services.vdex 灰度补丁状态 ==="
  local md5 cur
  md5="$(device_vdex_md5 "$serial")"
  if [ -z "$md5" ]; then
    say "  读不到设备 md5（设备未插线？或无权限）"
  elif [ "$md5" = "$PATCHED_VDEX_MD5" ]; then
    cur="✅ 已打补丁（4 张壁纸全灰）"
    say "  $cur"
    say "  md5: $md5"
  elif [ "$md5" = "$ORIG_VDEX_MD5" ]; then
    cur="⚠️  原版（无补丁 → 息屏日期文字有「灰灰灰白」周期）"
    say "  $cur"
    say "  md5: $md5"
    say "  → 需要时用 ./rollback.sh patch 刷回来"
  else
    say "  ⚠️  未知 md5: $md5"
    say "      （既不是补丁版也不是原版 → 可能被别的操作改过）"
  fi

  echo
  show_backups
  return 0
}

show_backups() {
  say "=== 本机备份文件 ==="
  if [ -f "$V_APK" ]; then
    say "  ✅ 回退用 APK : $V_APK"
    say "                 （${V_APK_WHICH}）"
    if [ -f "$V_APK_BASELINE" ]; then
      say "  ℹ️  旧基线    : $V_APK_BASELINE"
    fi
  else
    warn "  ❌ 找不到回退用 APK: $V_APK"
  fi
  if [ -f "$ORIG_VDEX" ]; then
    say "  ✅ 原版 vdex    : $ORIG_VDEX"
  else
    warn "  ❌ 找不到原版 vdex: $ORIG_VDEX"
  fi
  if [ -f "$ROLLBACK_OTA" ]; then
    say "  ✅ 回退 OTA    : $ROLLBACK_OTA"
  else
    warn "  ❌ 找不到回退 OTA: $ROLLBACK_OTA"
  fi
  if [ -f "$PATCH_OTA" ]; then
    say "  ✅ 补丁 OTA    : $PATCH_OTA"
  else
    warn "  ❌ 找不到补丁 OTA: $PATCH_OTA"
  fi
  say ""
  say "  回退分层：apk（只换 App）→ state（清状态）→ full（含 vdex 原版）"
  say "  ★ full 会抹掉灰度补丁；full 之后用 patch 刷回来。"
}

do_apk() {
  [ -f "$V_APK" ] || die "找不到回退用 APK：$V_APK"
  local serial
  serial="$(find_serial)" || die "没有可用设备"
  say "==> 回退 App（${V_APK_WHICH}）"
  say "    $V_APK"
  adb_do "$serial" install -r -d "$V_APK" || die "安装失败"
  say "    完成。灰度补丁未受影响。"
  say "    ★ 装完记得开一次 App 解开 stopped 状态（否则收不到广播）"
}

do_state() {
  local serial
  serial="$(find_serial)" || die "没有可用设备"
  say "==> 清空 App 状态（壁纸种类→日历，模式→重启，记账清零）"

  # ★ 2026-12-29 修正：原来用 `pm clear $PKG`，
  #   对跑在 android.uid.system 的本 App 是**假成功** ——
  #   pm clear 返回 "Success"，但 shared_prefs 一个字节都没清
  #   （实测：清完再查，壁纸种类仍是「照片」、模式仍是原值）。
  #   shell（uid 2000）也没权限直接删 /data/user/0/... 下的文件。
  #   改走 App 自己的重置广播 —— App 有权限改自己的 shared_prefs。
  #
  # ★ 还有个坑：覆盖安装后 App 处于 stopped 状态，
  #   AMS 不投递广播 → 必须先 am start 解锁，否则广播「发出去但没人收」。
  adb_do "$serial" shell "am start -n com.duokan.calendar/.StatusActivity" >/dev/null 2>&1
  sleep 2

  # ★ 先清 logcat 缓冲 —— 否则 grep -m1 会抓到**上一轮**的旧输出，
  #   导致误判（这次实测就踩到了）。
  adb_do "$serial" shell "logcat -c" >/dev/null 2>&1

  adb_do "$serial" shell "am broadcast -a com.duokan.calendar.action.SET_TIME -n com.duokan.calendar/.SetTimeReceiver --ez reset_all true" >/dev/null 2>&1
  sleep 2

  # ★ 关键：不能只信广播「发出去了」，必须回读实际状态确认真的清了。
  #   判据要严格 —— 只看 mode=reboot 是假阳性（本来可能就是 reboot）。
  #   必须同时满足：wallpaper=calendar 且 photo=0 且 last=(none)。
  #   注意两种输出格式的差异：
  #     reset_all done  → "..., last=(none)"
  #     current settings → "..., last update=(none)"
  #   所以 last 用正则兼容两种。
  #   注意：变量名别用 after —— bash 里 after 有特殊语义，
  #   在 set -u 下会报 "after: unbound variable"。
  local st
  st="$(adb_do "$serial" shell "logcat -d -s SetTimeReceiver:I 2>/dev/null | grep -m1 'reset_all done'" 2>/dev/null | tr -d '\r')"
  if [ -z "$st" ]; then
    # logcat 里没有 → 再发一次查询广播再读
    adb_do "$serial" shell "am broadcast -a com.duokan.calendar.action.SET_TIME -n com.duokan.calendar/.SetTimeReceiver" >/dev/null 2>&1
    sleep 2
    st="$(adb_do "$serial" shell "logcat -d -s SetTimeReceiver:I 2>/dev/null | grep -m1 'current settings'" 2>/dev/null | tr -d '\r')"
  fi

  if echo "$st" | grep -q "wallpaper=calendar" \
     && echo "$st" | grep -q "photo=0" \
     && echo "$st" | grep -qE "last( update)?=\(none\)"; then
    say "    ✅ 已清空并回读确认：$st"
  elif echo "$st" | grep -q "reset_all done"; then
    # reset_all 自己报告了，但字段没全对 → 也算失败
    warn "    ⚠️  重置广播已执行，但状态回读不对：$st"
    return 1
  else
    warn "    ❌ 清空未确认（读到：$st）—— 状态可能没清"
    return 1
  fi
  say "    完成。重新打开 App 会重新排每日闹钟。"
}

do_full() {
  local serial
  serial="$(find_serial)" || die "没有可用设备"
  say "==> 完整回退（App + services.vdex 原版）"
  print_impact_full
  confirm_yes "    确认继续？输入 yes（其它任何输入都会取消）：" || die "已取消"
  [ -f "$ROLLBACK_OTA" ] || die "找不到回退 OTA：$ROLLBACK_OTA"
  [ -f "$RECOVERY_RUN" ] || die "找不到 recovery 执行脚本：$RECOVERY_RUN"
  say "    用 recovery sideload 刷回原版 vdex…"
  MIREADER_SER="$serial" bash "$RECOVERY_RUN" "$ROLLBACK_OTA" 300 \
    || die "recovery 刷入失败"
  say "    vdex 已回退。再装一次 App："
  do_apk
  say ""
  say "★ 灰度补丁已被抹掉（息屏日期文字会重新出现「灰灰灰白」周期）。"
  say "  需要恢复：./rollback.sh patch"
}

do_patch() {
  local serial
  serial="$(find_serial)" || die "没有可用设备"
  say "==> 重刷灰度补丁（services.vdex 补丁版）"
  print_impact_patch
  confirm_yes "    确认继续？输入 yes（其它任何输入都会取消）：" || die "已取消"
  [ -f "$PATCH_OTA" ] || die "找不到补丁 OTA：$PATCH_OTA"
  [ -f "$RECOVERY_RUN" ] || die "找不到 recovery 执行脚本：$RECOVERY_RUN"
  say "    用 recovery sideload 刷入补丁版 vdex…"
  MIREADER_SER="$serial" bash "$RECOVERY_RUN" "$PATCH_OTA" 300 \
    || die "recovery 刷入失败"
  say ""
  say "★ 灰度补丁已刷回。预期 md5 = $PATCHED_VDEX_MD5"
  say "  自查：./rollback.sh check"
}

case "${1:-check}" in
  apk)   do_apk ;;
  state) do_state ;;
  full)  do_full ;;
  patch) do_patch ;;
  check) show_state ;;
  dryrun)
    # ★ 2026-12-29 新增：破坏性分支的【静态预检】。
    #   只检查资产齐不齐、MD5 对不对得上、设备在不在线，
    #   一步都不碰设备 —— 用来在真跑之前确认「这条路走得通」。
    #   真正执行仍需显式敲 full / patch 并二次确认。
    say "==> 破坏性分支静态预检（不碰设备）"
    for f in "$ROLLBACK_OTA" "$PATCH_OTA" "$RECOVERY_RUN"; do
      if [ -f "$f" ]; then
        say "  ✅ 存在: $f"
      else
        say "  ❌ 缺失: $f"
      fi
    done
    say ""
    say "  设备上 vdex md5 : $(device_vdex_md5 "$(find_serial 2>/dev/null || echo '')")"
    say "  补丁版预期 md5  : $PATCHED_VDEX_MD5"
    # 从回滚 OTA 里直接解出原版 vdex 算 md5 —— 比记一个常量可靠
    _orig_md5="(未取到)"
    _tmp="$(mktemp -d 2>/dev/null || echo /tmp/rb_dry_$$)"
    mkdir -p "$_tmp" 2>/dev/null
    if [ -f "$ROLLBACK_OTA" ] && unzip -o -q "$ROLLBACK_OTA" -d "$_tmp" 2>/dev/null; then
      _f="$(find "$_tmp" -name services.vdex | head -1)"
      [ -n "$_f" ] && _orig_md5="$(md5sum "$_f" | awk '{print $1}')"
    fi
    say "  原版预期 md5    : $_orig_md5"
    rm -rf "$_tmp" 2>/dev/null
    say ""
    say "  真正执行："
    say "    $0 patch   重刷灰度补丁（不改变现状）"
    say "    $0 full    换回原版 vdex（★ 会抹掉灰度补丁）"
    ;;
  *)     say "用法: $0 {check|apk|state|full|patch|dryrun}"
         say ""
         say "  apk    仅回退设备端 App（保留 vdex 灰度补丁）"
         say "  state  清空 App 状态"
         say "  full   完整回退（App + vdex 原版）★ 会抹掉灰度补丁"
         say "  patch  重刷灰度补丁（full 之后的反向操作）"
         say "  dryrun 破坏性分支的静态预检（不碰设备）"
         exit 1 ;;
esac
