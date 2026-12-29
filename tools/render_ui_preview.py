#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
按真实 dp 模型渲染「熄屏壁纸」设置页效果图。

参数与 APP 保持一致：
  屏幕 1404×1872 px，密度 300dpi → 1.877 px/dp
  1px = 1dp 渲染（按 dp 值直接当 px 画），输出再除以 1.877 得到真实 px

用法：python3 tools/render_ui_preview.py [--outdir DIR]
"""
import os
import sys
import argparse

try:
    from PIL import Image, ImageDraw, ImageFont
except ImportError:
    print("需要 PIL")
    sys.exit(2)

# ---- 与 APP 一致的 dp 常量（取自 UiKit.java / StatusActivity.java）----
DENSITY = 1.877          # px per dp
PX_W, PX_H = 1404, 1872  # 屏幕真实像素
PAGE_W = PX_W / DENSITY  # 布局宽度（dp）= 747.98
PAGE_H = PX_H / DENSITY  # 布局高度（dp）= 997.34

# 颜色（浅色墨水屏风格 —— 2026-12-29 由暗底改白底，与 UiKit.java 保持一致）
BG        = (255, 255, 255)
CARD      = (255, 255, 255)
CHIP      = (240, 240, 240)
SEL       = (224, 224, 224)   # 选中值底：浅灰
INK_1     = (26, 26, 26)
INK_2     = (107, 107, 107)
INK_3     = (158, 158, 158)
DIVIDER   = (228, 228, 228)
ACCENT    = (26, 26, 26)     # 主按钮底：黑（字用白）
ACCENT_INK = (255, 255, 255)  # 主按钮字：白
PREVIEW_BOX = (26, 26, 26)   # 预览占位底


def find_font(size):
    for p in ["/System/Library/Fonts/PingFang.ttc",
              "/System/Library/Fonts/STHeiti Medium.ttc",
              "/System/Library/Fonts/Hiragino Sans GB.ttc",
              "/Library/Fonts/Arial Unicode.ttf"]:
        if os.path.exists(p):
            try:
                return ImageFont.truetype(p, size)
            except Exception:
                pass
    return ImageFont.load_default()


class UI:
    """坐标系：所有对外坐标都是 dp，内部 px() 换算成真实像素。"""

    def __init__(self, scale=1.0):
        self.s = scale
        self.im = Image.new("RGB", (PX_W, PX_H), BG)
        self.d = ImageDraw.Draw(self.im)
        self.y = 0
        self.f_cache = {}

    def f(self, size):
        k = int(size * self.s)
        if k not in self.f_cache:
            self.f_cache[k] = find_font(k)
        return self.f_cache[k]

    def px(self, dp):
        return int(dp * self.s)

    def text(self, x, y, s, size=14, color=INK_1, anchor="la"):
        self.d.text((self.px(x), self.px(y)), s, font=self.f(size), fill=color, anchor=anchor)

    def text_w(self, s, size):
        return self.d.textlength(s, font=self.f(size)) / self.s

    def rrect(self, box, r, fill=None, outline=None):
        x0, y0, x1, y1 = [self.px(v) for v in box]
        self.d.rounded_rectangle([x0, y0, x1, y1], radius=self.px(r),
                                 fill=fill, outline=outline)

    def line(self, x0, y0, x1, y1, color, w=1):
        self.d.line([self.px(x0), self.px(y0), self.px(x1), self.px(y1)],
                    fill=color, width=max(1, int(self.px(w))))


def render(outdir, mode="reboot"):
    os.makedirs(outdir, exist_ok=True)
    ui = UI(scale=DENSITY)

    noreboot = (mode == "noreboot")
    M = 28          # 页面左右边距 dp
    W = PAGE_W

    # ---- 标题 ----
    ui.text(M, 34, "熄屏壁纸", 24, INK_1)
    ui.y = 78

    # ---- 预览框 ----
    prev_h = 300
    ui.rrect((M, ui.y, W - M, ui.y + prev_h), 10, fill=PREVIEW_BOX,
             outline=DIVIDER)
    # 预览里放一张示意（从样本照片取）
    sample = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
                           "assets", "sample-photos", "stock-01-panda-ink.png")
    if os.path.exists(sample):
        sp = Image.open(sample).convert("RGB")
        sp.thumbnail((ui.px(120), ui.px(prev_h - 20)), Image.LANCZOS)
        ui.im.paste(sp, (ui.px(M + 14), ui.px(ui.y + 10)))
    ui.text(M + 150, ui.y + 120, "当前息屏预览", 14, INK_2)
    ui.y += prev_h + 20

    # ---- 分段控件：壁纸种类 ----
    seg_h = 44
    ui.rrect((M, ui.y, W - M, ui.y + seg_h), 10, fill=CHIP)
    seg_w = (W - 2 * M) / 2
    # 选中态：普通浅灰（非纯白）
    ui.rrect((M + 4, ui.y + 4, M + seg_w - 2, ui.y + seg_h - 4), 8, fill=SEL)
    ui.text(M + seg_w / 2, ui.y + seg_h / 2, "日历", 16, INK_1, anchor="mm")
    ui.text(M + seg_w * 1.5, ui.y + seg_h / 2, "照片", 16, INK_2, anchor="mm")
    ui.y += seg_h + 24

    # ---- 分区标题 ----
    ui.text(M, ui.y, "设置", 13, INK_3)
    ui.y += 24

    # ---- 设置卡片 ----
    def item(icon, label, support, value, selected=False, last=False):
        nonlocal ui
        ih = 62
        if support:
            ih = 78
        ui.rrect((M, ui.y, W - M, ui.y + ih), 10, fill=CARD)
        # 图标 chip
        ui.rrect((M + 12, ui.y + 13, M + 48, ui.y + 49), 8, fill=CHIP)
        ui.text(M + 30, ui.y + 31, icon, 15, INK_2, anchor="mm")
        # 主文案
        ui.text(M + 62, ui.y + 18, label, 16, INK_1)
        if support:
            ui.text(M + 62, ui.y + 42, support, 13, INK_2)
        # 右侧值
        if value:
            ui.text(W - M - 14, ui.y + 31, value, 15,
                    INK_1 if selected else INK_2, anchor="rm")
        ui.y += ih
        if not last:
            ui.line(M + 62, ui.y, W - M, ui.y, DIVIDER)
            ui.y += 1

    item("▣", "当前壁纸", "", "日历", False)
    item("◷", "重启闹钟", "到点自动更新息屏图", "05:10", False)
    item("↻", "启用模式",
         "免重启模式 · 写入运行时目录，不重启" if noreboot
         else "重启模式 · 改写系统资源后重启",
         "免重启模式" if noreboot else "重启模式", True, last=True)

    # ---- 状态摘要（折叠）----
    ui.y += 18
    ui.text(M, ui.y, "设备已就绪 · 今日已更新 · 灰度补丁在位", 12, INK_3)
    ui.y += 30

    # ---- 底部操作 ----
    bt_h = 50
    by = PAGE_H - 40 - bt_h
    bw = (W - 2 * M - 12) / 2
    ui.rrect((M, by, M + bw, by + bt_h), 10, fill=CHIP)
    ui.text(M + bw / 2, by + bt_h / 2, "生成预览", 15, INK_1, anchor="mm")
    # 主操作：黑底白字
    ui.rrect((M + bw + 12, by, W - M, by + bt_h), 10, fill=ACCENT)
    ui.text(M + bw + 12 + bw / 2, by + bt_h / 2,
            "立即更新" if noreboot else "立即重启", 15, ACCENT_INK, anchor="mm")
    # 脚注
    ui.text(M, by - 22,
            "「生成预览」只出图不改系统；「立即更新」写入运行时目录，息屏即生效，无需重启。"
            if noreboot else
            "「生成预览」只出图不改系统；「立即重启」改写系统资源并重启，息屏画面才生效。",
            11, INK_3)

    # 输出真实像素尺寸
    out = ui.im
    p = os.path.join(outdir, f"ui-{mode}.png")
    out.save(p)
    print(f"输出: {p}  {out.size}")
    return p


if __name__ == '__main__':
    ap = argparse.ArgumentParser()
    ap.add_argument('--outdir', default='/tmp/mireader_ui')
    ap.add_argument('--mode', default='reboot', choices=['reboot', 'noreboot'],
                    help='启用模式：reboot=重启模式，noreboot=免重启模式')
    a = ap.parse_args()
    render(a.outdir, a.mode)
