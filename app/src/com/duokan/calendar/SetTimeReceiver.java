package com.duokan.calendar;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * 运行时修改「每日自动更新时刻」的入口。
 *
 * 用途：不用重建 APK、不用进 UI 面板就能改每天几点自动更新，
 * 并立刻重排闹钟。方便当场把触发时刻调到「修好后 5 分钟」做验证。
 *
 * 用法（adb shell）：
 *   am broadcast -a com.duokan.calendar.action.SET_TIME \
 *      --ei hour 5 --ei minute 35 -n com.duokan.calendar/.SetTimeReceiver
 *
 * 可选 extra：
 *   force=true  → 改完时间立刻触发一次更新（忽略「今天已更新」）
 */
public class SetTimeReceiver extends BroadcastReceiver {

    private static final String TAG = "SetTimeReceiver";
    public static final String ACTION_SET_TIME = "com.duokan.calendar.action.SET_TIME";
    public static final String EXTRA_HOUR = "hour";
    public static final String EXTRA_MINUTE = "minute";
    public static final String EXTRA_FORCE = "force";
    /** 是否顺便拉起免重启链常驻服务并回报状态 */
    public static final String EXTRA_START_SERVICE = "start_service";
    /**
     * 是否清掉「今天已更新」标记。
     * 验证定时器到点真实触发时必须先清，
     * 否则到点会走 skip 分支，看不出有没有真的更新。
     */
    public static final String EXTRA_RESET = "reset";
    /**
     * 生成指定日期的息屏图并刷进 recovery（会触发重启）。
     *
     * 用途：验证「到点是否真的更新了壁纸」时，需要先把壁纸改成别的日期
     *      （比如昨天），这样到点后 md5 变化才是铁证。
     *
     * extra: year / month / day（缺省用设备当天）
     */
    public static final String EXTRA_SET_DATE = "set_date";

    @Override
    public void onReceive(Context ctx, Intent intent) {
        final Context appCtx = ctx.getApplicationContext();
        try {
            // ---------- 操作 1：查询当前设置（不带任何参数时默认查）----------
            boolean hasTime = intent.hasExtra(EXTRA_HOUR) || intent.hasExtra(EXTRA_MINUTE);
            boolean hasDate = intent.getBooleanExtra(EXTRA_SET_DATE, false);
            boolean wantsForce = intent.getBooleanExtra(EXTRA_FORCE, false);
            boolean wantsSvc = intent.getBooleanExtra(EXTRA_START_SERVICE, false);
            boolean wantsReset = intent.getBooleanExtra(EXTRA_RESET, false);

            if (!hasTime && !hasDate && !wantsForce && !wantsSvc && !wantsReset) {
                Log.i(TAG, "current settings → update time "
                        + StateStore.updateHour(appCtx) + ":"
                        + StateStore.updateMinute(appCtx)
                        + ", last update=" + StateStore.lastUpdateDay(appCtx)
                        + ", standby=" + StateStore.standbyContentDay(appCtx));
                return;
            }

            // ---------- 操作 2：改每日自动更新时刻 ----------
            if (hasTime) {
                int hour = intent.getIntExtra(EXTRA_HOUR, -1);
                int minute = intent.getIntExtra(EXTRA_MINUTE, -1);
                if (hour < 0 || hour > 23 || minute < 0 || minute > 59) {
                    Log.e(TAG, "invalid time " + hour + ":" + minute
                            + ", expect --ei hour 0-23 --ei minute 0-59");
                    return;
                }
                StateStore.setUpdateTime(appCtx, hour, minute);
                Log.i(TAG, "update time set to " + hour + ":" + minute
                        + ", alarm rearmed");
            }

            // ---------- 操作 3：清掉「今天已更新」标记 ----------
            if (wantsReset) {
                StateStore.clearUpdateMark(appCtx);
                Log.i(TAG, "update mark cleared, last="
                        + StateStore.lastUpdateDay(appCtx));
            }

            // ---------- 操作 4：生成指定日期的息屏图并刷进 recovery ----------
            if (hasDate) {
                final int y = intent.getIntExtra("year", 0);
                final int m = intent.getIntExtra("month", 0);
                final int d = intent.getIntExtra("day", 0);
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            java.util.Calendar c = java.util.Calendar.getInstance();
                            int yy = y > 0 ? y : c.get(java.util.Calendar.YEAR);
                            int mm = m > 0 ? m : c.get(java.util.Calendar.MONTH) + 1;
                            int dd = d > 0 ? d : c.get(java.util.Calendar.DAY_OF_MONTH);
                            Log.i(TAG, "build wallpaper for " + yy + "-" + mm + "-" + dd);
                            DarkCalendarBuilder.setTestDate(yy, mm, dd);
                            RecoveryUpdater.Result r = RecoveryUpdater.runFull(
                                    appCtx, true, new Runnable() {
                                        @Override
                                        public void run() {
                                            // 不写「今天已更新」标记：
                                            // 这是手动刷图，不算每日自动更新
                                        }
                                    });
                            Log.i(TAG, "set_date result ok=" + r.ok
                                    + " step=" + r.step + " msg=" + r.message);
                        } catch (Throwable t) {
                            Log.e(TAG, "set_date failed", t);
                        }
                    }
                }).start();
                return;
            }

            if (wantsForce) {
                final boolean force = true;
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        // 手动调试广播，语义等同手动触发 → SRC_MANUAL
                        CalendarUpdater.run(appCtx, force, CalendarUpdater.SRC_MANUAL);
                    }
                }).start();
            }

            // 可选：顺便拉起免重启链常驻服务并回报实际状态。
            // （这个 ROM 上 `am startservice` 报 Not found 不可信，
            //   必须从 app 内部启动才能真正验证。）
            if (intent.getBooleanExtra(EXTRA_START_SERVICE, false)) {
                try {
                    Intent svc = new Intent(appCtx, StandbyCalendarService.class);
                    if (android.os.Build.VERSION.SDK_INT >= 26) {
                        appCtx.startForegroundService(svc);
                    } else {
                        appCtx.startService(svc);
                    }
                    Thread.sleep(1500);
                    android.app.ActivityManager am =
                            (android.app.ActivityManager) appCtx.getSystemService(
                                    Context.ACTIVITY_SERVICE);
                    String found = "(none)";
                    if (am != null) {
                        java.util.List<android.app.ActivityManager.RunningServiceInfo> list =
                                am.getRunningServices(200);
                        if (list != null) {
                            for (android.app.ActivityManager.RunningServiceInfo si : list) {
                                if (si.service != null && si.service.getPackageName()
                                        .equals(appCtx.getPackageName())) {
                                    found = si.service.getClassName();
                                    break;
                                }
                            }
                        }
                    }
                    Log.i(TAG, "service check → " + found);
                } catch (Throwable t) {
                    Log.e(TAG, "start service failed", t);
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "set time failed", t);
        }
    }
}
