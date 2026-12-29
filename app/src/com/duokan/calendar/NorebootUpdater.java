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
        // ★ 2026-12-27 改：用 standby_content_day 判重，不再用 last_update_day。
        //
        //   原因：last_update_day 是【重启链】的记账（方案 A 的 recovery 更新状态）。
        //   免重启链和重启链共用它会互相污染：
        //     先在重启模式更新过 → last_update_day = 今天
        //     → 切到免重启模式，闹钟触发时被判「今天已更新」→ skip，图不生成
        //   standby_content_day 才是免重启链自己的记账
        //   （表示「免重启用的那张图是不是已经是今天的」）。
        if (!force && StateStore.isStandbyContentToday(ctx)) {
            Log.i(TAG, "already updated today, skip");
            return true;
        }
        try {
            Log.i(TAG, "=== noreboot update start " + StateStore.today()
                    + (y > 0 ? (" 目标日期=" + y + "-" + m + "-" + d) : "") + " ===");

            Bitmap bmp;
            if (y > 0) {
                // 指定日期：只对日历壁纸有意义（照片与日期无关）
                bmp = StateStore.isPhotoWallpaper(ctx)
                        ? WallpaperSource.build(ctx)
                        : DarkCalendarBuilder.build(ctx, y, m, d);
            } else {
                // ★ 2026-12-29：统一走 WallpaperSource，按壁纸种类开关分派
                bmp = WallpaperSource.build(ctx);
            }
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
            // ★ 2026-12-27 改：不再写 last_update_day。
            //   last_update_day 表示「设备上的方案 A 壁纸数据是否已是今天」，
            //   而免重启链从不改 framework-res，写它会造成假记账：
            //   切回重启模式后，定时任务会误判「今天已更新」→ 不再刷方案 A。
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
