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

    /** 每日更新时刻（时）。默认值，最终以 StateStore 里存的值为准。 */
    public static final int UPDATE_HOUR = 5;
    /** 每日更新时刻（分）。默认值，最终以 StateStore 里存的值为准。 */
    public static final int UPDATE_MINUTE = 10;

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

    /**
     * 安排每天 UPDATE_HOUR:UPDATE_MINUTE 更新。
     *
     * ★ 关键坑（2026-12-27 实测踩到）：
     *   原来用的是 setInexactRepeating()，Android 8.1 会给它强制加一个
     *   最长 18 小时的延迟窗口。dumpsys alarm 实测：
     *       when=2026-12-27 05:10:00
     *       window=+18h0m0s0ms        ← 系统强加
     *   结果名义上的 05:10 根本不会按时响（最早 23:10 之后）。
     *   换成 setExactAndAllowWhileIdle() —— 精确唤醒、不受 doze 推迟。
     *
     * 注意：setExactAndAllowWhileIdle 是单次闹钟，不能传 interval，
     * 所以每次触发后要重新排下一天的（见 rearmNextDay()）。
     */
    public static void scheduleDaily(Context ctx) {
        scheduleDaily(ctx, StateStore.updateHour(ctx), StateStore.updateMinute(ctx));
    }

    /** 排下一次闹钟；hour/minute 指定的时刻若已过则顺延到明天。 */
    public static void scheduleDaily(Context ctx, int hour, int minute) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) {
            Log.e(TAG, "no AlarmManager");
            return;
        }
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, hour);
        cal.set(Calendar.MINUTE, minute);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        if (cal.getTimeInMillis() <= System.currentTimeMillis()) {
            cal.add(Calendar.DAY_OF_YEAR, 1);
        }
        PendingIntent pi = pendingIntent(ctx);
        try {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,
                    cal.getTimeInMillis(), pi);
            Log.i(TAG, "daily alarm scheduled at " + cal.getTime()
                    + " (exact, setExactAndAllowWhileIdle)");
        } catch (Throwable t) {
            // 极少数 ROM 上 setExactAndAllowWhileIdle 会抛
            // SecurityException（缺 SCHEDULE_EXACT_ALARM），退回 inexact
            // 至少还能跑，只是不保证准点。
            Log.e(TAG, "setExactAndAllowWhileIdle failed, fallback to inexact", t);
            am.setInexactRepeating(AlarmManager.RTC_WAKEUP,
                    cal.getTimeInMillis(), AlarmManager.INTERVAL_DAY, pi);
        }
    }

    /**
     * 重新排下一天的闹钟。
     *
     * 必须在每次触发后调用 —— 因为 setExactAndAllowWhileIdle 不重复。
     * 这个方法在两处调用：
     *   1. UpdateReceiver 触发后（更新流程跑完，即使后面要重启也要先排好）
     *   2. BootReceiver 开机时（设备重启后 AlarmManager 的闹钟会全部清空）
     */
    public static void rearmNextDay(Context ctx) {
        try {
            scheduleDaily(ctx);
        } catch (Throwable t) {
            Log.e(TAG, "rearm failed", t);
        }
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
