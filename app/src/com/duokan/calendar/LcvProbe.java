package com.duokan.calendar;

import android.content.Context;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import java.lang.reflect.Constructor;

/**
 * 运行时探针：dump LunarCalendarView 的完整 View 树 + drawable 层级。
 *
 * ★ 2026-12-27 新增：
 *   发现 framework 里有 lunar_calendar_view_top_bg_1..4（含 _charging），
 *   全是 1404x1872 的整屏米白底图（mean ~250）。
 *   系统 LunarCalendarView 的 ImageView 里很可能是 LayerDrawable：
 *   上层 = top_bg（米白整屏图），下层 = photo5..7（我们的黑底图）。
 *   老大看到的"米白版"就是这层 top_bg 盖住了我们的图。
 *
 *   所以要 dump 出 LayerDrawable 的每一层，才能确定覆盖关系。
 */
public final class LcvProbe {

    private static final String TAG = "LcvProbe";
    private static final int PHOTO5 = 0x01080614;
    private static final int PHOTO6 = 0x01080617;
    private static final int PHOTO7 = 0x0108061a;

    private LcvProbe() {}

    public static void probe(Context ctx, int resId, boolean charging) {
        try {
            Class<?> cls = Class.forName("android.widget.LunarCalendarView");
            Constructor<?> ctor = cls.getConstructor(
                    Context.class, boolean.class, int.class, boolean.class);
            View v = (View) ctor.newInstance(ctx, false, resId, charging);
            Log.i(TAG, "=== constructed resId=0x" + Integer.toHexString(resId)
                    + " charging=" + charging + " ===");
            dumpTree(v, 0);
        } catch (Throwable t) {
            Log.e(TAG, "probe failed: " + t, t);
        }
    }

    private static void dumpTree(View v, int depth) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < depth; i++) sb.append("  ");
        sb.append(v.getClass().getName());
        sb.append(" id=").append(v.getId());
        if (v instanceof TextView) {
            TextView tv = (TextView) v;
            sb.append(" text='").append(tv.getText()).append("'");
            sb.append(" textSize=").append(tv.getTextSize());
            sb.append(" color=").append(Integer.toHexString(tv.getCurrentTextColor()));
        }
        if (v instanceof android.widget.ImageView) {
            android.widget.ImageView iv = (android.widget.ImageView) v;
            sb.append(" scaleType=").append(iv.getScaleType());
            sb.append(" drawable=").append(iv.getDrawable());
            dumpDrawable(iv.getDrawable(), "    ");
        }
        Log.i(TAG, sb.toString());
        Drawable bgd = v.getBackground();
        if (bgd instanceof BitmapDrawable) {
            BitmapDrawable bd = (BitmapDrawable) bgd;
            if (bd.getBitmap() != null) {
                Log.i(TAG, "  [自身background] " + describe(bgd)
                        + " 内容: " + bitmapStats(bd.getBitmap()));
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                dumpTree(g.getChildAt(i), depth + 1);
            }
        }
    }

    /** 递归 dump Drawable 层级（LayerDrawable 会有多层） */
    private static void dumpDrawable(Drawable d, String indent) {
        if (d == null) return;
        if (d instanceof LayerDrawable) {
            LayerDrawable ld = (LayerDrawable) d;
            Log.i(TAG, indent + "LayerDrawable 层数=" + ld.getNumberOfLayers());
            for (int i = 0; i < ld.getNumberOfLayers(); i++) {
                Drawable sub = ld.getDrawable(i);
                Log.i(TAG, indent + "  [层" + i + "] " + describe(sub)
                        + " bounds=" + safeBounds(sub));
                dumpDrawable(sub, indent + "    ");
            }
        } else {
            Log.i(TAG, indent + "drawable " + describe(d)
                    + " bounds=" + safeBounds(d));
            if (d instanceof BitmapDrawable) {
                BitmapDrawable bd = (BitmapDrawable) d;
                if (bd.getBitmap() != null) {
                    Log.i(TAG, indent + "  位图内容: " + bitmapStats(bd.getBitmap()));
                }
            }
        }
    }

    /** 位图灰度统计：mean、暗像素比例、角点采样 —— 用来分辨白底图还是黑底图 */
    private static String bitmapStats(android.graphics.Bitmap b) {
        try {
            int w = b.getWidth(), h = b.getHeight();
            int step = Math.max(1, Math.min(w, h) / 120);
            long sum = 0;
            int n = 0, dark = 0;
            for (int y = 0; y < h; y += step) {
                for (int x = 0; x < w; x += step) {
                    int p = b.getPixel(x, y);
                    int g = (p >> 16) & 0xff;
                    sum += g; n++;
                    if (g < 128) dark++;
                }
            }
            StringBuilder sb = new StringBuilder();
            sb.append(w).append("x").append(h);
            sb.append(" mean=").append(n > 0 ? sum / n : 0);
            sb.append(" 暗%=").append(n > 0 ? (100 * dark / n) : 0);
            int[] pts = {0, w / 2, w - 1};
            int[] ys = {0, h / 2, h - 1};
            sb.append(" 采样[");
            for (int y : ys) {
                sb.append("[");
                for (int x : pts) {
                    sb.append(((b.getPixel(x, y) >> 16) & 0xff)).append(" ");
                }
                sb.append("]");
            }
            sb.append("]");
            return sb.toString();
        } catch (Throwable t) {
            return "stats fail: " + t;
        }
    }

    private static String describe(Drawable d) {
        if (d == null) return "null";
        StringBuilder sb = new StringBuilder(d.getClass().getSimpleName());
        if (d instanceof BitmapDrawable) {
            BitmapDrawable bd = (BitmapDrawable) d;
            if (bd.getBitmap() != null) {
                sb.append(" ").append(bd.getBitmap().getWidth())
                  .append("x").append(bd.getBitmap().getHeight());
            }
        }
        return sb.toString();
    }

    private static String safeBounds(Drawable d) {
        try {
            if (d instanceof BitmapDrawable) {
                BitmapDrawable bd = (BitmapDrawable) d;
                if (bd.getBitmap() != null) {
                    return bd.getBitmap().getWidth() + "x" + bd.getBitmap().getHeight();
                }
            }
            return d.getIntrinsicWidth() + "x" + d.getIntrinsicHeight();
        } catch (Throwable t) {
            return "?";
        }
    }
}
