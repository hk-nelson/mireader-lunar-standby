package com.duokan.calendar;

import android.content.Context;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

/**
 * 节日查询与倒计时。
 *
 * 「当天节日」口径与 lunar_python 的 Lunar.getFestivals() +
 * getOtherFestivals() 一致：
 *   - 农历节日表 FF（春节、元宵节…）
 *   - 其它农历节日表 OF（人日、谷日…）
 *   - 除夕：农历 12 月且日 >= 29，且次年不是正月初一
 *   - 公历节日表 SF2（元旦节、国庆节…）
 *
 * 「下一个节日倒计时」口径与 mireader_cal_design.py 的 next_festival() 一致：
 *   公历节日表 LF/SF（硬编码 11 + 12 个）优先，其次农历节日。
 */
public class Festivals {

    /** 倒计时用的农历节日表（名, 农历月, 日）——与 Python 版 FESTIVALS 一致。 */
    private static final String[][] COUNTDOWN_LUNAR = {
            {"春节", "1", "1"}, {"元宵", "1", "15"}, {"上巳", "3", "3"}, {"清明", "4", "5"},
            {"端午", "5", "5"}, {"七夕", "7", "7"}, {"中元", "7", "15"}, {"中秋", "8", "15"},
            {"重阳", "9", "9"}, {"下元", "10", "15"}, {"冬至", "12", "22"}, {"腊八", "12", "8"},
    };

    /** 倒计时用的公历节日表（名, 月, 日）——与 Python 版 SOLAR_FESTIVALS 一致。 */
    private static final String[][] COUNTDOWN_SOLAR = {
            {"元旦", "1", "1"}, {"情人节", "2", "14"}, {"妇女节", "3", "8"}, {"劳动节", "5", "1"},
            {"儿童节", "6", "1"}, {"建党节", "7", "1"}, {"建军节", "8", "1"}, {"教师节", "9", "10"},
            {"国庆节", "10", "1"}, {"万圣夜", "10", "31"}, {"平安夜", "12", "24"},
    };

    /**
     * 当天的节日名列表（可为多个，如「春节」+「接神日」）。
     *
     * @param lunarYear 农历年
     * @param lunarMonth 农历月
     * @param lunarDay 农历日
     * @param leap 是否闰月
     */
    public static List<String> ofDay(Context ctx, int solarYear, int solarMonth, int solarDay,
                                     int lunarYear, int lunarMonth, int lunarDay, boolean leap) {
        List<String> out = new ArrayList<String>();
        // 闰月不查节日表（lunar_python 对闰月用负月份号，表里查不到）
        int lm = leap ? -lunarMonth : lunarMonth;

        String f = TermData.lunarFestival(ctx, lm, lunarDay);
        if (f != null && f.length() > 0) {
            out.add(f);
        }
        // 除夕：农历 12 月且日 >= 29，且次年不是正月初一
        if (lm == 12 && lunarDay >= 29) {
            boolean isNewYear = isChineseNewYear(lunarYear + 1, solarYear, solarMonth, solarDay);
            if (!isNewYear) {
                out.add("除夕");
            }
        }
        List<String> other = TermData.otherFestivals(ctx, lm, lunarDay);
        for (String o : other) {
            out.add(o);
        }
        String sf = TermData.solarFestival(ctx, solarMonth, solarDay);
        if (sf != null && sf.length() > 0) {
            out.add(sf);
        }
        return out;
    }

    /** 判断给定公历日期是否为某农历年的正月初一。 */
    private static boolean isChineseNewYear(int lunarYear, int solarYear, int solarMonth, int solarDay) {
        LunarCalendar.Lunar lu = LunarCalendar.fromSolar(solarYear, solarMonth, solarDay);
        return lu.year == lunarYear && lu.month == 1 && lu.day == 1 && !lu.leap;
    }

    /**
     * 下一个节日（名, 距离天数）。
     *
     * 与 mireader_cal_design.py 的 next_festival() 逐字对应：
     *   公历节日先扫（年份 d.year 与 d.year+1），再扫农历节日；
     *   取距离最小且 >= 0 的。
     */
    public static String[] nextFestival(Context ctx, int year, int month, int day) {
        int bestDays = Integer.MAX_VALUE;
        String bestName = null;

        for (String[] f : COUNTDOWN_SOLAR) {
            for (int y = year; y <= year + 1; y++) {
                int delta = daysTo(y, Integer.parseInt(f[1]), Integer.parseInt(f[2]),
                        year, month, day);
                if (delta >= 0 && delta < bestDays) {
                    bestDays = delta;
                    bestName = f[0];
                }
            }
        }
        for (String[] f : COUNTDOWN_LUNAR) {
            for (int y = year; y <= year + 1; y++) {
                int[] solar = lunarToSolar(y, Integer.parseInt(f[1]), Integer.parseInt(f[2]));
                if (solar == null) continue;
                int delta = daysTo(solar[0], solar[1], solar[2], year, month, day);
                if (delta >= 0 && delta < bestDays) {
                    bestDays = delta;
                    bestName = f[0];
                }
            }
        }
        if (bestName == null) return new String[]{"元旦", "0"};
        return new String[]{bestName, String.valueOf(bestDays)};
    }

    /** 目标公历日 - 当前公历日的天数差。 */
    private static int daysTo(int ty, int tm, int td, int y, int m, int d) {
        Calendar a = Calendar.getInstance();
        a.clear();
        a.set(y, m - 1, d);
        Calendar b = Calendar.getInstance();
        b.clear();
        b.set(ty, tm - 1, td);
        long diff = b.getTimeInMillis() - a.getTimeInMillis();
        return (int) (diff / 86400000L);
    }

    /**
     * 农历日期 -> 公历日期。
     *
     * 农历某月 1 日对应的公历日，可用 LunarCalendar 反查：
     * 农历年 Y 的正月初一一定落在公历 1/21 ~ 2/20，
     * 先定位正月初一，再累加农历日偏移。
     */
    private static int[] lunarToSolar(int lunarYear, int lunarMonth, int lunarDay) {
        // 1) 找农历年 lunarYear 的正月初一对应的公历日
        int newYearSolarY = -1, newYearSolarM = -1, newYearSolarD = -1;
        for (int sy = lunarYear - 1; sy <= lunarYear + 1 && newYearSolarY < 0; sy++) {
            for (int m = 1; m <= 2; m++) {
                int maxDay = (m == 1) ? 31 : 29;
                for (int d = 1; d <= maxDay; d++) {
                    LunarCalendar.Lunar lu = LunarCalendar.fromSolar(sy, m, d);
                    if (lu.year == lunarYear && lu.month == 1 && lu.day == 1 && !lu.leap) {
                        newYearSolarY = sy;
                        newYearSolarM = m;
                        newYearSolarD = d;
                        break;
                    }
                }
                if (newYearSolarY > 0) break;
            }
        }
        if (newYearSolarY < 0) return null;

        // 2) 从正月初一往后加「目标农历日在该农历年中的序号 - 1」天
        int offset = 0;
        int leapMonth = LunarCalendar.leapMonthOf(lunarYear);
        for (int lm = 1; lm < lunarMonth; lm++) {
            offset += LunarCalendar.lunarMonthDays(lunarYear, lm, false);
            // 若该年有闰 lm 月且位于目标月之前，也要算上闰月
            if (leapMonth == lm) {
                offset += LunarCalendar.lunarMonthDays(lunarYear, lm, true);
            }
        }
        offset += lunarDay - 1;

        Calendar c = Calendar.getInstance();
        c.clear();
        c.set(newYearSolarY, newYearSolarM - 1, newYearSolarD);
        c.add(Calendar.DAY_OF_YEAR, offset);
        return new int[]{c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH)};
    }

    private static int[] daysInMonth(int y, int m) {
        switch (m) {
            case 1: case 3: case 5: case 7: case 8: case 10: case 12:
                return new int[]{31};
            case 4: case 6: case 9: case 11:
                return new int[]{30};
            default:
                return new int[]{(y % 4 == 0 && y % 100 != 0) || y % 400 == 0 ? 29 : 28};
        }
    }
}
