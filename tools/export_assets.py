#!/usr/bin/env python3
"""
导出设备端日历 App 所需的静态资源：

1. 字体子集：PingFang SC Regular + Medium，只保留日历可能用到的字符
2. 宜忌表：lunar_python 的 DAY_YI_JI 紧凑串（34KB）
3. 节气表：24 节气名 + 公历日期算法参数
4. 节日表：农历节日 + 公历节日 + 倒计时计算所需数据

输出到 app/assets/：
  font_regular.otf
  font_medium.otf
  data_yiji.txt     (宜忌表)
  data_terms.txt    (节气表)

用法：python3 export_assets.py
"""
import os
import re
import site
import sys

# 允许在非标准安装位置找到 lunar_python（例如 pip --user）
for _p in ([site.getusersitepackages()] if hasattr(site, "getusersitepackages") else []):
    if _p and os.path.isdir(_p) and _p not in sys.path:
        sys.path.append(_p)

BASE = os.path.dirname(os.path.abspath(__file__))
ASSETS = os.path.join(BASE, "..", "app", "assets")
PINGFANG = os.environ.get("MIREADER_PINGFANG", "") or (
    "/System/Library/AssetsV2/com_apple_MobileAsset_Font8/"
    "86ba2c91f017a3749571a82f2c6d890ac7ffb2fb.asset/AssetData/PingFang.ttc")

# 农历月份名（不含"月"）
MONTH_NAMES = ["正", "二", "三", "四", "五", "六",
                "七", "八", "九", "十", "冬", "腊"]

# 全部可能的节气名
SOLAR_TERMS = ["小寒", "大寒", "立春", "雨水", "惊蛰", "春分",
               "清明", "谷雨", "立夏", "小满", "芒种", "夏至",
               "小暑", "大暑", "立秋", "处暑", "白露", "秋分",
               "寒露", "霜降", "立冬", "小雪", "大雪", "冬至"]

# 生肖
ANIMALS = ["鼠", "牛", "虎", "兔", "龙", "蛇",
            "马", "羊", "猴", "鸡", "狗", "猪"]

# 宜忌全词库（从 lunar_python 提取）
YI_JI_WORDS = [
    "祭祀", "祈福", "求嗣", "开光", "塑绘", "齐醮", "出行", "交易", "订盟",
    "纳财", "开市", "纳畜", "入学", "修造", "动土", "上梁", "安床", "栽种",
    "破土", "移徙", "入宅", "入殓", "安葬", "立碑", "嫁娶", "娶亲", "会友",
    "交易", "纳财", "开仓", "放债", "拆卸", "修整", "整手足甲", "沐浴",
    "理发", "扫舍", "整屋", "造畜稠", "掘井", "开池", "补垣", "竖柱",
    "上梁", "修造", "动土", "破土", "安床", "栽种", "牧养", "纳畜",
    "祈福", "求嗣", "嫁娶", "安床", "剃头", "理发", "沐浴", "入殓", "赴任",
    "出行", "移徙", "安葬", "开市", "出火", "嫁娶", "修造", "动土", "拆卸",
    "入宅", "造畜稠", "开池", "掘井", "栽种", "安床", "竖柱", "上梁",
    "置产", "破土", "塑绘", "解除", "拆卸", "修造", "求嗣", "订盟", "纳采",
    "纳财", "开市", "交易", "纳畜", "安床", "嫁娶", "入宅", "移徙", "出行",
    "安葬", "赴任", "入殓", "理发", "沐浴", "修整", "扫舍", "整手足甲",
    "开光", "祈福", "祭祀", "齐醮", "造庙", "开市", "立券", "交易", "纳财",
    "嫁娶", "冠笄", "安床", "入宅", "移徙", "出行", "赴任", "取财", "立券",
    "会友", "贸易", "结网", "入学", "修造", "竖柱", "上梁", "开仓",
]

# 农历节日
LUNAR_FESTIVALS = [
    ("春节", 1, 1), ("元宵", 1, 15), ("上巳", 3, 3), ("清明", 4, 5),
    ("端午", 5, 5), ("七夕", 7, 7), ("中元", 7, 15), ("中秋", 8, 15),
    ("重阳", 9, 9), ("下元", 10, 15), ("冬至", 12, 22), ("腊八", 12, 8),
]

# 公历节日
SOLAR_FESTIVALS = [
    ("元旦", 1, 1), ("情人节", 2, 14), ("妇女节", 3, 8), ("植树节", 3, 12),
    ("劳动节", 5, 1), ("青年节", 5, 4), ("儿童节", 6, 1), ("建党节", 7, 1),
    ("建军节", 8, 1), ("教师节", 9, 10), ("国庆节", 10, 1), ("万圣夜", 10, 31),
    ("平安夜", 12, 24), ("圣诞节", 12, 25),
]

# 报头/正文可能用到的其它字
EXTRA = ("距离还有天第周次年月日时分秒今明昨一年份已过百分之"
         "公元星期春夏秋冬雨雪风雷电雾霜露冰雹小满芒种大暑处暑"
         "立秋白露秋分寒露霜降立冬小雪大雪冬至小寒大寒立春雨水惊蛰"
         "春分清明谷雨立夏夏至下元腊八除夕圣诞万圣夜平安夜元旦"
         "情人节妇女节植树节劳动节青年节儿童节建党节建军节教师节"
         "国庆节上巳七夕中元重阳正月初一十五廿三廿四廿五廿六廿七"
         "廿八廿九三十初十十一十二廿二初九初八初七初六初五初四"
         "初三初二初一初三十廿月冬腊闰生肖鼠牛虎兔龙蛇马羊猴鸡狗猪"
         "丙子癸亥甲戌癸酉壬申辛未庚午己巳戊辰丁卯丙寅乙丑甲子"
         "乙亥甲戌癸酉壬申辛未庚午己巳戊辰丁卯丙寅乙丑甲子癸亥"
         "壬戌辛酉庚申己未戊午丁巳丙辰乙卯甲寅癸丑壬子辛亥庚戌"
         "己酉戊申丁未丙午乙巳甲辰癸卯壬寅辛丑庚子癸亥戊戌"
         "诸事不宜无宜忌动土出行修造祭祀祈福求嗣安床栽种移徙入宅"
         "安葬赴任入殓嫁娶开市纳财订盟纳采开光塑绘解除拆卸造畜稠"
         "掘井开池竖柱上梁置产破土沐浴理发整手足甲扫舍整屋"
         "第一二三四五六七八九十零百千万年月日周甲乙丙丁戊己庚辛壬癸"
         "子丑寅卯辰巳午未申酉戌亥黑白红青黄绿紫蓝橙粉灰棕"
         "今天是农历公历干支生肖年月号星期几周次年度进度条"
         "距离春节还有距距除夕庆贺新春喜气福禄寿喜财旺顺安康乐"
         "喜气洋洋年年有余万事如意吉祥平安健康长寿富贵荣华")


def collect_chars():
    cs = set("0123456789")
    cs |= set("abcdefghijklmnopqrstuvwxyz")
    cs |= set(".·:/%+-—、，。：；！？（）()《》〈〉【】[]{}　 ")
    for m in MONTH_NAMES:
        cs |= set(m)
    for s in SOLAR_TERMS:
        cs |= set(s)
    for a in ANIMALS:
        cs |= set(a)
    for w in YI_JI_WORDS:
        cs |= set(w)
    for n, _, _ in LUNAR_FESTIVALS + SOLAR_FESTIVALS:
        cs |= set(n)
    cs |= set(EXTRA)
    # 干支 60 甲子
    gz = "甲乙丙丁戊己庚辛壬癸子丑寅卯辰巳午未申酉戌亥"
    cs |= set(gz)
    # 农历日名
    cs |= set("初一初二初三初四初五初六初七初八初九初十"
              "十一十二十三十四十五十六十七十八十九二十"
              "廿一廿二廿三廿四廿五廿六廿七廿八廿九三十")
    # 全部宜忌词库里的字
    from lunar_python.util.LunarUtil import LunarUtil
    raw = LunarUtil._LunarUtil__DAY_YI_JI
    cs |= set(re.findall(r'[\u4e00-\u9fff]', raw))
    cs |= set(re.findall(r'[\u4e00-\u9fff]', "".join(
        LunarUtil._LunarUtil__YI_JI)))
    return {c for c in cs if c.strip() or c == " "}


def export_fonts():
    from fontTools.ttLib import TTCollection
    from fontTools.subset import Subsetter, Options
    os.makedirs(ASSETS, exist_ok=True)
    chars = collect_chars()
    print("字符集大小:", len(chars))
    coll = TTCollection(PINGFANG)
    text = "".join(sorted(chars))
    for idx, name in [(3, "Regular"), (7, "Medium")]:
        f = coll.fonts[idx]
        opts = Options()
        opts.set(layout_features=[], notdef_outline=True, recalc_bounds=True,
                 drop_tables=[], name_IDs=["*"])
        ss = Subsetter(options=opts)
        ss.populate(text=text)
        ss.subset(f)
        path = os.path.join(ASSETS, "font_%s.otf" % name.lower())
        f.save(path)
        print("  %s -> %s (%.1f KB)" % (name, path, os.path.getsize(path) / 1024))


def export_data():
    from lunar_python.util.LunarUtil import LunarUtil
    from lunar_python.Lunar import Lunar
    from lunar_python.LunarYear import LunarYear
    from lunar_python.Solar import Solar
    os.makedirs(ASSETS, exist_ok=True)

    day = LunarUtil._LunarUtil__DAY_YI_JI
    words = LunarUtil._LunarUtil__YI_JI
    # 词库用 \nW= 前缀追加在表串后面，Java 端按 "|" 分隔读取
    body = day + "\nW=" + "|".join(words)
    with open(os.path.join(ASSETS, "data_yiji.txt"), "w", encoding="utf-8") as f:
        f.write(body)
    print("  宜忌表 -> data_yiji.txt (%d bytes, %d 词)" % (len(body), len(words)))
    # 节气日期 + 节气月干支（2026-2075），一次性生成
    # TD: 每年 24 节气日期（公历顺序 MMDD）
    # MG: 每年 13 段月干支分段：
    #     第 1 段 = 该年 1 月 1 日起（承接上一年最后一个节）
    #     第 2..13 段 = 12 个「节」当日起（节日期可能落在次年 1 月）
    JIE = ["小寒", "立春", "惊蛰", "清明", "立夏", "芒种",
           "小暑", "立秋", "白露", "寒露", "立冬", "大雪"]
    TERM_YEARS = range(2026, 2076)
    term_lines = []
    mgz_lines = []
    for y in TERM_YEARS:
        ly = LunarYear.fromYear(y)
        jqs = ly.getJieQiJulianDays()
        tbl = {}
        for i, name in enumerate(Lunar.JIE_QI_IN_USE):
            s = Solar.fromJulianDay(jqs[i])
            tbl[name] = (s.getMonth(), s.getDay())

        # 24 节气（按公历顺序：小寒 大寒 立春 雨水 ... 冬至）
        dparts = []
        for name in SOLAR_TERMS:
            m, dd = tbl[name]
            dparts.append("%02d%02d" % (m, dd))
        term_lines.append("Y%d=%s" % (y, ",".join(dparts)))

        # 月干支分段：13 段
        #   seg[0]  : 01-01 起（该日实际月干支，承接上一年最后一个节）
        #   seg[i]  : 第 i 个「节」当日起（该节当天的月干支）
        segs = []
        segs.append(Solar.fromYmd(y, 1, 1).getLunar().getMonthInGanZhi())
        for name in JIE:
            m, dd = tbl[name]
            segs.append(Solar.fromYmd(y, m, dd).getLunar().getMonthInGanZhi())
        mgz_lines.append("Y%d=%s" % (y, ",".join(segs)))

    # 节气 + 节日 + 月名 + 生肖
    lines = []
    lines.append("T=" + "|".join(SOLAR_TERMS))
    lines.append("M=" + "|".join(MONTH_NAMES))
    lines.append("A=" + "|".join(ANIMALS))
    lines.append("J=" + "|".join(JIE))
    lines.append("LF=" + "|".join("%s,%d,%d" % x for x in LUNAR_FESTIVALS))
    lines.append("SF=" + "|".join("%s,%d,%d" % x for x in SOLAR_FESTIVALS))
    lines.append("TD=" + "|".join(term_lines))
    lines.append("MG=" + "|".join(mgz_lines))

    # lunar_python 的农历节日表（FESTIVAL: 月-日 -> 节日名）
    lines.append("FF=" + "|".join(
        "%s,%s" % (k, v) for k, v in sorted(LunarUtil.FESTIVAL.items())))
    # lunar_python 的其它农历节日表（OTHER_FESTIVAL: 月-日 -> [节日名, ...]）
    lines.append("OF=" + "|".join(
        "%s,%s" % (k, ",".join(v))
        for k, v in sorted(LunarUtil.OTHER_FESTIVAL.items())))
    # 公历节日（Solar 侧）：SolarUtil.FESTIVAL
    try:
        from lunar_python.util.SolarUtil import SolarUtil
        sfest = SolarUtil.FESTIVAL
    except Exception:
        sfest = {}
    lines.append("SF2=" + "|".join(
        "%s,%s" % (k, v) for k, v in sorted(sfest.items())))

    body = "\n".join(lines)
    with open(os.path.join(ASSETS, "data_terms.txt"), "w", encoding="utf-8") as f:
        f.write(body)
    print("  节气/节日表 -> data_terms.txt (%d bytes)" % len(body))


if __name__ == "__main__":
    export_fonts()
    export_data()
    print("完成")
