package com.duokan.calendar;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * 开机自启：同时负责两条链。
 *
 * 2026-12-26 状态：两条链并存。
 *
 * 【重启更新链】(当前生产路线，recovery 路线)
 *   - 安排每日 05:10 闹钟
 *   - 开机后检查今天是否已更新，没有则立即补一次
 *   - 更新流程会 reboot recovery，进程被杀属正常现象
 *
 * 【免重启链】(研究方向，已技术闭环但视觉方案被用户否决)
 *   - 拉起 StandbyCalendarService 常驻服务
 *   - 服务在熄屏前实时生成当天图，无需 reboot
 *
 * 两条链状态键完全独立，互不干扰：
 *   last_update_day     ← 重启链
 *   standby_content_day ← 免重启链
 */
public class BootReceiver extends BroadcastReceiver {

    private static final String TAG = "BootReceiver";

    @Override
    public void onReceive(Context ctx, Intent intent) {
        Log.i(TAG, "boot: " + intent.getAction());

        // ---------- 重启更新链 ----------
        try {
            // ★ 设备重启后 AlarmManager 里的闹钟全部被清空，
            //   必须在开机时重新排一次，否则第二天不会再触发。
            CalendarUpdater.scheduleDaily(ctx);
        } catch (Throwable t) {
            Log.e(TAG, "排每日闹钟失败", t);
        }

        final Context appCtx = ctx.getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (StateStore.shouldAutoRun(appCtx)) {
                        Log.i(TAG, "not updated today, catch up now (fail="
                                + StateStore.failCount(appCtx) + ")");
                        CalendarUpdater.run(appCtx, true);
                    } else if (StateStore.isUpdatedToday(appCtx)) {
                        Log.i(TAG, "already up to date");
                    } else {
                        Log.w(TAG, "too many failures today, skip catch-up");
                    }
                } catch (Throwable t) {
                    Log.e(TAG, "boot check failed", t);
                }
            }
        }).start();

        // ---------- 免重启链 ----------
        // ★ 必须用 startForegroundService，不能用 startService（2026-12-27 实测）：
        //   开机时进程是「冷」的，AMS 把它判为 cached=true / empty=true，
        //   普通 startService 会被 AMS 静默跳过 —— 表现为
        //   `am startservice` 报 "Error: Not found; no service started"，
        //   Service.onCreate 从不执行，日志里只有「常驻服务已拉起」的假象。
        //   startForegroundService 会让 AMS 把进程提到前台服务优先级，
        //   Service 的 onCreate 必定执行（且我们已在 onCreate 里调 startForeground）。
        try {
            Intent svc = new Intent(ctx, StandbyCalendarService.class);
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                ctx.startForegroundService(svc);
            } else {
                ctx.startService(svc);
            }
            Log.i(TAG, "常驻服务已请求拉起（startForegroundService）");

            // 确认服务真的起来了（startForegroundService 不保证组件已创建）
            boolean alive = false;
            for (int i = 0; i < 10 && !alive; i++) {
                Thread.sleep(500);
                android.app.ActivityManager am =
                        (android.app.ActivityManager) ctx.getSystemService(
                                Context.ACTIVITY_SERVICE);
                if (am != null) {
                    java.util.List<android.app.ActivityManager.RunningServiceInfo> list =
                            am.getRunningServices(100);
                    if (list != null) {
                        for (android.app.ActivityManager.RunningServiceInfo si : list) {
                            if (si.service != null
                                    && si.service.getPackageName()
                                            .equals(ctx.getPackageName())) {
                                alive = true;
                                Log.i(TAG, "常驻服务运行中: " + si.service.getClassName());
                                break;
                            }
                        }
                    }
                }
            }
            if (!alive) {
                Log.e(TAG, "★ 警告：startForegroundService 后服务仍未出现在运行列表"
                        + "（免重启链可能未生效）");
            }
        } catch (Throwable t) {
            Log.e(TAG, "拉起常驻服务失败（免重启链不可用）", t);
        }
    }
}
