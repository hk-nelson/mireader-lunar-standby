package com.duokan.calendar;

/**
 * 干支计算。
 *
 * 日干支：按儒略日偏移直接算，与 lunar_python 的 Lunar.__computeDay 一致
 *        （offset = julianDay(当日中午) - 11；干 = offset%10，支 = offset%12）。
 *
 * 月干支：不在这里算。lunar_python 的口径是「节气月」，手推易错，
 *        改由 TermData.monthGanZhi() 查预生成的分段表。
 */
public class GanZhi {

    public static final String GAN = "甲乙丙丁戊己庚辛壬癸";
    public static final String ZHI = "子丑寅卯辰巳午未申酉戌亥";

    /** 公历日期转儒略日（整数，UT 午夜）。 */
    public static long julianDay(int y, int m, int d) {
        int a = (14 - m) / 12;
        int yy = y + 4800 - a;
        int mm = m + 12 * a - 3;
        return d + (153 * mm + 2) / 5 + 365 * yy + yy / 4 - yy / 100 + yy / 400 - 32045;
    }

    /** 日干支，如「甲戌」。 */
    public static String dayGanZhi(int y, int m, int d) {
        long jd = julianDay(y, m, d);
        long offset = jd - 11;
        int gan = (int) (((offset % 10) + 10) % 10);
        int zhi = (int) (((offset % 12) + 12) % 12);
        return "" + GAN.charAt(gan) + ZHI.charAt(zhi);
    }

    /**
     * 干支 -> 0..59 索引（甲子=0）。
     * 与 lunar_python 的 LunarUtil.getJiaZiIndex 一致。
     */
    public static int jiaZiIndex(String ganzhi) {
        if (ganzhi == null || ganzhi.length() < 2) return 0;
        char g = ganzhi.charAt(0);
        char z = ganzhi.charAt(1);
        int gi = GAN.indexOf(g);
        int zi = ZHI.indexOf(z);
        if (gi < 0 || zi < 0) return 0;
        for (int i = 0; i < 60; i++) {
            if (GAN.charAt(i % 10) == g && ZHI.charAt(i % 12) == z) return i;
        }
        return 0;
    }

    /** 0..59 索引 -> 干支字符串。 */
    public static String ganZhiOf(int index) {
        int i = ((index % 60) + 60) % 60;
        return "" + GAN.charAt(i % 10) + ZHI.charAt(i % 12);
    }

    /** 年干支（以农历年为准，与 LunarCalendar 一致）。 */
    public static String yearGanZhi(int lunarYear) {
        int g = ((lunarYear - 4) % 10 + 10) % 10;
        int z = ((lunarYear - 4) % 12 + 12) % 12;
        return "" + GAN.charAt(g) + ZHI.charAt(z);
    }

    /** 生肖（按农历年）。 */
    public static String animal(int lunarYear) {
        int z = ((lunarYear - 4) % 12 + 12) % 12;
        return "鼠牛虎兔龙蛇马羊猴鸡狗猪".substring(z, z + 1);
    }
}
