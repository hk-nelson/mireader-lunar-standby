#!/usr/bin/env bash
# 小米多看 Pro (virgo_perf1)：在 recovery 中自动执行一个 update 包并自动重启回系统。
#
# 机制：
#   1) 把安装包 push 到 /sdcard/
#   2) 广播给 com.duokan.calendar/.InstallPkgReceiver
#      → 该 App（android.uid.system + android.permission.RECOVERY）
#        负责把包拷到 /cache/recovery/update.zip 并写 /cache/recovery/command
#        （shell/uid2000 无权写 /cache/recovery，只有 uid1000 能写）
#   3) adb reboot recovery
#   4) recovery 启动时自动读取 command → 安装包 → 完成后自动重启系统
#      （无需触摸 recovery 菜单，无需 U 盘，无需音量键）
#
# ★ 2026-12-27：原实现依赖设备厂商工具 com.mgs.sysexec 写 command。
#   sysexec 是设备自带 App，不是我们装的，不该被这条链依赖（现已卸载）。
#   现改为依赖我们自己的 com.duokan.calendar（它本来就要在设备上运行）。
#
# 用法: recovery_run.sh <包.zip> [超时秒]
set -uo pipefail

PKG="${1:?用法: recovery_run.sh <包.zip> [超时秒]}"
TIMEOUT="${2:-240}"
SER="${MIREADER_SER:-CHANGE_ME_ADB_SERIAL}"
ADB=(adb -s "$SER")
APP_PKG="com.duokan.calendar"
RECEIVER="$APP_PKG/.InstallPkgReceiver"
ACTION="$APP_PKG.action.INSTALL_PKG"
SD_PKG="/sdcard/_recovery_pkg.zip"
READY="/sdcard/_recovery_ready.txt"

echo "==> 等待设备在线"
for i in $(seq 1 30); do
  [ "$("${ADB[@]}" get-state 2>/dev/null)" = "device" ] && break
  sleep 2
done
"${ADB[@]}" get-state 2>/dev/null || { echo "设备不在线"; exit 1; }

# 确认 App 在（没装就没法写 /cache/recovery）
if ! "${ADB[@]}" shell "pm path $APP_PKG" 2>/dev/null | grep -q "^package:"; then
  echo "!! $APP_PKG 未安装，无法写 /cache/recovery/command"
  echo "   （该 App 负责 uid1000 写入；请先安装）"
  exit 4
fi

echo "==> 推送包"
"${ADB[@]}" push "$PKG" "$SD_PKG" >/dev/null 2>&1 || { echo "push 失败"; exit 1; }
"${ADB[@]}" shell "rm -f $READY" >/dev/null 2>&1

echo "==> 让 App 备好 recovery command（拷贝 update.zip + 写 command）"
"${ADB[@]}" shell "am broadcast -a $ACTION --es path $SD_PKG --ez reboot false \
  -n $RECEIVER" >/dev/null 2>&1

# 等 App 写完（拷贝几十 MB 要几秒）
OK=0
for i in $(seq 1 20); do
  sleep 1
  if "${ADB[@]}" shell "cat $READY" 2>/dev/null | grep -q "^ready"; then
    OK=1
    echo "    App 已备好: $("${ADB[@]}" shell "cat $READY" 2>/dev/null | tr -d '\r')"
    break
  fi
done
if [ "$OK" != "1" ]; then
  echo "!! App 未在 20s 内备好 command，查看 logcat: RecUpdater/InstallPkg"
  exit 2
fi

echo "==> 重启进 recovery"
"${ADB[@]}" reboot recovery >/dev/null 2>&1

echo "==> 等待 recovery 执行 + 自动重启回 Android"
for i in $(seq 1 $((TIMEOUT/10))); do
  sleep 10
  st=$("${ADB[@]}" get-state 2>/dev/null)
  bc=""
  if [ "$st" = "device" ]; then
    bc=$("${ADB[@]}" shell "getprop sys.boot_completed" 2>/dev/null | tr -d '\r')
  fi
  echo "    t=$((i*10))s state=$st boot_completed=$bc"
  if [ "$bc" = "1" ]; then
    echo "==> 已回到 Android"
    exit 0
  fi
done
echo "!! 超时未回到 Android（设备可能停在 recovery 菜单）"
exit 3
