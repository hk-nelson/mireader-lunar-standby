package com.duokan.calendar;

import android.content.Context;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 宜忌查表（移植 lunar_python 的 LunarUtil.getDayYi / getDayJi）。
 *
 * 数据来源：assets/data_yiji.txt，即 lunar_python 的 __DAY_YI_JI 紧凑串，
 * 由 export_assets.py 导出。
 *
 * 表结构：
 *   key   = 日干支的 hex 编码（2 字符）
 *   value = 月干支列表(hex，每 2 字符一个):宜索引串,忌索引串
 *   宜/忌索引指向 __YI_JI 词库（142 项）的下标
 *
 * 算法与 Python 版完全一致（逐字节复刻）。
 */
public class YiJiTable {

    private static final String TAG = "YiJiTable";

    /** 词库：142 项，与 lunar_python 的 __YI_JI 顺序一致 */
    private static String[] sWords = null;
    /** 原始表串 */
    private static String sTable = null;

    private static boolean sLoaded = false;

    private static synchronized void load(Context ctx) {
        if (sLoaded) return;
        try {
            sTable = readAsset(ctx, "data_yiji.txt");
            sWords = parseWords(ctx);
            Log.i(TAG, "yiji table loaded: table=" + sTable.length()
                    + " words=" + (sWords == null ? 0 : sWords.length));
        } catch (Throwable t) {
            Log.e(TAG, "load failed", t);
        }
        sLoaded = true;
    }

    /** 词库在 data_terms.txt 里不存，单独放在 data_yiji.txt 末尾以 "W=" 前缀 */
    private static String[] parseWords(Context ctx) throws Exception {
        String raw = readAsset(ctx, "data_yiji.txt");
        int idx = raw.indexOf("\nW=");
        if (idx < 0) {
            return new String[]{"无"};
        }
        String[] parts = raw.substring(idx + 3).split("\\|");
        return parts;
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

    // -----------------------------------------------------------------
    // 干支索引
    // -----------------------------------------------------------------

    private static final String GAN = "甲乙丙丁戊己庚辛壬癸";
    private static final String ZHI = "子丑寅卯辰巳午未申酉戌亥";

    /**
     * 干支 -> 0..59 索引（与 lunar_python.getJiaZiIndex 一致）。
     * 委托给 GanZhi，避免两处实现。
     */
    public static int jiaZiIndex(String ganzhi) {
        return GanZhi.jiaZiIndex(ganzhi);
    }

    /** index -> hex 字符串（Python 版 __hex：格式化成两位大写 hex） */
    private static String hex(int index) {
        return String.format("%02X", index);
    }

    // -----------------------------------------------------------------
    // 查表
    // -----------------------------------------------------------------

    /**
     * 日宜。
     *
     * @param monthGanZhi 月干支
     * @param dayGanZhi   日干支
     */
    public static List<String> dayYi(Context ctx, String monthGanZhi, String dayGanZhi) {
        return lookup(ctx, monthGanZhi, dayGanZhi, true);
    }

    /** 日忌 */
    public static List<String> dayJi(Context ctx, String monthGanZhi, String dayGanZhi) {
        return lookup(ctx, monthGanZhi, dayGanZhi, false);
    }

    private static List<String> lookup(Context ctx, String monthGanZhi,
                                      String dayGanZhi, boolean isYi) {
        load(ctx);
        List<String> out = new ArrayList<String>();
        if (sTable == null || sWords == null) {
            out.add("无");
            return out;
        }
        String day = hex(jiaZiIndex(dayGanZhi));
        String month = hex(jiaZiIndex(monthGanZhi));

        String right = sTable;
        int index = right.indexOf(day + "=");
        while (index > -1) {
            right = right.substring(index + 3);
            String left = right;
            int eq = right.indexOf("=");
            if (eq > -1) {
                left = right.substring(0, eq - 2);
            }
            boolean matched = false;
            int colon = left.indexOf(":");
            if (colon > -1) {
                String months = left.substring(0, colon);
                for (int i = 0; i + 2 <= months.length(); i += 2) {
                    if (months.substring(i, i + 2).equals(month)) {
                        matched = true;
                        break;
                    }
                }
            }
            if (matched) {
                String s;
                if (isYi) {
                    int c = left.indexOf(":");
                    int cm = left.indexOf(",");
                    s = left.substring(c + 1, cm);
                } else {
                    int cm = left.indexOf(",");
                    s = left.substring(cm + 1);
                }
                for (int i = 0; i + 2 <= s.length(); i += 2) {
                    try {
                        int idx = Integer.parseInt(s.substring(i, i + 2), 16);
                        if (idx >= 0 && idx < sWords.length) {
                            out.add(sWords[idx]);
                        }
                    } catch (NumberFormatException ignore) {
                    }
                }
                break;
            }
            index = right.indexOf(day + "=");
        }
        if (out.isEmpty()) out.add("无");
        return out;
    }
}
