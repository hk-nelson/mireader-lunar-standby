package com.duokan.calendar;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

import java.util.Calendar;

/**
 * 每日农历息屏图的调度与执行（recovery 路线）。
 *
 * 完整链路，全部在设备端完成，不需要电脑：
 *   1. 生成当天 1404x1872 黑底农历 PNG
 *   2. 用纯 Java ZIP 替换器把 PNG 写进 framework-res.apk 的 photo5..8
 *   3. 拷预制 OTA 包到 /cache/recovery/update.zip
 *   4. 写 /cache/recovery/command
 *   5. reboot recovery -> recovery 自动安装 -> 自动重启回 Android
 *
 * 幂等：同一天只做一次（StateStore）。
 */
public class CalendarUpdater {

    private static final String TAG = "CalUpdater";
    private static final String ACTION_UPDATE = "com.duokan.calendar.action.UPDATE";

    /** 保证同一时刻只有一个更新流程在跑 */
    private static final Object LOCK = new Object();

    // -----------------------------------------------------------------
    // 对外入口
    // -----------------------------------------------------------------

    /**
     * 执行一次完整更新（含 reboot recovery）。
     *
     * @param force true 时忽略「今天已更新」判断
     */
    public static boolean run(Context ctx, boolean force) {
        synchronized (LOCK) {
            if (!force && StateStore.isUpdatedToday(ctx)) {
                Log.i(TAG, "already updated today (" + StateStore.today() + "), skip");
                return true;
            }
            return doRun(ctx);
        }
    }

    private static boolean doRun(Context ctx) {
        try {
            Log.i(TAG, "=== daily update start " + StateStore.today() + " ===");

            RecoveryUpdater.Result r = RecoveryUpdater.runFull(ctx, true, new Runnable() {
                @Override
                public void run() {
                    // reboot 前落盘「今天已更新」，否则进程被杀会丢标记，
                    // recovery 装完重启回来后会重复更新。
                    StateStore.markUpdatedToday(ctx);
                    Log.i(TAG, "state marked updated today (pre-reboot)");
                }
            });
            Log.i(TAG, "recovery updater ok=" + r.ok + " step=" + r.step + " msg=" + r.message);

            if (!r.ok) {
                int fail = StateStore.markAttempt(ctx, false);
                Log.e(TAG, "update failed at step " + r.step + " (fail=" + fail + ")");
                return false;
            }

            Log.i(TAG, "=== daily update done, ok=true ===");
            return true;
        } catch (Throwable t) {
            StateStore.markAttempt(ctx, false);
            Log.e(TAG, "daily update failed", t);
            return false;
        }
    }

    // -----------------------------------------------------------------
    // 调度
    // -----------------------------------------------------------------

    /** 安排每天 05:10 更新（避开整点，减少与其它定时任务冲突） */
    public static void scheduleDaily(Context ctx) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) {
            Log.e(TAG, "no AlarmManager");
            return;
        }
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, 5);
        cal.set(Calendar.MINUTE, 10);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        if (cal.getTimeInMillis() <= System.currentTimeMillis()) {
            cal.add(Calendar.DAY_OF_YEAR, 1);
        }
        PendingIntent pi = pendingIntent(ctx);
        am.setInexactRepeating(AlarmManager.RTC_WAKEUP,
                cal.getTimeInMillis(), AlarmManager.INTERVAL_DAY, pi);
        Log.i(TAG, "daily alarm scheduled at " + cal.getTime());
    }

    /** 立即触发一次（用于测试 / 开机补偿） */
    public static void triggerNow(Context ctx) {
        try {
            PendingIntent pi = pendingIntent(ctx);
            pi.send();
        } catch (Throwable t) {
            Log.e(TAG, "trigger failed", t);
        }
    }

    private static PendingIntent pendingIntent(Context ctx) {
        Intent i = new Intent(ctx, UpdateReceiver.class);
        i.setAction(ACTION_UPDATE);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getBroadcast(ctx, 1001, i, flags);
    }
}
