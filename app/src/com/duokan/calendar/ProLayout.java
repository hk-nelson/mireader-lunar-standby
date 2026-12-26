package com.duokan.calendar;

import android.content.Context;

import java.util.ArrayList;
import java.util.List;

/**
 * Pro 版深色息屏日历的**版面逻辑**（平台无关）。
 *
 * 与 ~/.hermes/scripts/mireader_cal_design.py 的 --dark --pro 输出逐项对齐。
 * 绘制通过 Painter 接口交给平台实现（Android Canvas / 桌面 Java2D）。
 *
 * 版面结构：
 *   1. 报头    右上：月份大字 / 年份干支生肖 / 农历 / 周数 / 节气（左上留白给系统日期层）
 *   2. 月历网格 七列，日期数字 + 下方完整农历，今天反白
 *   3. 今日条  大日号 + 农历 + 干支 + 节气 + 右侧月相
 *   4. 宜忌    择日吉凶
 *   5. 年程    第 N 天 + 进度条 + 下一个节日倒计时
 */
public final class ProLayout {

    // ---------- 基准坐标系 ----------
    public static final float BASE_W = 758f;
    public static final float BASE_H = 1024f;

    // ---------- 深色主题（与 Python DARK 完全一致）----------
    public static final int BG = 12;
    public static final int FG = 245;
    public static final int MID = 150;
    public static final int LIGHT = 78;
    /**
     * 格内农历小字的灰度。
     *
     * v9 修正：曾改成 SUB=190，想让农历"更亮"。
     * 但真机对比证明 v8 的 MID=150 本来就够读（农历段 5810 像素、
     * 灰度中位 138，黑底 BG=12 上清晰可辨），而提亮 + 压缩 gap
     * 反而让数字和农历挤成一团。
     * 所以农历回到 MID=150，SUB 常量保留但不再用于格内农历。
     */
    public static final int SUB = 190;

    public static final String[] MONTH_CN = {
            "一", "二", "三", "四", "五", "六",
            "七", "八", "九", "十", "十一", "十二"
    };
    public static final String[] DAY_CN = {"一", "二", "三", "四", "五", "六", "日"};

    // ---------- 月历几何（2026-12-26 定稿）----------
    public static final float M = 46f;
    public static final float RIGHT = BASE_W - M;                // 712
    public static final float WD_TOP = 286f;                    // 星期标题文字顶
    public static final float WD_TITLE_H = 25f;
    public static final float WD_BOTTOM = WD_TOP + WD_TITLE_H;   // 311
    public static final float GB_LIMIT = 640f;                   // 末行下方横线

    // ---------- 左上角日期区 ----------
    //
    // 2026-12-26 决策：**左上角不画任何内容，保持 v8 原样的纯留白。**
    //
    // 背景：曾尝试过「路线 A —— 自绘左上角日期区」（大日号 + 年月 +
    // 农历/星期三行），做了 4 个候选给用户选，用户全部否决，
    // 明确要求「要 v8 版本一模一样的效果」。
    //
    // 教训：技术可行（画面自足、不依赖系统隐藏视图）≠ 用户想要。
    // 息屏日历的左上角留白是构图的一部分，不是待填的坑。
    //
    // 常量保留但不再使用，便于日后如需复查。
    /** 左上区大日号的基准字号。 */
    public static final float TL_DAY_SIZE = 100f;
    /** 左上区大日号的墨迹顶 y。 */
    public static final float TL_DAY_TOP = 26f;
    /** 「2026年12月」的墨迹顶 y。 */
    public static final float TL_YM_TOP = 118f;
    /** 「冬月十八 · 星期六」的墨迹顶 y。 */
    public static final float TL_SUB_TOP = 152f;

    /**
     * Pro 版布局标记。
     *
     * 历史包袱：早期版本留空左上角，假设系统会在静态图之上再叠一层
     * 日期（「26 / 2026年12月」）。这个前提是错的——系统的
     * LunarCalendarView 会自己铺满底色并重画整块内容，不是叠加层，
     * 所以留白区域永远空着。
     *
     * 但「留白」本身是对的：它让报头右侧的月/年/农历/周数成为
     * 唯一焦点，也是用户认可 v8 观感的原因之一。
     * 免重启方案里，我们的整屏悬浮层盖住系统息屏图，
     * 画面完全由本渲染决定 —— 已经是「自足」的，无需再补左上角。
     */
    public static final boolean PRO_MODE = true;

    private ProLayout() {
    }

    /**
     * 渲染一整天。
     *
     * @param ctx 用于查表（节气、宜忌、节日）
     */
    public static void render(Context ctx, Painter P, int y, int m, int d) {
        LunarCalendar.Lunar lu = LunarCalendar.fromSolar(y, m, d);
        String lunarMonthCn = lu.monthName();
        String lunarDayCn = lu.dayName();
        String yearGz = GanZhi.yearGanZhi(lu.year);
        String animal = GanZhi.animal(lu.year);
        String monthGz = TermData.monthGanZhi(ctx, y, m, d);
        String dayGz = GanZhi.dayGanZhi(y, m, d);
        String jieqi = TermData.jieQiOfDay(ctx, y, m, d);

        List<String> fests = Festivals.ofDay(ctx, y, m, d,
                lu.year, lu.month, lu.day, lu.leap);
        StringBuilder fsb = new StringBuilder();
        for (int i = 0; i < fests.size(); i++) {
            if (i > 0) fsb.append(' ');
            fsb.append(fests.get(i));
        }
        String festText = fsb.toString();

        int isoWeek = isoWeek(y, m, d);
        float[] moon = Moon.of(y, m, d);
        float illum = moon[0];
        float phase = moon[1];
        String moonName = MOON_NAMES[(int) ((phase * 8 + 0.5f) % 8)];
        boolean waxing = phase < 0.5f;

        List<String> yi = YiJiTable.dayYi(ctx, monthGz, dayGz);
        List<String> ji = YiJiTable.dayJi(ctx, monthGz, dayGz);

        // ===== 1. 报头 =====
        // 左上角保持 v8 原样的纯留白（见 PRO_MODE 处的决策记录）。

        // 右上角：月份大字 / 干支 / 农历 / 周数 / 节气
        P.text(RIGHT, 34, MONTH_CN[m - 1] + "月", 74, true, FG, Painter.Align.RIGHT);
        P.text(RIGHT, 122, y + " · " + yearGz + animal + "年", 27, true, FG, Painter.Align.RIGHT);
        P.text(RIGHT, 160, "农历 " + lunarMonthCn + lunarDayCn, 23, false, FG, Painter.Align.RIGHT);
        P.text(RIGHT, 194, "第 " + isoWeek + " 周", 24, false, MID, Painter.Align.RIGHT);
        if (jieqi != null && jieqi.length() > 0) {
            P.text(RIGHT, 232, jieqi, 26, true, FG, Painter.Align.RIGHT);
        }
        P.rule(M, RIGHT, 268, FG, 3);

        // ===== 2. 月历网格 =====
        renderGrid(ctx, P, y, m, d);

        float DY = 30;
        P.rule(M, RIGHT, 616 + DY, FG, 3);

        // ===== 3. 今日条 =====
        P.text(M, 636 + DY, String.valueOf(d), 78, true, FG, Painter.Align.LEFT);
        float dw = P.measure(String.valueOf(d), 78, true);
        float x2 = M + dw + 22;
        P.text(x2, 644 + DY, "农历" + lunarMonthCn + lunarDayCn, 29, true, FG, Painter.Align.LEFT);
        P.text(x2, 686 + DY, yearGz + animal + "年", 24, false, MID, Painter.Align.LEFT);
        String sub2 = (jieqi != null && jieqi.length() > 0)
                ? jieqi
                : (festText.length() > 0 ? festText : "星期" + DAY_CN[dowIndex(y, m, d)]);
        P.text(x2, 720 + DY, sub2, 24, false, MID, Painter.Align.LEFT);

        // 右侧月相
        float moonCx = RIGHT - 52, moonCy = 682 + DY, moonR = 38;
        P.strokeCircle(moonCx, moonCy, moonR, FG, 2);
        if (illum > 0 && illum < 1) {
            for (int yy = -(int) moonR + 3; yy < (int) moonR - 2; yy++) {
                float span = (float) Math.sqrt(Math.max(0f, moonR * moonR - yy * yy));
                float a, b;
                if (waxing) {
                    a = moonCx + span * (1 - 2 * illum);
                    b = moonCx + span;
                } else {
                    a = moonCx - span;
                    b = moonCx - span * (1 - 2 * illum);
                }
                if (b - a >= 1) {
                    P.rule(a, b, moonCy + yy, 70, 1);
                }
            }
        }
        P.text(moonCx, moonCy + moonR + 6, moonName, 21, true, FG, Painter.Align.CENTER);
        P.text(moonCx, moonCy + moonR + 32, "照亮" + Math.round(illum * 100) + "%",
                18, false, MID, Painter.Align.CENTER);

        P.rule(M, RIGHT, 786 + DY, LIGHT, 1);

        // ===== 4. 宜忌 =====
        // 与 Python 版口径一致：只取前 4 项
        String yiS = (yi != null && !yi.isEmpty()) ? join(head(yi, 4), " · ") : "诸事不宜";
        String jiS = (ji != null && !ji.isEmpty()) ? join(head(ji, 4), " · ") : "无";
        P.text(M, 800 + DY, "宜", 30, true, FG, Painter.Align.LEFT);
        P.text(M + 42, 806 + DY, yiS, fitSize(yiS, 25, RIGHT - M - 42, P), true,
                FG, Painter.Align.LEFT);
        P.text(M, 846 + DY, "忌", 30, true, FG, Painter.Align.LEFT);
        P.text(M + 42, 852 + DY, jiS, fitSize(jiS, 25, RIGHT - M - 42, P), true,
                FG, Painter.Align.LEFT);

        P.rule(M, RIGHT, 890 + DY, FG, 3);

        // ===== 5. 年程 =====
        int n = dayOfYear(y, m, d);
        int total = 365 + (isLeap(y) ? 1 : 0);
        float pct = n * 100f / total;

        P.text(M, 904 + DY, n + "/" + total + " 天", 25, true, FG, Painter.Align.LEFT);
        P.text(M, 938 + DY, "第 " + isoWeek + " 周 · 已过 " + fmt1(pct) + "%",
                21, false, MID, Painter.Align.LEFT);

        // 进度条（整条含下边框必须落在基准高 1024 以内，否则底边被画布裁掉）
        float barY = 968 + DY, barH = 16;
        P.strokeRect(M, barY, RIGHT, barY + barH, FG, 2);
        float end = M + 3 + Math.round((RIGHT - M - 6) * pct / 100f);
        if (end > M + 3) {
            P.fillRect(M + 3, barY + 3, end, barY + barH - 3, FG);
        }

        // 下一个节日
        String[] nf = Festivals.nextFestival(ctx, y, m, d);
        int dist = Integer.parseInt(nf[1]);
        String fs = (dist == 0) ? ("今日 · " + nf[0]) : ("距 " + nf[0] + " 还有 " + dist + " 天");
        P.text(RIGHT, 928 + DY, fs, 24, true, FG, Painter.Align.RIGHT);
    }

    /**
     * 月历网格（定稿版几何）。
     *
     * 字号随行数自适应；行高 = 内容块 + 上下留白；
     * 整块在 [WD_BOTTOM, GB_LIMIT] 之间垂直居中。
     */
    private static void renderGrid(Context ctx, Painter P, int y, int m, int d) {
        int nrows = countWeeks(y, m);
        float left = M;
        float step = (RIGHT - left) / 7f;

        float fDaySize, fSubSize, inkDay, inkSub, dayTop, gap, blkH;
        if (nrows >= 6) {
            // v9 修正：回滚到 v8 的农历节奏。
            //
            // 曾经的错误改动（v9）：以为 13px/MID=150 的农历"看不见"，
            // 放大到 16px/SUB=190 并把 gap 从 8 压到 6。实测真机：
            //   v8  农历字高 28px，数字↔农历间隙 17px
            //   v9  农历字高 32px，数字↔农历间隙 12px
            // 结果数字和农历挤成一团，整格失去呼吸感——真机观感反而更差。
            //
            // 程序化复核证明 v8 的农历本来就可见：农历段 5810 个像素、
            // 灰度中位 138（黑底 BG=12 上足够辨认）。原判断有误。
            fDaySize = 26; fSubSize = 13;
            inkDay = 20; inkSub = 13;
            dayTop = 1; gap = 8; blkH = 24;
        } else {
            fDaySize = 37; fSubSize = 17;
            inkDay = 28; inkSub = 16;
            dayTop = 4; gap = 8; blkH = 32;
        }

        // 星期栏
        for (int c = 0; c < 7; c++) {
            float cx = left + step * c + step / 2;
            P.text(cx, WD_TOP, "周" + DAY_CN[c], 25, true, FG, Painter.Align.CENTER);
        }
        P.rule(left, RIGHT, WD_BOTTOM + 6, LIGHT, 1);

        // 内容区几何
        float blockH = dayTop + inkDay + gap + inkSub;
        float avail = GB_LIMIT - WD_BOTTOM;
        float rowH = avail / nrows;
        float pad = Math.max(0f, (rowH - blockH) / 2f);
        rowH = blockH + 2 * pad;
        float totalH = nrows * rowH;
        float gridTop = WD_BOTTOM + (avail - totalH) / 2f;
        float gridBottom = gridTop + totalH;

        // 网格竖线
        for (int c = 0; c < 8; c++) {
            float x = left + step * c;
            P.vline(x, gridTop, gridBottom, LIGHT);
        }
        // 网格横线：每行下方一条，含最底下那条
        for (int r = 1; r <= nrows; r++) {
            P.rule(left, RIGHT, gridTop + rowH * r, LIGHT, 1);
        }

        for (int r = 0; r < nrows; r++) {
            int[] week = weekOf(y, m, r);
            for (int c = 0; c < 7; c++) {
                int daynum = week[c];
                if (daynum == 0) continue;
                float cx = left + step * c + step / 2;
                float cy = gridTop + rowH * r;

                float dayY = cy + pad + dayTop;
                float subY = dayY + inkDay + gap;

                LunarCalendar.Lunar dl = LunarCalendar.fromSolar(y, m, daynum);
                String subText = dl.monthName() + dl.dayName();

                if (daynum == d) {
                    float bw = (nrows < 6) ? 62 : 54;
                    float bx0 = cx - bw / 2;
                    float by0 = dayY - (blkH - inkDay) / 2 - 1;
                    P.fillRoundRect(bx0, by0, bx0 + bw, by0 + blkH, 8, FG);
                    P.text(cx, by0 + (blkH - inkDay) / 2, String.valueOf(daynum),
                            fDaySize, true, BG, Painter.Align.CENTER);
                    P.text(cx, subY, subText, fSubSize, false, MID, Painter.Align.CENTER);
                } else {
                    P.text(cx, dayY, String.valueOf(daynum), fDaySize, true, FG, Painter.Align.CENTER);
                    P.text(cx, subY, subText, fSubSize, false, MID, Painter.Align.CENTER);
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // 辅助
    // ------------------------------------------------------------------

    private static final String[] MOON_NAMES = {
            "新月", "蛾眉月", "上弦月", "盈凸月", "满月", "亏凸月", "下弦月", "残月"
    };

    /** 自动缩小字号直到宽度不超过 limit（与 Python 版 fit() 一致）。 */
    static float fitSize(String s, float size, float limit, Painter P) {
        int sz = (int) size;
        while (sz > 12 && P.measure(s, sz, true) > limit) {
            sz--;
        }
        return sz;
    }

    /**
     * 某月的周数（与 Python calendar.Calendar(firstweekday=0) 的
     * monthdayscalendar 完全一致）。
     *
     * 注意语义：Python 的 firstweekday=0 里，weeks[0] = [0,1,2,...] 表示
     * 「周日空，周一=1」。也就是说虽然内部按周日索引，但配合
     * DAY_CN=[一..日]（周一开头）的标签，数据与标签是对齐的。
     * 12月1日是周二 -> weeks[0][1] = 1 -> 标签 DAY_CN[1] = "二" ✓
     *
     * 所以这里必须用「周一开头」的偏移。
     */
    static int countWeeks(int y, int m) {
        int firstDow = weekdayMon0(y, m, 1);      // 0=周一
        int total = firstDow + daysInMonth(y, m);
        return (total + 6) / 7;
    }

    /** 第 r 周的 7 天（0=周一列 .. 6=周日列），越界为 0。 */
    static int[] weekOf(int y, int m, int r) {
        int firstDow = weekdayMon0(y, m, 1);
        int lastDow = daysInMonth(y, m);
        int[] out = new int[7];
        int start = r * 7 - firstDow + 1;
        for (int i = 0; i < 7; i++) {
            int day = start + i;
            out[i] = (day >= 1 && day <= lastDow) ? day : 0;
        }
        return out;
    }

    /** 该月 1 日是星期几，0=周日..6=周六。 */
    static int dowOfFirst(int y, int m) {
        return dayOfWeek(y, m, 1);
    }

    /**
     * 星期下标，0=周一..6=周日。
     *
     * 与 Python 的 date.weekday() 一致，用于「星期X」文案。
     */
    static int dowIndex(int y, int m, int d) {
        return weekdayMon0(y, m, d);
    }

    /**
     * 蔡勒公式，原始返回 h：0=周六, 1=周日, 2=周一 ... 6=周五。
     */
    private static int zeller(int y, int m, int d) {
        if (m < 3) {
            m += 12;
            y--;
        }
        int K = y % 100;
        int J = y / 100;
        return (d + (13 * (m + 1)) / 5 + K + K / 4 + J / 4 + 5 * J) % 7;
    }

    /**
     * 星期下标（0=周日 .. 6=周六）。
     *
     * 蔡勒 h: 0=周六 -> +1 得 0=周日。
     */
    static int dayOfWeek(int y, int m, int d) {
        return (zeller(y, m, d) + 1) % 7;
    }

    /**
     * 星期下标（0=周一 .. 6=周日），与 Python 的 date.weekday() 一致。
     *
     * 蔡勒 h: 0=周六 -> +5 得 0=周一。
     */
    static int weekdayMon0(int y, int m, int d) {
        return (zeller(y, m, d) + 5) % 7;
    }

    static int daysInMonth(int y, int m) {
        switch (m) {
            case 1: case 3: case 5: case 7: case 8: case 10: case 12:
                return 31;
            case 4: case 6: case 9: case 11:
                return 30;
            default:
                return isLeap(y) ? 29 : 28;
        }
    }

    /** ISO 周数。 */
    static int isoWeek(int y, int m, int d) {
        // 与 Python 的 date.isocalendar()[1] 一致：
        // ISO 周以周四所在年为界，含 1 月 4 日的那周是第 1 周。
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.clear();
        c.set(y, m - 1, d);
        c.setFirstDayOfWeek(java.util.Calendar.MONDAY);
        c.setMinimalDaysInFirstWeek(4);
        return c.get(java.util.Calendar.WEEK_OF_YEAR);
    }

    static int dayOfYear(int y, int m, int d) {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.clear();
        c.set(y, m - 1, d);
        return c.get(java.util.Calendar.DAY_OF_YEAR);
    }

    static boolean isLeap(int y) {
        return (y % 4 == 0 && y % 100 != 0) || y % 400 == 0;
    }

    private static String fmt1(float v) {
        return String.format(java.util.Locale.US, "%.1f", v);
    }

    private static String join(List<String> list, String sep) {
        if (list == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(sep);
            sb.append(list.get(i));
        }
        return sb.toString();
    }

    /** 取前 n 项（不修改原列表）。 */
    private static List<String> head(List<String> list, int n) {
        List<String> out = new ArrayList<String>();
        if (list == null) return out;
        for (int i = 0; i < list.size() && i < n; i++) {
            out.add(list.get(i));
        }
        return out;
    }

    /**
     * 月相。
     *
     * @return {照亮比例, 月相名索引用的小数值(phase), ...}
     */
    static float[] MoonOf(int y, int m, int d) {
        return Moon.of(y, m, d);
    }

    /** 月相计算（与 Python 版 moon_phase 一致）。 */
    static final class Moon {
        /** @return {illum, phase, 0} */
        static float[] of(int y, int m, int d) {
            java.util.Calendar c = java.util.Calendar.getInstance(
                    java.util.TimeZone.getTimeZone("UTC"));
            c.clear();
            c.set(y, m - 1, d, 12, 0, 0);
            long ref = refMillis();
            double days = (c.getTimeInMillis() - ref) / 86400000.0;
            double period = 29.530588853;
            double phase = (days % period) / period;
            float illum = (float) ((1 - Math.cos(2 * Math.PI * phase)) / 2);
            return new float[]{illum, (float) phase, 0};
        }

        /** 2000-01-06 18:14 UTC。 */
        private static long refMillis() {
            java.util.Calendar c = java.util.Calendar.getInstance(
                    java.util.TimeZone.getTimeZone("UTC"));
            c.clear();
            c.set(2000, 0, 6, 18, 14, 0);
            return c.getTimeInMillis();
        }
    }
}
