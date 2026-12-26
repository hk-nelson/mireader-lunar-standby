package com.duokan.calendar;

import android.content.Context;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 静态数据加载：assets/data_terms.txt。
 *
 * 文件格式（每行 "KEY=value"，value 内部用 '|' 分隔，条目内用 ',' 分隔）：
 *   T=    24 节气名（公历顺序）
 *   M=    农历月名 12 个
 *   A=    生肖 12 个
 *   J=    12 个「节」名（公历顺序，小寒起）
 *   LF=   农历节日 名,月,日
 *   SF=   公历节日 名,月,日
 *   TD=   每年 24 节气公历日期，Y<年>=MMDD,MMDD,...
 *   MG=   每年 13 段月干支，Y<年>=干支,干支,...（段0=1/1起，段i=第i个节当日起）
 *   FF=   农历节日表 月-日,名
 *   OF=   其它农历节日表 月-日,名,名,...
 *   SF2=  公历节日表 月-日,名
 */
public class TermData {

    private static final String TAG = "TermData";

    private static boolean sLoaded = false;

    private static String[] sTerms = new String[0];      // 24 节气名
    private static String[] sMonthNames = new String[0]; // 农历月名
    private static String[] sAnimals = new String[0];
    private static String[] sJie = new String[0];        // 12 个节
    private static String[][] sLunarFest = new String[0][];  // {名,月,日}
    private static String[][] sSolarFest = new String[0][];
    private static Map<String, int[]> sTermDates = new HashMap<String, int[]>(); // 年 -> 24 个 MMDD
    private static Map<String, String[]> sMonthGz = new HashMap<String, String[]>(); // 年 -> 13 段
    private static Map<String, String> sLunarFestMap = new HashMap<String, String>();   // "m-d" -> 名
    private static Map<String, List<String>> sOtherFestMap = new HashMap<String, List<String>>();
    private static Map<String, String> sSolarFestMap = new HashMap<String, String>();

    private static synchronized void load(Context ctx) {
        if (sLoaded) return;
        try {
            String raw = readAsset(ctx, "data_terms.txt");
            for (String line : raw.split("\n")) {
                line = line.trim();
                if (line.length() == 0) continue;
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String key = line.substring(0, eq);
                String val = line.substring(eq + 1);
                if ("T".equals(key)) {
                    sTerms = val.split("\\|");
                } else if ("M".equals(key)) {
                    sMonthNames = val.split("\\|");
                } else if ("A".equals(key)) {
                    sAnimals = val.split("\\|");
                } else if ("J".equals(key)) {
                    sJie = val.split("\\|");
                } else if ("LF".equals(key)) {
                    sLunarFest = splitTriples(val);
                } else if ("SF".equals(key)) {
                    sSolarFest = splitTriples(val);
                } else if ("TD".equals(key)) {
                    for (String e : val.split("\\|")) {
                        int e2 = e.indexOf('=');
                        if (e2 <= 0) continue;
                        // key 形如 "Y2026"，去掉 'Y' 前缀
                        String y = e.substring(0, e2);
                        if (y.startsWith("Y")) y = y.substring(1);
                        String[] parts = e.substring(e2 + 1).split(",");
                        int[] mmdd = new int[parts.length];
                        for (int i = 0; i < parts.length; i++) {
                            mmdd[i] = Integer.parseInt(parts[i]);
                        }
                        sTermDates.put(y, mmdd);
                    }
                } else if ("MG".equals(key)) {
                    for (String e : val.split("\\|")) {
                        int e2 = e.indexOf('=');
                        if (e2 <= 0) continue;
                        String y = e.substring(0, e2);
                        if (y.startsWith("Y")) y = y.substring(1);
                        sMonthGz.put(y, e.substring(e2 + 1).split(","));
                    }
                } else if ("FF".equals(key)) {
                    for (String e : val.split("\\|")) {
                        int c = e.indexOf(',');
                        if (c <= 0) continue;
                        sLunarFestMap.put(e.substring(0, c), e.substring(c + 1));
                    }
                } else if ("OF".equals(key)) {
                    for (String e : val.split("\\|")) {
                        int c = e.indexOf(',');
                        if (c <= 0) continue;
                        String[] names = e.substring(c + 1).split(",");
                        List<String> list = new ArrayList<String>();
                        for (String n : names) {
                            if (n.length() > 0) list.add(n);
                        }
                        sOtherFestMap.put(e.substring(0, c), list);
                    }
                } else if ("SF2".equals(key)) {
                    for (String e : val.split("\\|")) {
                        int c = e.indexOf(',');
                        if (c <= 0) continue;
                        sSolarFestMap.put(e.substring(0, c), e.substring(c + 1));
                    }
                }
            }
            Log.i(TAG, "loaded: terms=" + sTerms.length + " jie=" + sJie.length
                    + " termYears=" + sTermDates.size() + " mgYears=" + sMonthGz.size());
        } catch (Throwable t) {
            Log.e(TAG, "load failed", t);
        }
        sLoaded = true;
    }

    private static String[][] splitTriples(String val) {
        String[] parts = val.split("\\|");
        String[][] out = new String[parts.length][];
        for (int i = 0; i < parts.length; i++) {
            out[i] = parts[i].split(",");
        }
        return out;
    }

    private static String readAsset(Context ctx, String name) throws Exception {
        InputStream is = ctx.getAssets().open(name);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
        is.close();
        return bos.toString("UTF-8");
    }

    // ------------------------------------------------------------------
    // 查询接口
    // ------------------------------------------------------------------

    /** 24 节气名（公历顺序）。 */
    public static String[] terms(Context ctx) {
        load(ctx);
        return sTerms;
    }

    /** 12 个「节」名（公历顺序）。 */
    public static String[] jie(Context ctx) {
        load(ctx);
        return sJie;
    }

    /** 农历月名（不含"月"）。 */
    public static String[] monthNames(Context ctx) {
        load(ctx);
        return sMonthNames;
    }

    /** 生肖。 */
    public static String[] animals(Context ctx) {
        load(ctx);
        return sAnimals;
    }

    /** 某年第 idx 个节气（0=小寒，公历顺序）的公历日，返回 mm*100+dd。 */
    public static int termDate(Context ctx, int year, int idx) {
        load(ctx);
        int[] mmdd = sTermDates.get(String.valueOf(year));
        if (mmdd == null || idx < 0 || idx >= mmdd.length) return -1;
        return mmdd[idx];
    }

    /**
     * 某年 12 个「节」的公历日（mm*100+dd），顺序同 jie()。
     * JIE_TERM_IDX[i] = 第 i 个「节」在 24 节气公历顺序里的下标。
     */
    private static final int[] JIE_TERM_IDX = {
            0, 2, 4, 6, 8, 10, 12, 14, 16, 18, 20, 22
    };

    /** 某年第 i 个「节」的公历日 mm*100+dd（i 与 jie() 下标一致）。 */
    public static int jieDate(Context ctx, int year, int i) {
        load(ctx);
        if (i < 0 || i >= JIE_TERM_IDX.length) return -1;
        return termDate(ctx, year, JIE_TERM_IDX[i]);
    }

    /**
     * 某公历日的节气月干支。
     *
     * 口径与 lunar_python 的 Lunar.getMonthInGanZhi() 完全一致：
     *   年内分段，第 0 段从 1/1 起，第 i 段从第 i 个「节」当日起。
     *
     * @param year 公历年
     * @param month 公历月
     * @param day 公历日
     */
    public static String monthGanZhi(Context ctx, int year, int month, int day) {
        load(ctx);
        String[] segs = sMonthGz.get(String.valueOf(year));
        if (segs == null || segs.length == 0) return "";

        int mdd = month * 100 + day;
        // 从最后一个「节」往前找：节日期 <= 今天的段
        // seg[i] 的起点是第 i 个节当日的公历日（i>=1）；seg[0] 起点是 1/1
        int idx = 0;
        for (int i = 1; i < segs.length; i++) {
            int jd = jieDate(ctx, year, i - 1);
            if (jd < 0) continue;
            // 节的公历日可能在次年 1 月（如小寒 1/5 不跨年，立春等也不跨）
            // 只需比较 mmdd 大小；跨年情况由下一年的 seg[0] 承接
            if (mdd >= jd) {
                idx = i;
            } else {
                break;
            }
        }
        return segs[idx];
    }

    /** 某日是否为节气当天；是则返回节气名，否则返回 ""。 */
    public static String jieQiOfDay(Context ctx, int year, int month, int day) {
        load(ctx);
        int mdd = month * 100 + day;
        for (int i = 0; i < sTerms.length; i++) {
            if (termDate(ctx, year, i) == mdd) return sTerms[i];
        }
        return "";
    }

    /** 农历节日（按农历月日），无则返回 ""。 */
    public static String lunarFestival(Context ctx, int lMonth, int lDay) {
        load(ctx);
        return sLunarFestMap.get(lMonth + "-" + lDay);
    }

    /** 其它农历节日列表（农历月日）。 */
    public static List<String> otherFestivals(Context ctx, int lMonth, int lDay) {
        load(ctx);
        List<String> l = sOtherFestMap.get(lMonth + "-" + lDay);
        return l == null ? new ArrayList<String>() : l;
    }

    /** 公历节日（按公历月日），无则返回 ""。 */
    public static String solarFestival(Context ctx, int month, int day) {
        load(ctx);
        return sSolarFestMap.get(month + "-" + day);
    }

    /** 农历节日倒计时用表：{名, 农历月, 日}。 */
    public static String[][] lunarFestivals(Context ctx) {
        load(ctx);
        return sLunarFest;
    }

    /** 公历节日倒计时用表：{名, 月, 日}。 */
    public static String[][] solarFestivals(Context ctx) {
        load(ctx);
        return sSolarFest;
    }
}
