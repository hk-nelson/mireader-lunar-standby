#!/usr/bin/env python3
"""
Python 端「数据预言机」：输出 Java 端必须 1:1 复刻的每一个渲染字段。

用途：
  1. 锁定每个字段的口径（哪个 API、哪种 sect）
  2. 与 Java 端输出逐字段比对，作为交叉验证基准

用法：
  python3 oracle.py 2026-12-26
  python3 oracle.py 2026-12-26 --range 400    # 连续 400 天
"""
import argparse
import datetime
import json
import math
import sys

# 允许在非标准安装位置找到 lunar_python（例如 pip --user）
import site, glob, os
for _p in (site.getusersitepackages() if hasattr(site, "getusersitepackages") else []):
    if _p and os.path.isdir(_p) and _p not in sys.path:
        sys.path.append(_p)

from lunar_python import Solar
from lunar_python.Lunar import Lunar
from lunar_python.LunarYear import LunarYear


# ------------------------------------------------------------------
# 月相
# ------------------------------------------------------------------
def moon_phase(d: datetime.date):
    ref = datetime.datetime(2000, 1, 6, 18, 14)
    days = (datetime.datetime(d.year, d.month, d.day, 12) - ref).total_seconds() / 86400.0
    phase = (days % 29.530588853) / 29.530588853
    illum = (1 - math.cos(2 * math.pi * phase)) / 2
    waxing = phase < 0.5
    names = ["新月", "蛾眉月", "上弦月", "盈凸月", "满月", "亏凸月", "下弦月", "残月"]
    idx = int((phase * 8) + 0.5) % 8
    return illum, names[idx], waxing


# ------------------------------------------------------------------
# 节气日期表（与 export_assets.py 同口径）
# ------------------------------------------------------------------
SOLAR_TERMS = ["小寒", "大寒", "立春", "雨水", "惊蛰", "春分",
               "清明", "谷雨", "立夏", "小满", "芒种", "夏至",
               "小暑", "大暑", "立秋", "处暑", "白露", "秋分",
               "寒露", "霜降", "立冬", "小雪", "大雪", "冬至"]

# JIE_QI_IN_USE 中偶数位（index 0,2,4,...）是「节」
JIE_NAMES = ["大雪", "小寒", "立春", "惊蛰", "清明", "立夏",
             "芒种", "小暑", "立秋", "白露", "寒露", "立冬"]

_TERM_CACHE = {}


def term_table(year):
    """返回 {节气名: (month, day)}，公历顺序 24 个。"""
    if year in _TERM_CACHE:
        return _TERM_CACHE[year]
    ly = LunarYear.fromYear(year)
    jqs = ly.getJieQiJulianDays()
    tbl = {}
    for i, name in enumerate(Lunar.JIE_QI_IN_USE):
        s = Solar.fromJulianDay(jqs[i])
        tbl[name] = (s.getMonth(), s.getDay())
    _TERM_CACHE[year] = tbl
    return tbl


def jie_date(year, name):
    """某年某「节」的公历 (m, d)。跨年段用上年大雪。"""
    tbl = term_table(year)
    return tbl[name]


# ------------------------------------------------------------------
# 月干支（严格复刻 Lunar.__computeMonth 的 sect=1 口径）
# ------------------------------------------------------------------
def month_gan_zhi(d: datetime.date):
    """lunar_python getMonthInGanZhi()（sect=1 用这个）。"""
    l = Solar.fromYmd(d.year, d.month, d.day).getLunar()
    return l.getMonthInGanZhi()


def year_gan_zhi(d: datetime.date):
    l = Solar.fromYmd(d.year, d.month, d.day).getLunar()
    return l.getYearInGanZhi(), l.getYearShengXiao()


def day_gan_zhi(d: datetime.date):
    l = Solar.fromYmd(d.year, d.month, d.day).getLunar()
    return l.getDayInGanZhi()


# ------------------------------------------------------------------
# 节日
# ------------------------------------------------------------------
def festivals(d: datetime.date):
    l = Solar.fromYmd(d.year, d.month, d.day).getLunar()
    return (l.getFestivals() or []) + (l.getOtherFestivals() or [])


def next_festival(d: datetime.date):
    """复刻 mireader_cal_design.py 的 next_festival()。"""
    SOLAR_FESTIVALS = [
        ("元旦", 1, 1), ("情人节", 2, 14), ("妇女节", 3, 8), ("劳动节", 5, 1),
        ("儿童节", 6, 1), ("建党节", 7, 1), ("建军节", 8, 1), ("教师节", 9, 10),
        ("国庆节", 10, 1), ("万圣夜", 10, 31), ("平安夜", 12, 24),
    ]
    LUNAR_FESTIVALS = [
        ("春节", 1, 1), ("元宵", 1, 15), ("上巳", 3, 3), ("清明", 4, 5),
        ("端午", 5, 5), ("七夕", 7, 7), ("中元", 7, 15), ("中秋", 8, 15),
        ("重阳", 9, 9), ("下元", 10, 15), ("冬至", 12, 22), ("腊八", 12, 8),
    ]
    best = None
    for name, m, dd in SOLAR_FESTIVALS:
        for y in (d.year, d.year + 1):
            try:
                tgt = datetime.date(y, m, dd)
            except ValueError:
                continue
            delta = (tgt - d).days
            if delta >= 0 and (best is None or delta < best[1]):
                best = (name, delta)
    for name, m, dd in LUNAR_FESTIVALS:
        for y in (d.year, d.year + 1):
            try:
                sol = Lunar.fromYmd(y, m, dd).getSolar()
                tgt = datetime.date(sol.getYear(), sol.getMonth(), sol.getDay())
            except Exception:
                continue
            delta = (tgt - d).days
            if delta >= 0 and (best is None or delta < best[1]):
                best = (name, delta)
    return best or ("元旦", 0)


# ------------------------------------------------------------------
# 完整字段
# ------------------------------------------------------------------
def dump(d: datetime.date):
    l = Solar.fromYmd(d.year, d.month, d.day).getLunar()
    illum, phase_name, waxing = moon_phase(d)
    fest = festivals(d)
    nf_name, nf_dist = next_festival(d)
    yi = l.getDayYi() or []
    ji = l.getDayJi() or []
    return {
        "date": d.isoformat(),
        "solarYear": d.year,
        "solarMonth": d.month,
        "solarDay": d.day,
        "weekDay": d.weekday(),          # 0=周一..6=周日
        "isoWeek": d.isocalendar()[1],
        "lunarMonthCn": l.getMonthInChinese() + "月",
        "lunarDayCn": l.getDayInChinese(),
        "yearGanZhi": l.getYearInGanZhi(),
        "animal": l.getYearShengXiao(),
        "monthGanZhi": l.getMonthInGanZhi(),
        "dayGanZhi": l.getDayInGanZhi(),
        "jieqi": l.getJieQi() or "",
        "festivals": fest,
        "yi": yi[:4],
        "ji": ji[:4],
        "yiFull": yi,
        "jiFull": ji,
        "moonIllum": round(illum, 4),
        "moonName": phase_name,
        "waxing": waxing,
        "nextFestival": nf_name,
        "nextFestivalDays": nf_dist,
        "dayOfYear": d.timetuple().tm_yday,
        "daysInYear": 365 + (1 if _is_leap(d.year) else 0),
    }


def _is_leap(y):
    return (y % 4 == 0 and y % 100 != 0) or y % 400 == 0


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("date", nargs="?", default="2026-12-26")
    ap.add_argument("--range", type=int, default=0)
    ap.add_argument("--out", default=None)
    args = ap.parse_args()

    if args.range:
        d0 = datetime.date.fromisoformat(args.date)
        out = []
        for i in range(args.range):
            out.append(dump(d0 + datetime.timedelta(days=i)))
        txt = json.dumps(out, ensure_ascii=False, indent=1)
    else:
        txt = json.dumps(dump(datetime.date.fromisoformat(args.date)),
                         ensure_ascii=False, indent=1)
    if args.out:
        with open(args.out, "w", encoding="utf-8") as f:
            f.write(txt)
        print("已写出", args.out)
    else:
        print(txt)


if __name__ == "__main__":
    main()
