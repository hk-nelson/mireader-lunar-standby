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
            // ★ 2026-12-29 新增：reset_all（重置全部设置为出厂默认）
            boolean wantsResetAll = intent.getBooleanExtra("reset_all", false);

            // ---------- 操作 1b：重置全部设置为出厂默认 ----------
            //
            // ★ 必须放在「查询当前设置」这个 return 之前 ——
            //   否则带 reset_all 参数时会落进「无参数 → 查询 → return」，
            //   重置分支永远执行不到（这是 2026-12-29 实机发现的 bug）。
            //
            // 用途：rollback.sh state 分支。
            //   `pm clear` 对跑在 android.uid.system 的本 App 是假成功
            //   （返回 Success 但状态没清），只能靠 App 自己清。
            if (wantsResetAll) {
                StateStore.resetAllSettings(appCtx);
                Log.i(TAG, "reset_all done, mode=" + StateStore.displayMode(appCtx)
                        + ", wallpaper=" + StateStore.wallpaperType(appCtx)
                        + ", photo=" + StateStore.photoIndex(appCtx)
                        + ", last=" + StateStore.lastUpdateDay(appCtx));
                return;
            }

            if (!hasTime && !hasDate && !wantsForce && !wantsSvc && !wantsReset) {
                // ★ 2026-12-29：把模式与壁纸种类也输出出来。
                //   rollback.sh check 需要读这些状态来判断设备实际处于哪条链，
                //   但 shared_prefs 对 shell（uid 2000）不可读
                //   —— App 跑在 android.uid.system，run-as 用不了。
                //   走 App 自己的查询广播是唯一可靠途径。
                Log.i(TAG, "current settings → update time "
                        + StateStore.updateHour(appCtx) + ":"
                        + StateStore.updateMinute(appCtx)
                        + ", last update=" + StateStore.lastUpdateDay(appCtx)
                        + ", standby=" + StateStore.standbyContentDay(appCtx)
                        + ", mode=" + StateStore.displayMode(appCtx)
                        + ", wallpaper=" + StateStore.wallpaperType(appCtx)
                        + ", photo=" + StateStore.photoIndex(appCtx));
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

            // 可选：回报路线丙的运行时图片是否就绪。
            // （免重启悬浮层路线已于 2026-12-29 删除，
            //   不再有常驻服务可查 —— 改为查运行时目录里的 PNG。）
            if (intent.getBooleanExtra(EXTRA_START_SERVICE, false)) {
                try {
                    boolean has = RouteCUpdater.hasRuntimeImage(appCtx);
                    Log.i(TAG, "route-c runtime image → " + has
                            + " path=" + RouteCUpdater.TARGET_PATH);
                } catch (Throwable t) {
                    Log.e(TAG, "route-c runtime check failed", t);
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "set time failed", t);
        }
    }
}
