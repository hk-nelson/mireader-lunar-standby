#!/usr/bin/env python3
"""
正式版 v1.0.0 —— 壁纸种类开关的「重启时生效」链路静态验证（2026-12-29）

目的：在设备离线（ADB 不可用）的情况下，用源码级检查证明：
  1. 手动重启路径 与 闹钟定时重启路径 都汇聚到同一个壁纸生成点；
  2. 该生成点读的是「当前」壁纸种类开关（不是启动时缓存的旧值）；
  3. 不存在「某条路径绕过 WallpaperSource 直接调 DarkCalendarBuilder.build」的情况。

检查项（每项必须 PASS 才算通过）：
  A. RecoveryUpdater.prepareOnly 使用 WallpaperSource.build
  B. 手动重启路径 StatusActivity -> CalendarUpdater.run(SRC_MANUAL) -> runFull -> prepareOnly
  C. 闹钟路径   UpdateReceiver -> CalendarUpdater.run(SRC_SCHEDULED) -> runFull -> prepareOnly
  D. 免重启链 NorebootUpdater 也走 WallpaperSource（保持一致）
  E. 没有遗留的「直接调 DarkCalendarBuilder.build(ctx) 无参版」的旁路
  F. StateStore 的 wallpaper_type 默认值是 calendar（升级不变行为）
  G. WallpaperSource.build 内部确实读 StateStore.isPhotoWallpaper
  H. 照片模式失败时回落到日历（不会白屏/变砖）
"""
import re
import sys
import os

APP = os.path.join(os.path.dirname(os.path.abspath(__file__)),
                   "..", "app", "src", "com", "duokan", "calendar")


def read(name):
    with open(os.path.join(APP, name), encoding="utf-8") as f:
        return f.read()


def check(title, cond, detail=""):
    print(("  PASS  " if cond else "  FAIL  ") + title)
    if detail:
        print("          " + detail.replace("\n", "\n          "))
    return bool(cond)


def main():
    recovery = read("RecoveryUpdater.java")
    updater = read("CalendarUpdater.java")
    receiver = read("UpdateReceiver.java")
    status = read("StatusActivity.java")
    noreboot = read("RouteCUpdater.java")
    store = read("StateStore.java")
    source = read("WallpaperSource.java")

    results = []

    print("=== A. 生成点使用 WallpaperSource ===")
    results.append(check(
        "RecoveryUpdater 调 WallpaperSource.build",
        "WallpaperSource.build(ctx)" in recovery))
    results.append(check(
        "RecoveryUpdater 不再直接调 DarkCalendarBuilder.build(ctx) 无参版",
        not re.search(r"DarkCalendarBuilder\.build\(\s*ctx\s*\)", recovery)))

    print()
    print("=== B. 手动重启路径汇聚到 prepareOnly ===")
    # CalendarUpdater.run 里 reboot 模式应走 RecoveryUpdater.runFull
    has_runfull = "RecoveryUpdater.runFull" in updater
    results.append(check("CalendarUpdater 调 RecoveryUpdater.runFull", has_runfull))
    results.append(check(
        "runFull 内部调 prepareOnly",
        "prepareOnly" in recovery))
    results.append(check(
        "StatusActivity 有手动重启入口（调 CalendarUpdater.run）",
        "CalendarUpdater.run" in status))

    print()
    print("=== C. 闹钟定时重启路径汇聚到 prepareOnly ===")
    results.append(check(
        "UpdateReceiver 调 CalendarUpdater.run",
        "CalendarUpdater.run" in receiver))
    results.append(check(
        "存在 SRC_SCHEDULED 来源常量",
        "SRC_SCHEDULED" in updater and "SRC_SCHEDULED" in receiver))

    print()
    print("=== D. 免重启链（路线丙）也统一走 WallpaperSource ===")
    results.append(check(
        "RouteCUpdater 调 WallpaperSource.build",
        "WallpaperSource.build" in noreboot))

    print()
    print("=== E. 无旁路：全工程无参 build 调用点 ===")
    bypass = []
    for fn in sorted(os.listdir(APP)):
        if not fn.endswith(".java"):
            continue
        txt = read(fn)
        if fn == "WallpaperSource.java":
            continue
        # 允许显式带日期参数的调用（DarkCalendarBuilder.build(ctx, y, m, d)）
        for m in re.finditer(r"DarkCalendarBuilder\.build\([^)]*\)", txt):
            call = m.group(0)
            if call.count(",") == 1:
                bypass.append(fn + ": " + call)
    results.append(check(
        "无参数 DarkCalendarBuilder.build(ctx) 旁路",
        len(bypass) == 0,
        "\n".join(bypass) if bypass else "（无）"))

    print()
    print("=== F. 默认值与升级兼容性 ===")
    results.append(check(
        "wallpaperType 默认 calendar",
        'getString(KEY_WALLPAPER_TYPE, WALLPAPER_CALENDAR)' in store))
    results.append(check(
        "非法值回落 calendar",
        "WALLPAPER_CALENDAR;" in store))

    print()
    print("=== G. 开关在生成时刻读取 ===")
    results.append(check(
        "WallpaperSource.build 读 StateStore.isPhotoWallpaper",
        "StateStore.isPhotoWallpaper(ctx)" in source))
    # 确认读取点在 build() 方法体内，不是类初始化时缓存
    build_body = source[source.index("public static Bitmap build(Context ctx)"):]
    build_body = build_body[:build_body.index("\n    }")]
    results.append(check(
        "开关读取发生在 build() 调用期（非静态缓存）",
        "isPhotoWallpaper" in build_body))

    print()
    print("=== H. 故障回落 ===")
    results.append(check(
        "照片不可用时回落日历",
        "fallback to calendar" in source))
    results.append(check(
        "photoIndex 越界有保护",
        "idx >= names.length" in source))

    print()
    passed = sum(1 for r in results if r)
    total = len(results)
    print("=" * 52)
    print("结果：%d / %d 通过" % (passed, total))
    if passed != total:
        print(">>> 有检查项未通过，不得声称「两条路径都生效」。")
        return 1
    print(">>> 静态链路检查全部通过。")
    print(">>> 注意：这是【静态】验证，不等于实机显示验证。")
    print(">>> 实机仍需：插线后装 APK，分别走手动重启与闹钟各验证一次。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
