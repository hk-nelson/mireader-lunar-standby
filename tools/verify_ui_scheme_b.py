#!/usr/bin/env python3
"""
方案 B UI 结构静态检查（2026-12-29）。

验证的是「代码里确实存在这些结构和入口」，不是显示效果。
显示效果以实机为准。
"""
import os, re, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "app", "src", "com", "duokan", "calendar")

ok = 0
fail = 0


def check(name, cond, detail=""):
    global ok, fail
    if cond:
        print(f"  PASS  {name}")
        ok += 1
    else:
        print(f"  FAIL  {name}   {detail}")
        fail += 1


def read(fn):
    p = os.path.join(SRC, fn)
    if not os.path.exists(p):
        return ""
    return open(p, encoding="utf-8").read()


act = read("StatusActivity.java")
kit = read("UiKit.java")
# Manifest 在 app/ 根目录，不在 src 目录下
_man_path = os.path.join(ROOT, "app", "AndroidManifest.xml")
man = open(_man_path, encoding="utf-8").read() if os.path.exists(_man_path) else ""

print("=== A. 应用改名 ===")
check("Manifest label = 熄屏壁纸", 'android:label="熄屏壁纸"' in man)
check("SettingsActivity/Service label = 熄屏壁纸",
      man.count('android:label="熄屏壁纸"') >= 2)
check("界面标题 = 熄屏壁纸", 'UiKit.title(this, "熄屏壁纸")' in act)
check("旧名「日历息屏」已清除", "日历息屏" not in man and "日历息屏" not in act)

print()
print("=== B. 方案 B 结构：预览 + 分段 + 列表 ===")
check("有顶部预览区", "addPreview" in act and "ImageView" in act)
check("有分段控件（壁纸种类）", "UiKit.segmented" in act)
check("分段两段 = 日历/照片",
      'new String[]{"日历", "照片"}' in act)
check("有卡片容器", "UiKit.card" in act)
check("有脚注", "UiKit.footnote" in act)
check("分段选中态会刷新", "updateValues" in act)

print()
print("=== C. ★ 闹钟入口必须在界面上 ===")
check("有「重启闹钟」这一行", '"重启闹钟"' in act)
check("闹钟行可点击 → 时间选择器", "showTimePicker" in act)
check("调用 TimePickerDialog", "TimePickerDialog" in act)
check("写回 StateStore.setUpdateTime", "StateStore.setUpdateTime" in act)
check("改完立刻重排闹钟", "CalendarUpdater.scheduleDaily" in act)
check("闹钟当前值显示在行内", "valAlarm" in act and "updateHour" in act)
check("辅助文案说明闹钟作用", "到点自动更新" in act)

print()
print("=== D. 其它功能入口没丢 ===")
check("壁纸种类切换（日历/照片）", "setWallpaperType" in act)

check("照片选择（切下一张）", "pickNextPhoto" in act)
check("显示模式切换", "toggleDisplayMode" in act)
check("立即更新一次", "runManualUpdate" in act)

print()
print("=== E. ★ 底部两按钮的语义要说清楚（2026-12-29）===")
check("按钮名「当前壁纸」（不是「当前照片」）",
      '"当前壁纸"' in act and '"当前照片"' not in act)
check("日历模式下当前壁纸值显示「日历」",
      'valPhoto.setText("日历")' in act)
check("日历模式下点当前壁纸不响应",
      "isPhotoWallpaper" in act and "pickNextPhoto" in act)
check("主按钮名「生成预览」（不是「立即更新一次」）",
      '"生成预览"' in act and '"立即更新一次"' not in act)
check("脚注说明两按钮区别",
      "只出图不改系统" in act)
check("脚注随启用模式变化（重启/免重启）",
      "写入运行时目录" in act and "改写系统资源并重启" in act)
check("免重启模式按钮文案=立即更新",
      '"立即更新" : "立即重启"' in act)
check("立即重启", "runRebootUpdate" in act)

print()
print("=== E. 浅色设计令牌 ===")
for tok in ["BG", "CARD", "CHIP", "INK_1", "INK_2", "INK_3", "HAIRLINE",
            "SELECTED", "PREVIEW_BOX", "INVERSE_BG", "INVERSE_INK"]:
    check(f"令牌 {tok} 存在", f"int {tok}" in kit)
# ★ 2026-12-29 由暗底改白底：判据随之更新。
#   背景纯白，主文案近黑，选中值浅灰（都比白底深，不是纯白）。
check("背景为纯白", "0xFFFFFFFF" in kit)
check("主文案为近黑", "0xFF1A1A1A" in kit)
check("选中值用浅灰非纯白", "0xFFE0E0E0" in kit)
check("次按钮有浅灰底色（设计要求按钮加背景色）",
      "static TextView ghostButton" in kit
      and re.search(r"ghostButton\(Context c, String text\).*?round\(CHIP", kit, re.S) is not None)
check("主按钮为黑底白字", "round(INVERSE_BG" in kit and "INVERSE_INK" in kit)
# 白底方案的全部灰阶常量（16 级墨水屏安全范围，无彩色）
_WHITE_PALETTE = ("000000", "FFFFFF", "1A1A1A", "6B6B6B", "9E9E9E",
                  "E4E4E4", "F0F0F0", "E0E0E0", "DCDCDC")
check("无彩色（无 RGB 彩色常量）",
      not re.search(r"0xFF(?!000000|FFFFFF|E8E8E8|141414|262626|9A9A9A|5E5E5E|1C1C1C|111111|2B2B2B"
                    r"|1A1A1A|6B6B6B|9E9E9E|E4E4E4|F0F0F0|E0E0E0|DCDCDC)[0-9A-F]{2}(?![0-9A-F]{2}])",
                    kit.replace("0x00000000", "")),
      "检测到彩色常量")

print()
print("=== F. 功能逻辑保留 ===")
check("手动生成走 WallpaperSource.build", "WallpaperSource.build" in act)
check("重启更新走 CalendarUpdater.run", "CalendarUpdater.run" in act)
check("手动更新用 SRC_MANUAL", "SRC_MANUAL" in act)
check("开机补排闹钟", "applyScheduleForMode" in act)
check("预览导出保留", "mireader_standby_preview.png" in act)
check("onResume 补排闹钟", "onResume" in act)

print()
print("=" * 52)
print(f"结果：{ok} / {ok + fail} 通过" + ("" if fail == 0 else f"   ★ {fail} 项失败"))
sys.exit(0 if fail == 0 else 1)
