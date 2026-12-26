package com.duokan.calendar;

/**
 * 农历（夏历）计算核心。
 *
 * 数据来源：1900-01-31（庚子年正月初一）为基准日，之后按朔望月累积。
 * 采用经典的 "1900 年后每年农历信息表" 压缩存储方式，可覆盖 1900-2100 年。
 */
public final class LunarCalendar {

    /** 每年 19 个字段的农历信息表，索引 0..200 对应 1900..2100。 */
    private static final int[] LUNAR_INFO = {
        0x04bd8, 0x04ae0, 0x0a570, 0x054d5, 0x0d260, 0x0d950, 0x16554, 0x056a0, 0x09ad0, 0x055d2,
        0x04ae0, 0x0a5b6, 0x0a4d0, 0x0d250, 0x1d255, 0x0b540, 0x0d6a0, 0x0ada2, 0x095b0, 0x14977,
        0x04970, 0x0a4b0, 0x0b4b5, 0x06a50, 0x06d40, 0x1ab54, 0x02b60, 0x09570, 0x052f2, 0x04970,
        0x06566, 0x0d4a0, 0x0ea50, 0x06e95, 0x05ad0, 0x02b60, 0x186e3, 0x092e0, 0x1c8d7, 0x0c950,
        0x0d4a0, 0x1d8a6, 0x0b550, 0x056a0, 0x1a5b4, 0x025d0, 0x092d0, 0x0d2b2, 0x0a950, 0x0b557,
        0x06ca0, 0x0b550, 0x15355, 0x04da0, 0x0a5b0, 0x14573, 0x052b0, 0x0a9a8, 0x0e950, 0x06aa0,
        0x0aea6, 0x0ab50, 0x04b60, 0x0aae4, 0x0a570, 0x05260, 0x0f263, 0x0d950, 0x05b57, 0x056a0,
        0x096d0, 0x04dd5, 0x04ad0, 0x0a4d0, 0x0d4d4, 0x0d250, 0x0d558, 0x0b540, 0x0b6a0, 0x195a6,
        0x095b0, 0x049b0, 0x0a974, 0x0a4b0, 0x0b27a, 0x06a50, 0x06d40, 0x0af46, 0x0ab60, 0x09570,
        0x04af5, 0x04970, 0x064b0, 0x074a3, 0x0ea50, 0x06b58, 0x05ac0, 0x0ab60, 0x096d5, 0x092e0,
        0x0c960, 0x0d954, 0x0d4a0, 0x0da50, 0x07552, 0x056a0, 0x0abb7, 0x025d0, 0x092d0, 0x0cab5,
        0x0a950, 0x0b4a0, 0x0baa4, 0x0ad50, 0x055d9, 0x04ba0, 0x0a5b0, 0x15176, 0x052b0, 0x0a930,
        0x07954, 0x06aa0, 0x0ad50, 0x05b52, 0x04b60, 0x0a6e6, 0x0a4e0, 0x0d260, 0x0ea65, 0x0d530,
        0x05aa0, 0x076a3, 0x096d0, 0x04afb, 0x04ad0, 0x0a4d0, 0x1d0b6, 0x0d250, 0x0d520, 0x0dd45,
        0x0b5a0, 0x056d0, 0x055b2, 0x049b0, 0x0a577, 0x0a4b0, 0x0aa50, 0x1b255, 0x06d20, 0x0ada0,
        0x14b63, 0x09370, 0x049f8, 0x04970, 0x064b0, 0x168a6, 0x0ea50, 0x06b20, 0x1a6c4, 0x0aae0,
        0x0a2e0, 0x0d2e3, 0x0c960, 0x0d557, 0x0d4a0, 0x0da50, 0x05d55, 0x056a0, 0x0a6d0, 0x055d4,
        0x052d0, 0x0a9b8, 0x0a950, 0x0b4a0, 0x0b6a6, 0x0ad50, 0x055a0, 0x0aba4, 0x0a5b0, 0x052b0,
        0x0b273, 0x06930, 0x07337, 0x06aa0, 0x0ad50, 0x14b55, 0x04b60, 0x0a570, 0x054e4, 0x0d160,
        0x0e968, 0x0d520, 0x0daa0, 0x16aa6, 0x056d0, 0x04ae0, 0x0a9d4, 0x0a2d0, 0x0d150, 0x0f252,
        0x0d520
    };

    private static final String[] GAN = {
        "甲", "乙", "丙", "丁", "戊", "己", "庚", "辛", "壬", "癸"
    };
    private static final String[] ZHI = {
        "子", "丑", "寅", "卯", "辰", "巳", "午", "未", "申", "酉", "戌", "亥"
    };
    private static final String[] ANIMALS = {
        "鼠", "牛", "虎", "兔", "龙", "蛇", "马", "羊", "猴", "鸡", "狗", "猪"
    };
    private static final String[] MONTH_NAMES = {
        "正", "二", "三", "四", "五", "六", "七", "八", "九", "十", "冬", "腊"
    };
    private static final String[] DAY_NAMES_1 = {
        "初", "十", "廿", "三"
    };
    private static final String[] DAY_NAMES_2 = {
        "日", "一", "二", "三", "四", "五", "六", "七", "八", "九", "十"
    };
    private static final String[] WEEK_NAMES = {
        "星期日", "星期一", "星期二", "星期三", "星期四", "星期五", "星期六"
    };

    private LunarCalendar() {
    }

    /** 农历日期信息。 */
    public static final class Lunar {
        public int year;          // 农历年，如 2026
        public int month;         // 农历月，1..12
        public int day;           // 农历日，1..30
        public boolean leap;      // 是否闰月
        public int solarYear;
        public int solarMonth;
        public int solarDay;
        public int weekDay;       // 0=周日 .. 6=周六

        public String gan() {
            return GAN[(year - 4) % 10];
        }

        public String zhi() {
            return ZHI[(year - 4) % 12];
        }

        public String ganZhi() {
            return gan() + zhi();
        }

        public String animal() {
            return ANIMALS[(year - 4) % 12];
        }

        /** 农历月名，如「正月」「腊月」「闰四月」。 */
        public String monthName() {
            String m = MONTH_NAMES[month - 1] + "月";
            return leap ? "闰" + m : m;
        }

        /** 农历日名，如「初一」「十五」「廿三」。 */
        public String dayName() {
            if (day == 10) return "初十";
            if (day == 20) return "二十";
            if (day == 30) return "三十";
            return DAY_NAMES_1[(day - 1) / 10] + DAY_NAMES_2[day % 10];
        }

        public String weekName() {
            return WEEK_NAMES[weekDay];
        }
    }

    /**
     * 计算指定公历日期对应的农历。
     *
     * @param year  公历年
     * @param month 公历月，1..12
     * @param day   公历日
     */
    public static Lunar fromSolar(int year, int month, int day) {
        Lunar r = new Lunar();
        r.solarYear = year;
        r.solarMonth = month;
        r.solarDay = day;
        r.weekDay = weekday(year, month, day);

        if (year < 1900 || year > 2100) {
            return r;
        }

        // days = 0 对应农历 1900 年正月初一
        long days = daysFromBase(year, month, day);

        // 1) 定位农历年
        int yearIdx = 0;
        while (yearIdx < LUNAR_INFO.length) {
            int yd = lunarYearDays(LUNAR_INFO[yearIdx]);
            if (days < yd) {
                break;
            }
            days -= yd;
            yearIdx++;
        }
        if (yearIdx >= LUNAR_INFO.length) {
            yearIdx = LUNAR_INFO.length - 1;
        }
        int info = LUNAR_INFO[yearIdx];
        int leap = leapMonth(info);

        // 2) 定位农历月与日（闰月紧跟在同名普通月之后）
        boolean isLeap = false;
        int m = 1;
        for (; m <= 12; m++) {
            int md = monthDays(info, m);
            if (days < md) {
                break;
            }
            days -= md;
            if (leap > 0 && m == leap) {
                int ld = leapDays(info);
                if (days < ld) {
                    isLeap = true;
                    break;
                }
                days -= ld;
            }
        }
        if (m > 12) {
            m = 12;
        }

        r.year = 1900 + yearIdx;
        r.month = m;
        r.day = (int) days + 1;
        r.leap = isLeap;
        return r;
    }

    /** 某农历年的总天数。 */
    private static int lunarYearDays(int info) {
        int sum = 0;
        for (int j = 1; j <= 12; j++) {
            sum += monthDays(info, j);
        }
        sum += leapDays(info);
        return sum;
    }

    /**
     * 农历某年某月的天数。
     *
     * @param lYear  农历年
     * @param lMonth 农历月 1..12
     * @param leap   是否闰月
     */
    public static int lunarMonthDays(int lYear, int lMonth, boolean leap) {
        int idx = lYear - 1900;
        if (idx < 0 || idx >= LUNAR_INFO.length) {
            return 30;
        }
        int info = LUNAR_INFO[idx];
        if (leap && leapMonth(info) == lMonth) {
            return leapDays(info);
        }
        return monthDays(info, lMonth);
    }

    /**
     * 农历某年 1 月 1 日对应的公历星期（0=周日 .. 6=周六）。
     */
    public static int lunarNewYearWeekday(int lYear) {
        int idx = lYear - 1900;
        if (idx < 0 || idx >= LUNAR_INFO.length) {
            return 0;
        }
        // 1900 年正月初一 = 1900-01-31 = 星期二(2)
        long days = 0;
        for (int i = 0; i < idx; i++) {
            days += lunarYearDays(LUNAR_INFO[i]);
        }
        return (int) ((days + 2) % 7);
    }

    /**
     * 农历某年某月 1 日是星期几（1=周一 .. 7=周日），与国内日历习惯一致。
     */
    public static int lunarMonthFirstWeekday(int lYear, int lMonth, boolean leap) {
        int infoIdx = lYear - 1900;
        if (infoIdx < 0 || infoIdx >= LUNAR_INFO.length) {
            return 1;
        }
        int info = LUNAR_INFO[infoIdx];
        long offset = 0;
        for (int j = 1; j < lMonth; j++) {
            offset += monthDays(info, j);
        }
        if (leapMonth(info) == lMonth && leapMonth(info) != 0) {
            // 闰月排在同名普通月之后，不影响本月起点
        }
        int weekday = (int) ((lunarNewYearWeekday(lYear) + offset) % 7);
        return weekday == 0 ? 7 : weekday;
    }

    /** 该农历年的闰月月份，0 表示无闰月。 */
    public static int leapMonthOf(int lYear) {
        int idx = lYear - 1900;
        if (idx < 0 || idx >= LUNAR_INFO.length) {
            return 0;
        }
        return leapMonth(LUNAR_INFO[idx]);
    }

    /** 该农历年的闰月月份，0 表示无闰月。 */
    private static int leapMonth(int info) {
        return info & 0xf;
    }

    /** 该农历年闰月的天数。 */
    private static int leapDays(int info) {
        if (leapMonth(info) == 0) {
            return 0;
        }
        return (info & 0x10000) != 0 ? 30 : 29;
    }

    /** 该农历年第 month 个普通月的天数。 */
    private static int monthDays(int info, int month) {
        return (info & (0x10000 >> month)) != 0 ? 30 : 29;
    }

    /** 该农历年是否为闰年。 */
    private static boolean isLeapYear(int info) {
        return (info & 0xf) != 0;
    }

    /** 从 1900-01-31 到目标日期的天数差。 */
    private static long daysFromBase(int y, int m, int d) {
        long total = 0;
        for (int yy = 1900; yy < y; yy++) {
            total += isSolarLeap(yy) ? 366 : 365;
        }
        for (int mm = 1; mm < m; mm++) {
            total += solarMonthDays(y, mm);
        }
        total += d - 31;   // 1900-01-31 是农历 1900 年正月初一
        return total;
    }

    private static int solarMonthDays(int y, int m) {
        switch (m) {
            case 1: case 3: case 5: case 7: case 8: case 10: case 12:
                return 31;
            case 4: case 6: case 9: case 11:
                return 30;
            default:
                return isSolarLeap(y) ? 29 : 28;
        }
    }

    private static boolean isSolarLeap(int y) {
        return (y % 4 == 0 && y % 100 != 0) || y % 400 == 0;
    }

    /** 蔡勒公式求星期，0=周日。 */
    private static int weekday(int y, int m, int d) {
        if (m < 3) {
            m += 12;
            y--;
        }
        int c = y / 100;
        int yy = y % 100;
        int w = (yy + yy / 4 + c / 4 - 2 * c + 26 * (m + 1) / 10 + d - 1) % 7;
        return (w + 7) % 7;
    }
}
