package com.duokan.calendar;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;

/**
 * 系统 LunarCalendarView 参数矩阵探针（2026-12-27）。
 *
 * 目的：找出「App 免重启层」与「系统方案 A 层」在日期文字上的差异来源。
 *
 * 已知线索：
 *   系统方案 A 真实息屏帧，日期区 max=173 ≈ 0xAA（ffaaaaaa，charging 态文字色）
 *   App 免重启层，日期区 max=255（ffffffff，charging=false 态文字色）
 *   → 高度怀疑 App 硬编码 charging=false 导致文字过亮
 *
 * 本探针对 (blackText, charging) 做矩阵，输出每个组合的：
 *   - 构造器签名
 *   - 内部字段值
 *   - ImageView 的 drawable 尺寸与资源名
 *   - TextView 的文本 / textSize / 颜色
 */
public class LcvMatrixReceiver extends android.content.BroadcastReceiver {
    private static final String TAG = "LcvMatrix";

    @Override
    public void onReceive(Context ctx, Intent intent) {
        try {
            Class<?> c = Class.forName("android.widget.LunarCalendarView");
            Log.i(TAG, "===== 构造器清单 =====");
            for (Constructor<?> k : c.getDeclaredConstructors()) {
                Class<?>[] ps = k.getParameterTypes();
                StringBuilder sb = new StringBuilder("CTOR(");
                for (int i = 0; i < ps.length; i++) {
                    if (i > 0) sb.append(", ");
                    sb.append(ps[i].getName());
                }
                sb.append(")");
                Log.i(TAG, sb.toString());
            }

            Log.i(TAG, "===== 字段清单 =====");
            for (Field f : c.getDeclaredFields()) {
                Log.i(TAG, "FIELD " + f.getName() + " : " + f.getType().getName());
            }

            // 找 4 参 (Context, boolean, int, boolean) 构造器
            Constructor<?> k4 = null;
            for (Constructor<?> k : c.getDeclaredConstructors()) {
                Class<?>[] ps = k.getParameterTypes();
                if (ps.length == 4 && ps[0] == Context.class
                        && ps[1] == boolean.class && ps[2] == int.class) {
                    k4 = k;
                    if (ps[3] == boolean.class) break;
                }
            }
            if (k4 == null) {
                Log.e(TAG, "没找到 (Context,boolean,int,?) 构造器");
                return;
            }
            k4.setAccessible(true);
            Log.i(TAG, "选定构造器: " + k4);

            // 真实 photo 资源 id（用 App 自己的资源探测不到 framework 私有资源，
            // 这里用系统已知的 photo5 id）
            int[] resIds = {0x01080614};  // photo5
            for (int rid : resIds) {
                for (boolean black : new boolean[]{false, true}) {
                    for (boolean charging : new boolean[]{false, true}) {
                        try {
                            Object o;
                            if (k4.getParameterTypes()[3] == boolean.class) {
                                o = k4.newInstance(ctx, black, rid, charging);
                            } else {
                                o = k4.newInstance(ctx, black, rid, charging ? 1 : 0);
                            }
                            Log.i(TAG, "▸ resId=" + hex(rid) + " blackText=" + black
                                    + " charging=" + charging + " → " + describe(o));
                        } catch (Throwable t) {
                            Log.i(TAG, "▸ resId=" + hex(rid) + " blackText=" + black
                                    + " charging=" + charging + " 失败: " + t);
                        }
                    }
                }
            }

            // ★ 关键：系统当前是否在充电？系统就是按充电态决定文字色的。
            try {
                android.os.BatteryManager bm =
                        (android.os.BatteryManager) ctx.getSystemService(Context.BATTERY_SERVICE);
                android.content.Intent bi = ctx.registerReceiver(null,
                        new android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED));
                int status = bi.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1);
                int plugged = bi.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0);
                boolean isCharging = status == android.os.BatteryManager.BATTERY_STATUS_CHARGING
                        || status == android.os.BatteryManager.BATTERY_STATUS_FULL
                        || plugged != 0;
                Log.i(TAG, "★ 设备充电态: status=" + status + " plugged=" + plugged
                        + " isCharging=" + isCharging);
            } catch (Throwable t) {
                Log.e(TAG, "充电态读取失败", t);
            }
        } catch (Throwable t) {
            Log.e(TAG, "failed", t);
        }
    }

    private static String hex(int v) {
        return "0x" + Integer.toHexString(v);
    }

    private String describe(Object lcv) {
        StringBuilder sb = new StringBuilder();
        try {
            for (Field f : lcv.getClass().getDeclaredFields()) {
                f.setAccessible(true);
                Object v = f.get(lcv);
                if (v instanceof Integer || v instanceof Boolean || v instanceof String) {
                    sb.append(f.getName()).append("=").append(v).append(" ");
                }
            }
            sb.append("| ");
            walk((ViewGroup) lcv, sb, 0);
        } catch (Throwable t) {
            sb.append("ERR ").append(t);
        }
        return sb.toString();
    }

    private void walk(ViewGroup vg, StringBuilder sb, int depth) {
        if (depth > 5) return;
        for (int i = 0; i < vg.getChildCount(); i++) {
            View ch = vg.getChildAt(i);
            if (ch instanceof ImageView) {
                ImageView iv = (ImageView) ch;
                Drawable d = iv.getDrawable();
                sb.append("[IV ");
                try {
                    String n = iv.getResources().getResourceEntryName(iv.getId());
                    sb.append("res=").append(n).append(" ");
                } catch (Throwable ignore) {
                    sb.append("res=? ");
                }
                if (d == null) {
                    sb.append("d=null");
                } else {
                    sb.append("d=").append(d.getClass().getSimpleName());
                    if (d instanceof BitmapDrawable) {
                        Bitmap bm = ((BitmapDrawable) d).getBitmap();
                        sb.append(" ").append(bm.getWidth()).append("x")
                                .append(bm.getHeight());
                    }
                }
                sb.append(" scale=").append(iv.getScaleType()).append("] ");
            } else if (ch instanceof TextView) {
                TextView tv = (TextView) ch;
                sb.append("[TV '").append(tv.getText()).append("' size=")
                        .append(tv.getTextSize()).append(" color=")
                        .append(Integer.toHexString(tv.getCurrentTextColor()))
                        .append("] ");
            } else if (ch instanceof ViewGroup) {
                sb.append(ch.getClass().getSimpleName()).append(" ");
            }
            if (ch instanceof ViewGroup) walk((ViewGroup) ch, sb, depth + 1);
        }
    }
}
