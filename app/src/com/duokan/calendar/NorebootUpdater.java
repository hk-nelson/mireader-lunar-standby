package com.duokan.calendar;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;

/**
 * 免重启链的每日更新（2026-12-27 新增）。
 *
 * 与方案 A 的区别：
 *   方案 A：生成 PNG → 改写 framework-res 14 项资源 → recovery 安装 → 重启生效
 *   本类：生成 PNG → 存到固定路径 → 通知常驻服务重新加载
 *          设备不重启，息屏壁纸在下一帧就换掉。
 *
 * ★ 目前免重启链尚未完成「与方案 A 像素级一致」的验收，
 *   所以默认显示模式仍是 reboot（见 StateStore.displayMode）。
 *   本类只是把免重启链组织成可每日自动运行的形式，
 *   等像素对齐后，只需把开关切过去即可。
 */
public class NorebootUpdater {

    private static final String TAG = "NorebootUpdater";

    /** 免重启链中，当天日历 PNG 的固定路径（悬浮层按此路径加载） */
    public static final String FILE_NAME = "standby_bg.png";

    /** 动作：让常驻服务重新加载当天图片 */
    public static final String ACTION_RELOAD = "com.duokan.calendar.action.RELOAD_STANDBY";

    /**
     * 执行一次免重启更新。
     *
     * @param force true 时忽略「今天已更新」判断
     */
    public static boolean run(Context ctx, boolean force) {
        return run(ctx, force, 0, 0, 0);
    }

    /**
     * 执行一次免重启更新，可指定日期（0/0/0 = 用当天）。
     *
     * @param y 年，0 表示当天
     * @param m 月，0 表示当天
     * @param d 日，0 表示当天
     */
    public static boolean run(Context ctx, boolean force, int y, int m, int d) {
        if (!force && StateStore.isUpdatedToday(ctx)) {
            Log.i(TAG, "already updated today, skip");
            return true;
        }
        try {
            Log.i(TAG, "=== noreboot update start " + StateStore.today()
                    + (y > 0 ? (" 目标日期=" + y + "-" + m + "-" + d) : "") + " ===");

            Bitmap bmp = (y > 0)
                    ? DarkCalendarBuilder.build(ctx, y, m, d)
                    : DarkCalendarBuilder.build(ctx);
            if (bmp == null) {
                Log.e(TAG, "build returned null");
                StateStore.markAttempt(ctx, false);
                return false;
            }

            File dir = ctx.getExternalFilesDir(null);
            if (dir == null) dir = ctx.getFilesDir();
            if (!dir.exists() && !dir.mkdirs()) {
                Log.e(TAG, "mkdir failed: " + dir);
                StateStore.markAttempt(ctx, false);
                return false;
            }
            File f = new File(dir, FILE_NAME);
            FileOutputStream fos = new FileOutputStream(f);
            bmp.compress(Bitmap.CompressFormat.PNG, 100, fos);
            fos.close();
            Log.i(TAG, "png written: " + f.getAbsolutePath()
                    + " " + f.length() + " bytes");

            StateStore.markStandbyContentDay(ctx);
            StateStore.markUpdatedToday(ctx);
            StateStore.markAttempt(ctx, true);

            // 通知常驻服务立刻重载（服务没在跑就由它自己启动时读文件）
            try {
                CalendarUpdater.startStandbyService(ctx, ACTION_RELOAD);
                Log.i(TAG, "reload signal sent");
            } catch (Throwable t) {
                // 服务拉不起来不影响文件已就绪，下次亮屏时会自己加载
                Log.w(TAG, "reload signal failed (file is ready anyway): " + t);
            }

            Log.i(TAG, "=== noreboot update done, ok=true ===");
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "noreboot update failed", t);
            StateStore.markAttempt(ctx, false);
            return false;
        }
    }
}
