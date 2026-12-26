package com.duokan.calendar;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/**
 * Android Canvas 版的 Painter 实现。
 *
 * 基准坐标系 758x1024 -> 画布 1404x1872 等比映射。
 * 字号同样按 scale 缩放，保证与 Python 版一致（文字不发虚）。
 */
public class AndroidPainter implements Painter {

    private final Canvas cv;
    private final Paint p;
    private final Typeface regular, medium;
    private final float sx, sy, scale;

    public AndroidPainter(Canvas cv, Typeface regular, Typeface medium,
                          int outW, int outH) {
        this.cv = cv;
        this.p = new Paint();
        this.p.setAntiAlias(true);
        this.p.setDither(false);
        this.p.setColor(0xFFFFFFFF);
        this.p.setStyle(Paint.Style.FILL);
        this.regular = regular;
        this.medium = medium;
        this.sx = outW / ProLayout.BASE_W;
        this.sy = outH / ProLayout.BASE_H;
        this.scale = Math.min(sx, sy);
    }

    /**
     * 从 assets 载入字体。
     *
     * Typeface.createFromFile 只吃文件路径，assets 里的字体要先落盘。
     * 落盘位置用 app 私有目录（/cache/recovery/mib 在这台机上可写且不必暴露到 sdcard）。
     */
    public static Typeface loadFont(Context ctx, String asset) {
        File dir = new File("/cache/recovery/mib");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        File cached = new File(dir, "font_" + asset);
        try {
            if (!cached.exists() || cached.length() == 0) {
                InputStream is = ctx.getAssets().open(asset);
                FileOutputStream fo = new FileOutputStream(cached);
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) > 0) fo.write(buf, 0, n);
                is.close();
                fo.close();
            }
            return Typeface.createFromFile(cached);
        } catch (Throwable t) {
            android.util.Log.e("AndroidPainter", "font " + asset + " failed", t);
            try {
                File f = new File(ctx.getCacheDir(), "f_" + asset);
                InputStream is = ctx.getAssets().open(asset);
                FileOutputStream fo = new FileOutputStream(f);
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) > 0) fo.write(buf, 0, n);
                is.close();
                fo.close();
                return Typeface.createFromFile(f);
            } catch (Throwable t2) {
                android.util.Log.e("AndroidPainter", "font fallback failed", t2);
                return Typeface.create("sans-serif", Typeface.NORMAL);
            }
        }
    }

    /**
     * 颜色工具：把 0..255 的灰度值转成不透明的 ARGB 灰度色。
     *
     * 坑 1：Paint.setColor(int) 收的是完整 ARGB，直接传 245 会被当成
     *       alpha=245/255 的黑色，接近全透明 -> 画面全黑。
     * 坑 2：必须三个通道都填同一个灰度值，否则是彩色而非黑白。
     */
    static int argb(int gray) {
        int v = gray & 0xFF;
        return 0xFF000000 | (v << 16) | (v << 8) | v;
    }

    @Override
    public void text(float bx, float by, String s, float size, boolean bold,
                     int color, Align align) {
        Paint fp = new Paint(p);
        fp.setTypeface(bold ? medium : regular);
        fp.setTextSize(size * scale);
        fp.setColor(argb(color));
        switch (align) {
            case CENTER: fp.setTextAlign(Paint.Align.CENTER); break;
            case RIGHT: fp.setTextAlign(Paint.Align.RIGHT); break;
            default: fp.setTextAlign(Paint.Align.LEFT); break;
        }
        // Python 版 anchor 是「墨迹顶」，Java 的 y 是基线。
        // 用 getTextBounds 的 top（相对基线的墨迹上沿）反推基线，
        // 比用 fm.ascent 准得多（Android 的 font ascent 与 PIL 的墨迹顶不一致）。
        int baseline;
        if (s != null && s.length() > 0) {
            Rect bb = new Rect();
            fp.getTextBounds(s, 0, s.length(), bb);
            baseline = Math.round(by * sy - bb.top);
        } else {
            baseline = Math.round(by * sy);
        }
        cv.drawText(s, bx * sx, baseline, fp);
    }

    @Override
    public void rule(float bx0, float bx1, float by, int color, float w) {
        p.setColor(argb(color));
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1f, w * scale));
        cv.drawLine(bx0 * sx, by * sy, bx1 * sx, by * sy, p);
        p.setStyle(Paint.Style.FILL);
    }

    @Override
    public void vline(float bx, float by0, float by1, int color) {
        p.setColor(argb(color));
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1f, scale));
        cv.drawLine(bx * sx, by0 * sy, bx * sx, by1 * sy, p);
        p.setStyle(Paint.Style.FILL);
    }

    @Override
    public void fillRect(float bx0, float by0, float bx1, float by1, int color) {
        p.setColor(argb(color));
        p.setStyle(Paint.Style.FILL);
        cv.drawRect(bx0 * sx, by0 * sy, bx1 * sx, by1 * sy, p);
    }

    @Override
    public void strokeRect(float bx0, float by0, float bx1, float by1,
                           int color, float w) {
        p.setColor(argb(color));
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1f, w * scale));
        cv.drawRect(bx0 * sx, by0 * sy, bx1 * sx, by1 * sy, p);
        p.setStyle(Paint.Style.FILL);
    }

    @Override
    public void fillRoundRect(float bx0, float by0, float bx1, float by1,
                              float radius, int color) {
        p.setColor(argb(color));
        p.setStyle(Paint.Style.FILL);
        cv.drawRoundRect(bx0 * sx, by0 * sy, bx1 * sx, by1 * sy,
                radius * scale, radius * scale, p);
    }

    @Override
    public void strokeCircle(float bcx, float bcy, float r, int color, float w) {
        p.setColor(argb(color));
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1f, w * scale));
        cv.drawCircle(bcx * sx, bcy * sy, r * scale, p);
        p.setStyle(Paint.Style.FILL);
    }

    @Override
    public float measure(String s, float size, boolean bold) {
        Paint tmp = new Paint(p);
        tmp.setTypeface(bold ? medium : regular);
        tmp.setTextSize(size * scale);
        return tmp.measureText(s) / scale;
    }
}
