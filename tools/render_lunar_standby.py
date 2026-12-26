#!/usr/bin/env python3
"""
小米多看电纸书一代 —— 息屏日历图生成器（设计版）

针对一代 6寸竖版 758x1024 灰度屏设计。
设计参考：sataniczack/kindle-calendar-screensaver（仅借鉴版面思路，未复制代码）、
          ikeee/kindle-dynamic-calendar（MIT）、richducks/xiaomi-epd106a-live-calendar

版面结构（自上而下）：
  1. 报头    大月份 + 年份/干支/生肖 + 周数
  2. 月历网格  七列，农历小字，今天反白
  3. 今日条  大日号 + 农历 + 干支 + 节气
  4. 月相     真实月相圆盘（蚀刻线填充）
  5. 宜忌     择日吉凶
  6. 年程     年度进度条 + 第 N 天
  7. 页脚     下一个节日倒计时

用法:
  python3 mireader_cal_design.py --out /tmp/cal.png
  python3 mireader_cal_design.py --date 2026-12-25 --out /tmp/cal.png
  python3 mireader_cal_design.py --preview --outdir ~/Desktop/cal   # 出多张对比
"""
import argparse
import calendar
import glob
import math
import os
import sys
from datetime import date, datetime, timedelta

from PIL import Image, ImageDraw, ImageFont

# ---------- 尺寸（基准布局尺寸；实际输出按 --width/--height 放大） ----------
# 一代 6寸 = 758x1024；Pro = 1404x1872。两者宽高比不同（0.740 vs 0.750），
# 因此基准用 758x1024 排版，再按目标尺寸等比放大；必要时先用 --width/--height
# 精确渲染再二次缩放，避免文字发虚。
W, H = 758, 1024

# ---------- 灰度语义 ----------
BG = 255        # 纸白
FG = 0          # 墨黑
MID = 128       # 淡墨（分隔线、次要文字）
LIGHT = 185     # 网格浅线
FAINT = 232     # 更浅

# 深色主题（Pro 息屏用）：系统自带日期层是灰白字(≈170)，
# 背景必须够深，系统的"26 / 2026年12月"才看得见。
DARK = {
    "BG": 12,       # 深炭底
    "FG": 245,      # 亮白字
    "MID": 150,
    "LIGHT": 78,
    "FAINT": 48,
}

_THEME_DARK = False   # 当前是否深色主题（供渲染体内按需取色）

MONTH_CN = ["一", "二", "三", "四", "五", "六", "七", "八", "九", "十",
            "十一", "十二"]
DAY_CN = ["一", "二", "三", "四", "五", "六", "日"]

# 下一个节日倒计时表（农历）
FESTIVALS = [
    ("春节", 1, 1), ("元宵", 1, 15), ("上巳", 3, 3), ("清明", 4, 5),
    ("端午", 5, 5), ("七夕", 7, 7), ("中元", 7, 15), ("中秋", 8, 15),
    ("重阳", 9, 9), ("下元", 10, 15), ("冬至", 12, 22), ("腊八", 12, 8),
]
SOLAR_FESTIVALS = [
    ("元旦", 1, 1), ("情人节", 2, 14), ("妇女节", 3, 8), ("劳动节", 5, 1),
    ("儿童节", 6, 1), ("建党节", 7, 1), ("建军节", 8, 1), ("教师节", 9, 10),
    ("国庆节", 10, 1), ("万圣夜", 10, 31), ("平安夜", 12, 24),
]


# ---------- 字体 ----------
_FONT_CANDIDATES = [
    "/System/Library/AssetsV2/com_apple_MobileAsset_Font8/86ba2c91f017a3749571a82f2c6d890ac7ffb2fb.asset/AssetData/PingFang.ttc",
    "/System/Library/Fonts/Hiragino Sans GB.ttc",
    "/System/Library/Fonts/STHeiti Medium.ttc",
]
# PingFang.ttc 索引: 0-3 Regular (HK/MO/TC/SC), 4-7 Medium (HK/MO/TC/SC)
_IDX_REGULAR, _IDX_MEDIUM = 4, 7


def _resolve_font():
    for p in _FONT_CANDIDATES:
        if os.path.exists(p):
            return p
    hits = glob.glob("/System/Library/AssetsV2/com_apple_MobileAsset_Font8/*/AssetData/PingFang.ttc")
    if hits:
        return hits[0]
    raise RuntimeError("找不到中文字体")


_FONT_PATH = None


def font(size, bold=False, scale=1.0):
    global _FONT_PATH
    if _FONT_PATH is None:
        _FONT_PATH = _resolve_font()
    idx = _IDX_MEDIUM if bold else _IDX_REGULAR
    sz = max(8, int(round(size * scale)))
    try:
        f = ImageFont.truetype(_FONT_PATH, sz, index=idx)
    except Exception:
        f = ImageFont.truetype(_FONT_PATH, sz)
    try:
        f._mireader_scale = scale
    except Exception:
        pass
    return f


# 带 scale 的字体构造（fit() 降字号时要用同一个 scale 重建）
def _make_font(size, bold=False, scale=1.0):
    return font(size, bold=bold, scale=scale)


# ---------- 农历 ----------
def lunar(d: date):
    """返回农历信息字典。优先用 HKO 官方数据，失败回退 lunar_python。"""
    from lunar_python import Solar
    l = Solar.fromYmd(d.year, d.month, d.day).getLunar()
    yi = l.getDayYi() or []
    ji = l.getDayJi() or []
    return {
        "month": l.getMonthInChinese() + "月",
        "day": l.getDayInChinese(),
        "ganzhi": l.getYearInGanZhi(),
        "animal": l.getYearShengXiao(),
        "jieqi": l.getJieQi() or "",
        "yi": yi[:4],
        "ji": ji[:4],
        "fest": " ".join(filter(None, (l.getFestivals() or []) + (l.getOtherFestivals() or []))),
    }


def lunar_text(d: date):
    lu = lunar(d)
    return lu["month"] + lu["day"]


# ---------- 月相 ----------
def moon_phase(d: date):
    """返回 (照亮比例 0-1, 名称, 是否盈)。基于新月参考 2000-01-06 18:14 UTC，周期 29.53059 天。"""
    ref = datetime(2000, 1, 6, 18, 14)
    days = (datetime(d.year, d.month, d.day, 12) - ref).total_seconds() / 86400.0
    phase = (days % 29.530588853) / 29.530588853
    illum = (1 - math.cos(2 * math.pi * phase)) / 2
    waxing = phase < 0.5
    names = ["新月", "蛾眉月", "上弦月", "盈凸月", "满月", "亏凸月", "下弦月", "残月"]
    idx = int((phase * 8) + 0.5) % 8
    return illum, names[idx], waxing


# ---------- 下一个节日 ----------
def next_festival(d: date):
    """返回 (名称, 距离天数)。公历节日优先，其次农历节日。

    公历节日需同时考虑 d.year 与 d.year+1，否则年初的节日（如元旦）
    在当年过完后永远算不到下一年的。
    """
    best = None
    for name, m, dd in SOLAR_FESTIVALS:
        for y in (d.year, d.year + 1):
            try:
                tgt = date(y, m, dd)
            except ValueError:
                continue
            delta = (tgt - d).days
            if delta >= 0 and (best is None or delta < best[1]):
                best = (name, delta)
    Lunar = _lunar_import()
    for name, m, dd in FESTIVALS:
        for y in (d.year, d.year + 1):
            try:
                # 农历日期 -> 公历
                sol = Lunar.fromYmd(y, m, dd).getSolar()
                tgt = date(sol.getYear(), sol.getMonth(), sol.getDay())
            except Exception:
                continue
            delta = (tgt - d).days
            if delta >= 0 and (best is None or delta < best[1]):
                best = (name, delta)
    return best or ("元旦", 0)


def _lunar_import():
    from lunar_python import Lunar
    return Lunar


# ---------- 绘制原语 ----------
# 注意：默认颜色不能在定义时绑定常量（深色主题会在运行时改写全局量），
# 用 None 表示"取当前主题色"。
def rule(dr, x0, x1, y, color=None, w=1):
    dr.line([(x0, y), (x1, y)], fill=(MID if color is None else color), width=w)


def txt(dr, xy, s, f, fill=None, anchor="lt"):
    dr.text(xy, s, font=f, fill=(FG if fill is None else fill), anchor=anchor)


def fit(dr, s, f, limit, floor=12):
    """自动缩小字号直到文字宽度不超过 limit。返回新字体对象。

    limit 为基准坐标系宽度；f 是已缩放的字体（含 _mireader_scale）。
    度量必须在基准坐标系里做（dr.textlength 返回画布像素）。
    降字号时要用同一个 scale 重建字体，否则字号会缩到基准值，
    在画布上明显偏小。
    """
    size = f.size
    scale = getattr(f, "_mireader_scale", 1.0)
    if scale > 1.0:
        size = int(round(size / scale))
    getter = getattr(dr, "textlength_base", dr.textlength)
    while size > floor:
        if getter(s, font=f) <= limit:
            break
        size -= 1
        f = _make_font(size, bold=True, scale=scale)
    return f


# ---------- 主渲染 ----------
def render(d: date, out: str, out_w: int = None, out_h: int = None,
           dark: bool = False, pro: bool = False):
    """渲染日历图。

    - 原生模式（out_w/out_h 给出）：画布 out_w×out_h，布局仍按基准 758×1024
      计算坐标，再由绘图包装按比例映射到画布（文字同步缩放，不发虚）。
    - 基准模式：画布 758×1024。
    - dark=True：深色主题（Pro 息屏用，衬托系统灰白日期层）。
    - pro=True：左上角预留系统日期层空间，月份标题移到右上。
    """
    return _render_native(d, out, out_w, out_h, dark=dark, pro=pro)


def _render_native(d: date, out: str, out_w, out_h, dark=False, pro=False):
    global BG, FG, MID, LIGHT, FAINT, _THEME_DARK
    saved = (BG, FG, MID, LIGHT, FAINT)
    _THEME_DARK = dark
    if dark:
        BG, FG, MID, LIGHT, FAINT = (DARK["BG"], DARK["FG"], DARK["MID"],
                                      DARK["LIGHT"], DARK["FAINT"])
    try:
        return _render_body(d, out, out_w, out_h, pro=pro)
    finally:
        BG, FG, MID, LIGHT, FAINT = saved
        _THEME_DARK = False


def _render_body(d: date, out: str, out_w, out_h, pro=False):
    # 布局基准恒为 758x1024；画布尺寸由 out_w/out_h 决定
    BASE_W, BASE_H = 758, 1024
    CW = out_w or BASE_W
    CH = out_h or BASE_H
    sx = CW / float(BASE_W)
    sy = CH / float(BASE_H)

    img = Image.new("L", (CW, CH), BG)
    dr = ImageDraw.Draw(img)
    lu = lunar(d)
    illum, phase_name, waxing = moon_phase(d)

    class _Dr:
        """把基准坐标系的绘图调用映射到实际画布。"""
        def __init__(self, dr):
            self.dr = dr

        def text(self, xy, s, fill=None, font=None, anchor=None, **kw):
            return self.dr.text((xy[0] * sx, xy[1] * sy), s, fill=fill,
                                font=font, anchor=anchor, **kw)

        def textlength(self, s, font=None):
            return self.dr.textlength(s, font=font)

        def textlength_base(self, s, font=None):
            """基准坐标系里的文字宽度（用于与基准坐标比较）。"""
            scale = getattr(font, "_mireader_scale", 1.0)
            w = self.dr.textlength(s, font=font)
            return w / (scale if scale > 1.0 else 1.0)

        def line(self, xy, fill=None, width=1, **kw):
            p = [(x * sx, y * sy) for x, y in xy]
            return self.dr.line(p, fill=fill,
                                width=max(1, int(round(width * min(sx, sy)))), **kw)

        def rectangle(self, xy, fill=None, outline=None, width=1):
            p = [xy[0] * sx, xy[1] * sy, xy[2] * sx, xy[3] * sy]
            return self.dr.rectangle(p, fill=fill, outline=outline,
                                     width=max(1, int(round(width * min(sx, sy)))))

        def rounded_rectangle(self, xy, radius=0, fill=None, outline=None, width=1):
            p = [xy[0] * sx, xy[1] * sy, xy[2] * sx, xy[3] * sy]
            return self.dr.rounded_rectangle(p, radius=radius * min(sx, sy),
                                             fill=fill, outline=outline,
                                             width=max(1, int(round(width * min(sx, sy)))))

        def ellipse(self, xy, fill=None, outline=None, width=1):
            p = [xy[0] * sx, xy[1] * sy, xy[2] * sx, xy[3] * sy]
            return self.dr.ellipse(p, fill=fill, outline=outline,
                                   width=max(1, int(round(width * min(sx, sy)))))

    dr = _Dr(dr)

    # 局部 font：字号按画布缩放（原生渲染模式下文字不发虚）
    _g_font = globals()["font"]

    def _fnt(size, bold=False, scale=1.0):
        return _g_font(size, bold=bold, scale=scale * min(sx, sy))

    # render 内部所有 font(...) 调用改走 shim
    class _FontShim:
        def __call__(self, size, bold=False, scale=1.0):
            return _fnt(size, bold=bold, scale=scale)
    font = _FontShim()

    M = 46                      # 左右页边距
    RIGHT = 758 - M            # 布局基准右边界（坐标由 _Dr 映射到画布）

    # ===== 1. 报头 =====
    # pro 模式：左上角整块留空给系统自带日期层（"26 / 2026年12月"），
    # 全部报头信息移到右上，纵向排列。
    f_month = font(74, bold=True)
    if pro:
        txt(dr, (RIGHT, 34), MONTH_CN[d.month - 1] + "月", f_month, anchor="rt")
        f_year = font(27, bold=True)
        yr_s = f"{d.year} · {lu['ganzhi']}{lu['animal']}年"
        txt(dr, (RIGHT, 122), yr_s, f_year, anchor="rt")
        f_lun_h = font(23)
        txt(dr, (RIGHT, 160), f"农历 {lu['month']}{lu['day']}", f_lun_h, anchor="rt")
        f_week = font(24)
        wk = d.isocalendar()[1]
        txt(dr, (RIGHT, 194), f"第 {wk} 周", f_week, fill=MID, anchor="rt")
        if lu["jieqi"]:
            f_jq = font(26, bold=True)
            txt(dr, (RIGHT, 232), lu["jieqi"], f_jq, anchor="rt")
        rule(dr, M, RIGHT, 268, FG, 3)
    else:
        txt(dr, (M, 40), MONTH_CN[d.month - 1] + "月", f_month)

        f_year = font(27, bold=True)
        yr_s = f"{d.year} · {lu['ganzhi']}{lu['animal']}年"
        txt(dr, (RIGHT, 50), yr_s, f_year, anchor="rt")

        f_week = font(24)
        wk = d.isocalendar()[1]
        f_lun_h = font(23)
        txt(dr, (RIGHT, 88), f"农历 {lu['month']}{lu['day']}", f_lun_h, anchor="rt")
        txt(dr, (RIGHT, 122), f"第 {wk} 周", f_week, fill=MID, anchor="rt")

        if lu["jieqi"]:
            f_jq = font(26, bold=True)
            txt(dr, (M, 128), lu["jieqi"], f_jq)

        rule(dr, M, RIGHT, 172, FG, 3)

    # ===== 2. 月历网格 =====
    cal = calendar.Calendar(firstweekday=0)
    weeks = cal.monthdayscalendar(d.year, d.month)
    nrows = len(weeks)

    left = M
    step = (RIGHT - left) / 7.0

    # --- 字号随行数自适应 ---
    # 行内预算：day_top(上留白) + 数字墨迹 + gap(数字→农历间隙) + 农历墨迹
    if nrows >= 6:
        f_day = font(26, bold=True)     # 墨迹高 20
        f_sub = font(13)                 # 墨迹高 13
        ink_day, ink_sub = 20, 13
        day_top = 1
        gap = 8                         # 数字墨迹底 → 农历墨迹顶
        blk_h = 24                      # 今天白块只包住数字
    else:
        f_day = font(37, bold=True)     # 墨迹高 28
        f_sub = font(17)                 # 墨迹高 16
        ink_day, ink_sub = 28, 16
        day_top = 4
        gap = 8
        blk_h = 32

    # --- 星期栏 ---
    # 上边界 = 标题文字底；下边界 = 末行下方横线；日期区在两者之间垂直居中
    WD_TOP = 286                       # 星期标题文字顶（基准 px）
    title_h = 25                       # 标题墨迹高
    WD_BOTTOM = WD_TOP + title_h       # 311
    GB_LIMIT = 640                     # 末行下方横线（今日条粗线 644 之上）

    f_wd = font(25, bold=True)
    for c, label in enumerate(DAY_CN):
        cx = left + step * c + step / 2
        txt(dr, (cx, WD_TOP), "周" + label, f_wd, anchor="mt")
    rule(dr, left, RIGHT, WD_BOTTOM + 6, LIGHT, 1)

    # --- 内容区几何：行高 = 内容块 + 上下留白；整块在 [WD_BOTTOM, GB_LIMIT] 居中 ---
    block_h = day_top + ink_day + gap + ink_sub
    avail = GB_LIMIT - WD_BOTTOM
    row_h = avail / float(nrows)
    pad = max(0.0, (row_h - block_h) / 2.0)
    row_h = block_h + 2 * pad          # 实际行高
    total_h = nrows * row_h
    grid_top = WD_BOTTOM + (avail - total_h) / 2.0   # 整块居中
    grid_bottom = grid_top + total_h

    # 网格竖线
    for c in range(8):
        x = left + step * c
        dr.line([(x, grid_top), (x, grid_bottom)], fill=LIGHT, width=1)
    # 网格横线：每行下方一条，含最底下那条（末行下方的横线）
    for r in range(1, nrows + 1):
        y = grid_top + row_h * r
        rule(dr, left, RIGHT, y, LIGHT, 1)

    for r, week in enumerate(weeks):
        for c, daynum in enumerate(week):
            if daynum == 0:
                continue
            cx = left + step * c + step / 2
            cy = grid_top + row_h * r
            is_today = (daynum == d.day)
            dd = date(d.year, d.month, daynum)

            # 内容组（数字 + 间隙 + 农历）在格内垂直居中
            day_y = cy + pad + day_top
            sub_y = day_y + ink_day + gap

            if is_today:
                # 今天：黑底白字圆角块（只包数字）+ 农历在块下方，与其他格同一基线，不重叠
                bw = 62 if nrows < 6 else 54
                bx0, by0 = cx - bw / 2, day_y - (blk_h - ink_day) // 2 - 1
                dr.rounded_rectangle([bx0, by0, bx0 + bw, by0 + blk_h], radius=8, fill=FG)
                txt(dr, (cx, by0 + (blk_h - ink_day) // 2), str(daynum), f_day,
                    fill=BG, anchor="mt")
                txt(dr, (cx, sub_y), lunar_text(dd), f_sub,
                    fill=(MID if _THEME_DARK else 90), anchor="mt")
            else:
                txt(dr, (cx, day_y), str(daynum), f_day, anchor="mt")
                txt(dr, (cx, sub_y), lunar_text(dd), f_sub, fill=MID, anchor="mt")

    DY = 30 if pro else 0
    rule(dr, M, RIGHT, 616 + DY, FG, 3)

    # ===== 3. 今日条 =====
    f_bigday = font(78, bold=True)
    txt(dr, (M, 636 + DY), str(d.day), f_bigday)
    dw = dr.textlength_base(str(d.day), font=f_bigday)

    x2 = M + dw + 22
    f_today_l = font(29, bold=True)
    txt(dr, (x2, 644 + DY), "农历" + lu["month"] + lu["day"], f_today_l)
    f_today_s = font(24)
    txt(dr, (x2, 686 + DY), f"{lu['ganzhi']}{lu['animal']}年", f_today_s, fill=MID)
    sub2 = lu["jieqi"] or (lu["fest"] if lu["fest"] else "星期" + DAY_CN[d.weekday()])
    txt(dr, (x2, 720 + DY), sub2, f_today_s, fill=MID)

    # 右侧月相
    moon_cx, moon_cy, moon_r = RIGHT - 52, 682 + DY, 38
    dr.ellipse([moon_cx - moon_r, moon_cy - moon_r, moon_cx + moon_r, moon_cy + moon_r],
               outline=FG, width=2)
    # 蚀刻填充
    frac = illum
    if 0 < frac < 1:
        for yy in range(-moon_r + 3, moon_r - 2):
            span = math.sqrt(max(0.0, moon_r * moon_r - yy * yy))
            if waxing:
                a = moon_cx + span * (1 - 2 * frac)
                b = moon_cx + span
            else:
                a = moon_cx - span
                b = moon_cx - span * (1 - 2 * frac)
            if b - a >= 1:
                dr.line([(round(a), moon_cy + yy), (round(b), moon_cy + yy)], fill=70)
    f_moon = font(21, bold=True)
    txt(dr, (moon_cx, moon_cy + moon_r + 6), phase_name, f_moon, anchor="mt")
    f_moon2 = font(18)
    txt(dr, (moon_cx, moon_cy + moon_r + 32), f"照亮{frac*100:.0f}%", f_moon2, fill=MID, anchor="mt")

    rule(dr, M, RIGHT, 786 + DY, LIGHT, 1)

    # ===== 4. 宜忌 =====
    f_yj_label = font(30, bold=True)
    f_yj = font(25)
    yi_s = " · ".join(lu["yi"]) if lu["yi"] else "诸事不宜"
    ji_s = " · ".join(lu["ji"]) if lu["ji"] else "无"
    txt(dr, (M, 800 + DY), "宜", f_yj_label)
    txt(dr, (M + 42, 806 + DY), yi_s, fit(dr, yi_s, f_yj, RIGHT - M - 42))
    txt(dr, (M, 846 + DY), "忌", f_yj_label)
    txt(dr, (M + 42, 852 + DY), ji_s, fit(dr, ji_s, f_yj, RIGHT - M - 42))

    rule(dr, M, RIGHT, 890 + DY, FG, 3)

    # ===== 5. 年程 =====
    n = d.timetuple().tm_yday
    total = 365 + (1 if calendar.isleap(d.year) else 0)
    pct = n * 100.0 / total

    f_yr = font(25, bold=True)
    txt(dr, (M, 904 + DY), f"{n}/{total} 天", f_yr)
    txt(dr, (M, 938 + DY), f"第 {d.isocalendar()[1]} 周 · 已过 {pct:.1f}%", font(21), fill=MID)

    # 进度条（整条含下边框必须落在基准高 1024 以内，否则底边被画布裁掉）
    bar_x0, bar_x1 = M, RIGHT
    bar_y, bar_h = 968 + DY, 16
    dr.rectangle([bar_x0, bar_y, bar_x1, bar_y + bar_h], outline=FG, width=2)
    end = bar_x0 + 3 + round((bar_x1 - bar_x0 - 6) * pct / 100.0)
    if end > bar_x0 + 3:
        dr.rectangle([bar_x0 + 3, bar_y + 3, end, bar_y + bar_h - 3], fill=FG)

    # 下一个节日
    fname, fdist = next_festival(d)
    f_fest = font(24, bold=True)
    if fdist == 0:
        fs = f"今日 · {fname}"
    else:
        fs = f"距 {fname} 还有 {fdist} 天"
    txt(dr, (RIGHT, 928 + DY), fs, f_fest, anchor="rt")

    if out_w and out_h:
        img = img.resize((out_w, out_h), Image.LANCZOS)
    img.save(out, "PNG", optimize=True)
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--date", default=None, help="YYYY-MM-DD，默认今天")
    ap.add_argument("--out", default="calendar.png")
    ap.add_argument("--preview", action="store_true", help="生成多张对比图")
    ap.add_argument("--outdir", default=None)
    ap.add_argument("--width", type=int, default=None, help="输出宽度（如 Pro 版 1404）")
    ap.add_argument("--height", type=int, default=None, help="输出高度（如 Pro 版 1872）")
    ap.add_argument("--dark", action="store_true", help="深色主题（Pro 息屏用）")
    ap.add_argument("--pro", action="store_true", help="Pro 息屏布局：左上留白给系统日期层")
    args = ap.parse_args()

    if args.preview:
        outdir = args.outdir or "/tmp/cal_preview"
        os.makedirs(outdir, exist_ok=True)
        base = datetime.strptime(args.date, "%Y-%m-%d").date() if args.date else date.today()
        for i in range(4):
            dd = base + timedelta(days=i)
            p = os.path.join(outdir, f"cal_{dd.isoformat()}.png")
            render(dd, p)
            print("已生成", p)
        return

    d = datetime.strptime(args.date, "%Y-%m-%d").date() if args.date else date.today()
    p = render(d, args.out, args.width, args.height, dark=args.dark, pro=args.pro)
    print(f"已生成 {p}  {args.width or W}x{args.height or H}  日期={d}  dark={args.dark} pro={args.pro}")


if __name__ == "__main__":
    main()
