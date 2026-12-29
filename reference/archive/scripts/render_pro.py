#!/usr/bin/env python3
"""
复刻 USB 更新那版的息屏日历图（精确对齐版 v2）。

所有坐标实测自 /tmp/usb_wallpaper.png（1404x1872）。

实测结构：
  报头(右对齐 x→1319)
    y62-187    十二月                (h126 大字)
    y223-269   2026 · 丙午马年
    y292-331   农历 冬月十八
    y355-396   第 52 周
    y487-490   粗横线
  星期栏
    y508-550   周一..周日
    y581       细横线
  月历(行高94, 数字顶603)
    行1 数字 y707-755  农历小字 y769-783   分隔线 y697/791
    行2 数字 y801-849  农历小字 y863-877   分隔线 y886
    行3 数字 y895-943  农历小字 y957-971   分隔线 y980
    竖线 x = 85 + 176.28*c
  今日条
    y982-1074  26 | 农历冬月十八 / 丙午马年 / 星期六 | 月相
    y1178-1181 粗横线
  宜忌
    y1218-1415  宜 ... / 忌 ...
    y1430-1461
    y1491       细横线
  年程
    y1517-1571  360/365 天
    y1601-1655  第 52 周 · 已过 98.6%
    y1690-1693  粗横线
  进度条
    y1722-1764  填充条
    y1766-1819  距 元旦 还有 6 天
    y1857-1871  底边
"""
import argparse
import calendar
import math
import os
import sys
from datetime import date, datetime, timedelta

from PIL import Image, ImageDraw, ImageFont

import site
for _p in ([site.getusersitepackages()] if hasattr(site, 'getusersitepackages') else []):
    if _p and os.path.isdir(_p) and _p not in sys.path:
        sys.path.append(_p)

W, H = 1404, 1872

BG = 12
FG = 245
MID = 150
LIGHT = 78

ML = 85          # 左边距
MR = 1319        # 右边距
COL_W = 1234 / 7.0

PINGFANG = ("/System/Library/AssetsV2/com_apple_MobileAsset_Font8/"
            "86ba2c91f017a3749571a82f2c6d890ac7ffb2fb.asset/AssetData/PingFang.ttc")
IDX_REGULAR, IDX_MEDIUM = 4, 7

MONTH_CN = ["一", "二", "三", "四", "五", "六", "七", "八", "九", "十", "十一", "十二"]
DAY_CN = ["一", "二", "三", "四", "五", "六", "日"]

LUNAR_FESTIVALS = [
    ("春节", 1, 1), ("元宵", 1, 15), ("上巳", 3, 3), ("龙抬头", 2, 2),
    ("端午", 5, 5), ("七夕", 7, 7), ("中元", 7, 15), ("中秋", 8, 15),
    ("重阳", 9, 9), ("下元", 10, 15), ("腊八", 12, 8), ("小年", 12, 23),
]
SOLAR_FESTIVALS = [
    ("元旦", 1, 1), ("情人节", 2, 14), ("妇女节", 3, 8), ("植树节", 3, 12),
    ("劳动节", 5, 1), ("儿童节", 6, 1), ("建党节", 7, 1), ("建军节", 8, 1),
    ("教师节", 9, 10), ("国庆节", 10, 1), ("万圣夜", 10, 31), ("平安夜", 12, 24),
]

_fc = {}


def font(size, bold=False):
    k = (size, bold)
    if k not in _fc:
        _fc[k] = ImageFont.truetype(PINGFANG, size,
                                    index=IDX_MEDIUM if bold else IDX_REGULAR)
    return _fc[k]


def lunar_of(d):
    from lunar_python import Solar
    l = Solar.fromYmd(d.year, d.month, d.day).getLunar()
    return l


def lunar_text(l):
    """返回 (月名, 日名, 是否显示月名)"""
    m = l.getMonthInChinese()
    day = l.getDayInChinese()
    return m, day


def moon_phase(d):
    ref = datetime(2000, 1, 6, 18, 14)
    days = (datetime(d.year, d.month, d.day, 12) - ref).total_seconds() / 86400.0
    phase = (days % 29.530588853) / 29.530588853
    illum = (1 - math.cos(2 * math.pi * phase)) / 2
    waxing = phase < 0.5
    names = ["新月", "蛾眉月", "上弦月", "盈凸月", "满月", "亏凸月", "下弦月", "残月"]
    idx = int((phase * 8) + 0.5) % 8
    return illum, names[idx], waxing


def next_festival(d):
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
    from lunar_python import Lunar
    for name, m, dd in LUNAR_FESTIVALS:
        for y in (d.year, d.year + 1):
            try:
                sol = Lunar.fromYmd(y, m, dd).getSolar()
                tgt = date(sol.getYear(), sol.getMonth(), sol.getDay())
            except Exception:
                continue
            delta = (tgt - d).days
            if delta >= 0 and (best is None or delta < best[1]):
                best = (name, delta)
    return best or ("元旦", 0)


def rule(dr, y, x0=ML, x1=MR, color=FG, w=1):
    dr.rectangle([x0, y, x1, y + w - 1], fill=color)


def render(d, out):
    img = Image.new("L", (W, H), BG)
    dr = ImageDraw.Draw(img)
    l = lunar_of(d)
    m_cn, d_cn = lunar_text(l)
    ganzhi = l.getYearInGanZhi()
    animal = l.getYearShengXiao()
    jieqi = l.getJieQi() or ""
    illum, phase_name, waxing = moon_phase(d)
    wk = d.isocalendar()[1]
    n = d.timetuple().tm_yday
    total = 365 + (1 if calendar.isleap(d.year) else 0)
    pct = n * 100.0 / total

    # ===================== 报头 =====================
    dr.text((MR, 187), MONTH_CN[d.month - 1] + "月",
            font=font(112, True), fill=FG, anchor="rs")
    dr.text((MR, 269), f"{d.year} · {ganzhi}{animal}年",
            font=font(44, True), fill=FG, anchor="rs")
    dr.text((MR, 331), f"农历 {m_cn}{d_cn}",
            font=font(38), fill=FG, anchor="rs")
    dr.text((MR, 396), f"第 {wk} 周",
            font=font(38), fill=MID, anchor="rs")
    rule(dr, 487, color=FG, w=4)

    # ===================== 星期栏 =====================
    for c, label in enumerate(DAY_CN):
        cx = ML + COL_W * c + COL_W / 2
        dr.text((cx, 550), "周" + label, font=font(42, True), fill=FG, anchor="mm")
    rule(dr, 581, color=LIGHT, w=1)

    # ===================== 月历 =====================
    cal = calendar.Calendar(firstweekday=0)
    weeks = cal.monthdayscalendar(d.year, d.month)
    ROW_TOP = 697          # 第一行分隔线
    ROW_H = 94

    # 竖线
    for c in range(8):
        x = int(round(ML + COL_W * c))
        dr.rectangle([x, 583, x + 1, 980], fill=LIGHT)
    # 横线
    for r in range(1, len(weeks) + 1):
        y = ROW_TOP + ROW_H * r
        if y > 980:
            break
        rule(dr, y, color=LIGHT, w=1)

    f_num = font(56, True)
    f_sub = font(28)

    for r, week in enumerate(weeks):
        for c, daynum in enumerate(week):
            if daynum == 0:
                continue
            cx = ML + COL_W * c + COL_W / 2
            num_top = ROW_TOP + 10 + ROW_H * r          # 707, 801, 895
            sub_top = ROW_TOP + 72 + ROW_H * r           # 769, 863, 957
            dd = date(d.year, d.month, daynum)
            lt = lunar_of(dd)
            sm, sd = lunar_text(lt)
            sub = sd if sd in ("初一", "初二", "初十", "廿十") else sm + sd
            if sd == "初一":
                sub = sm + "月"
            elif sd == "初十":
                sub = "十"
            elif sd == "廿十":
                sub = "廿"
            elif len(sd) == 2 and sd[0] == "十" and sd[1] == "日":
                sub = "十"

            is_today = (daynum == d.day)
            if is_today:
                bw, bh = 96, 62
                bx0 = cx - bw / 2
                by0 = num_top - 4
                dr.rounded_rectangle([bx0, by0, bx0 + bw, by0 + bh],
                                    radius=14, fill=FG)
                dr.text((cx, by0 + 2), str(daynum), font=f_num, fill=BG, anchor="mt")
                dr.text((cx, sub_top), sub, font=f_sub, fill=MID, anchor="mt")
            else:
                dr.text((cx, num_top), str(daynum), font=f_num, fill=FG, anchor="mt")
                dr.text((cx, sub_top), sub, font=f_sub, fill=MID, anchor="mt")

    rule(dr, 1178, color=FG, w=4)

    # ===================== 今日条 =====================
    f_big = font(110, True)
    dr.text((ML, 1060), str(d.day), font=f_big, fill=FG, anchor="ls")
    dw = dr.textlength(str(d.day), font=f_big)

    x2 = ML + dw + 30
    dr.text((x2, 1020), "农历" + m_cn + d_cn, font=font(42, True), fill=FG, anchor="ls")
    dr.text((x2, 1058), ganzhi + animal + "年", font=font(32), fill=MID, anchor="ls")
    dr.text((x2, 1074), "星期" + DAY_CN[d.weekday()], font=font(32), fill=MID, anchor="ls")

    # 月相
    moon_cx, moon_cy, moon_r = MR - 58, 1024, 50
    dr.ellipse([moon_cx - moon_r, moon_cy - moon_r, moon_cx + moon_r, moon_cy + moon_r],
               outline=FG, width=3)
    for yy in range(-moon_r + 4, moon_r - 3):
        span = math.sqrt(max(0.0, moon_r * moon_r - yy * yy))
        if waxing:
            a = moon_cx + span * (1 - 2 * illum)
            b = moon_cx + span
        else:
            a = moon_cx - span
            b = moon_cx - span * (1 - 2 * illum)
        if b - a >= 1:
            dr.line([(round(a), moon_cy + yy), (round(b), moon_cy + yy)], fill=70)
    dr.text((moon_cx, moon_cy + moon_r + 10), phase_name,
            font=font(32, True), fill=FG, anchor="mt")
    dr.text((moon_cx, moon_cy + moon_r + 54), f"照亮{illum*100:.0f}%",
            font=font(28), fill=MID, anchor="mt")

    # ===================== 宜忌 =====================
    yi = l.getDayYi() or []
    ji = l.getDayJi() or []
    f_lab = font(46, True)
    f_item = font(34)

    dr.text((ML, 1249), "宜", font=f_lab, fill=FG, anchor="ls")
    dr.text((ML + 60, 1249), " · ".join(yi[:5]), font=f_item, fill=FG, anchor="ls")
    dr.text((ML, 1339), "忌", font=f_lab, fill=FG, anchor="ls")
    dr.text((ML + 60, 1339), " · ".join(ji[:5]), font=f_item, fill=FG, anchor="ls")

    # 节日/节气行
    fest = l.getFestivals() or []
    other = l.getOtherFestivals() or []
    extra = " ".join(filter(None, list(fest) + list(other)))
    if jieqi:
        extra = (jieqi + "  " + extra).strip()
    if extra:
        dr.text((MR, 1461), extra, font=font(34, True), fill=FG, anchor="rs")

    rule(dr, 1491, color=LIGHT, w=1)

    # ===================== 年程 =====================
    dr.text((ML, 1571), f"{n}/{total} 天",
            font=font(46, True), fill=FG, anchor="ls")
    dr.text((ML, 1655), f"第 {wk} 周 · 已过 {pct:.1f}%",
            font=font(34), fill=MID, anchor="ls")

    rule(dr, 1690, color=FG, w=4)

    # ===================== 进度条 =====================
    fname, fdist = next_festival(d)
    bar_y, bar_h = 1722, 42
    dr.rectangle([ML, bar_y, MR, bar_y + bar_h], outline=FG, width=3)
    end = ML + 4 + round((MR - ML - 8) * pct / 100.0)
    if end > ML + 4:
        dr.rectangle([ML + 4, bar_y + 4, end, bar_y + bar_h - 4], fill=FG)
    fs = f"今日 · {fname}" if fdist == 0 else f"距 {fname} 还有 {fdist} 天"
    dr.text((MR, 1819), fs, font=font(40, True), fill=FG, anchor="rs")

    img.save(out, "PNG", optimize=True)
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--date", default=None)
    ap.add_argument("--out", default="/tmp/cal.png")
    ap.add_argument("--preview", action="store_true")
    ap.add_argument("--outdir", default="/tmp/preview")
    args = ap.parse_args()

    if args.preview:
        os.makedirs(args.outdir, exist_ok=True)
        base = datetime.strptime(args.date, "%Y-%m-%d").date() if args.date else date.today()
        for i in range(4):
            dd = base + timedelta(days=i)
            p = os.path.join(args.outdir, f"cal_{dd.isoformat()}.png")
            render(dd, p)
            print("已生成", p)
        return

    d = datetime.strptime(args.date, "%Y-%m-%d").date() if args.date else date.today()
    print("已生成", render(d, args.out))


if __name__ == "__main__":
    main()
