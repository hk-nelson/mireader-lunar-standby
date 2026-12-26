package com.duokan.calendar;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Typeface;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Calendar;

/**
 * 息屏图生成入口。
 *
 * 版面逻辑在 ProLayout（平台无关），绘制由 AndroidPainter 完成。
 * 输出 1404x1872 黑底农历日历图，供 recovery 更新 framework-res 使用。
 */
public class DarkCalendarBuilder {

    private static final String TAG = "DarkCal";

    /** 输出目录：App 只能写 /cache/recovery 及其子目录 */
    private static final String OUT_DIR = "/cache/recovery/mib";

    public static final int WIDTH = 1404;
    public static final int HEIGHT = 1872;

    private static int[] sTestDate = null;

    public static void setTestDate(int y, int m, int d) {
        sTestDate = new int[]{y, m, d};
    }

    public static void clearTestDate() {
        sTestDate = null;
    }

    public static Bitmap build(Context ctx) {
        Calendar c = Calendar.getInstance();
        int y = c.get(Calendar.YEAR);
        int m = c.get(Calendar.MONTH) + 1;
        int d = c.get(Calendar.DAY_OF_MONTH);
        if (sTestDate != null) {
            y = sTestDate[0];
            m = sTestDate[1];
            d = sTestDate[2];
        }
        return build(ctx, y, m, d);
    }

    public static Bitmap build(Context ctx, int y, int m, int d) {
        Bitmap bmp = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(bmp);
        cv.drawColor(AndroidPainter.argb(ProLayout.BG));

        Typeface regular = AndroidPainter.loadFont(ctx, "font_regular.otf");
        Typeface medium = AndroidPainter.loadFont(ctx, "font_medium.otf");
        AndroidPainter P = new AndroidPainter(cv, regular, medium, WIDTH, HEIGHT);

        ProLayout.render(ctx, P, y, m, d);
        Log.i(TAG, "built " + WIDTH + "x" + HEIGHT + " for " + y + "-" + m + "-" + d
                + " (pro=" + ProLayout.PRO_MODE + ")");
        return bmp;
    }

    public static File writePng(Context ctx, Bitmap bmp, String name) throws Exception {
        File dir = new File(OUT_DIR);
        if (!dir.exists()) dir.mkdirs();
        File f = new File(dir, name);
        FileOutputStream fos = new FileOutputStream(f);
        bmp.compress(Bitmap.CompressFormat.PNG, 100, fos);
        fos.close();
        Log.i(TAG, "png written: " + f.getAbsolutePath() + " " + f.length());
        return f;
    }
}
