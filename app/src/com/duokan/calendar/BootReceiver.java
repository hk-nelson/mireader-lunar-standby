package com.duokan.calendar;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * 开机自启：按启用模式只启动需要的那一条链。
 *
 * 2026-12-27 加入启用模式开关后，两条链互斥：
 *
 * 【重启模式】（默认，方案 A，正式生产路线）
 *   - 安排每日 05:10 闹钟
 *   - 开机后检查今天是否已更新，没有则立即补一次
 *   - 更新流程会 reboot recovery，进程被杀属正常现象
 *
 * 【免重启模式】（路线丙）
 *   - 安排每日 05:10 闹钟（与重启模式同一条 AlarmManager 入口）
 *   - 到点由 UpdateReceiver 分流到 RouteCUpdater，写运行时目录
 *   - **不需要常驻服务** —— 路线丙由 LSPosed 在系统链内接管，
 *     换图不依赖 App 进程存活
 *
 * 两条链状态键完全独立，互不干扰：
 *   last_update_day     ← 重启链
 *   standby_content_day ← 免重启链
 *
 * ★ 2026-12-29 路线决策：删除免重启悬浮层路线（StandbyCalendarService
 *   / BootActivator），免重启模式改走路线丙。
 *   详见 docs/ROUTE-DECISION-2026-12-29.md
 */
public class BootReceiver extends BroadcastReceiver {

    private static final String TAG = "BootReceiver";

    @Override
    public void onReceive(Context ctx, Intent intent) {
        String act = intent == null ? null : intent.getAction();
        Log.i(TAG, "boot: " + act);

        // ★ 2026-12-29 修 BUG：direct boot 阶段（LOCKED_BOOT_COMPLETED）
        //   凭据加密存储还没解锁，SharedPreferences 读不了，
        //   一读就抛 IllegalStateException → receiver 崩溃。
        //   这个阶段本来也做不了什么（排闹钟要读设置），
        //   直接返回，等 BOOT_COMPLETED 再来。
        try {
            StateStore.displayMode(ctx);
        } catch (Throwable t) {
            Log.w(TAG, "direct boot 阶段读不到状态（存储未解锁），本次跳过，"
                    + "等 BOOT_COMPLETED", t);
            return;
        }

        Log.i(TAG, "mode=" + StateStore.displayMode(ctx));

        final Context appCtx = ctx.getApplicationContext();

        // ★ 设备重启后 AlarmManager 里的闹钟全部被清空，
        //   必须在开机时重新排一次，否则第二天不会再触发。
        //   两种模式都需要（两条链共用同一条 AlarmManager 入口）。
        try {
            CalendarUpdater.scheduleDaily(ctx);
        } catch (Throwable t) {
            Log.e(TAG, "排每日闹钟失败", t);
        }

        if (StateStore.isNorebootMode(appCtx)) {
            // ---------- 免重启模式（路线丙）：只排闹钟，不补更 ----------
            //
            // ★ 路线丙不需要常驻服务（旧路线的悬浮层已删除）。
            //   换图由系统链内的 LSPosed hook 接管，与 App 进程存活无关。
            //   补更也不需要 —— 免重启链不做 recovery 重启，
            //   没必要在开机时主动生成 PNG；
            //   下一次正常息屏时 hook 会读到当前运行时目录里的图。
            Log.i(TAG, "免重启模式（路线丙）：已排每日闹钟，不拉常驻服务、不补更");
            return;
        }

        // ---------- 重启模式：闹钟 + 补更，不拉常驻服务 ----------
        try {
            // ★ 设备重启后 AlarmManager 里的闹钟全部被清空，
            //   必须在开机时重新排一次，否则第二天不会再触发。
            CalendarUpdater.scheduleDaily(ctx);
        } catch (Throwable t) {
            Log.e(TAG, "排每日闹钟失败", t);
        }

        // ★ 2026-12-29 修 BUG：MY_PACKAGE_REPLACED（装/升级本 App）
        //   不应该触发「开机补更」—— 补更的语义是「设备重启后，
        //   定时任务该跑而没跑上的补偿」，只适用于真正的开机。
        //   装 APK 时补更 = 用户装完 App 设备立刻自己重启，
        //   正好打断实测（而且新版 App 刚装上、设置都还没调）。
        //   这里只排闹钟，补更留给真正的 BOOT_COMPLETED。
        if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(act)) {
            Log.i(TAG, "MY_PACKAGE_REPLACED：只排闹钟，不做补更"
                    + "（避免装完 App 立刻自动重启）");
            return;
        }

        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (StateStore.shouldAutoRun(appCtx)) {
                        Log.i(TAG, "not updated today, catch up now (连续失败 "
                                + StateStore.failCount(appCtx) + " 天)");
                        // 开机补更 = 定时任务该跑而没跑上的补偿，
                        // 语义等同定时任务 → SRC_SCHEDULED（到点必执行）。
                        // 注意 shouldAutoRun 已判断「今天没更新过」，
                        // 所以开机不会因为「今天已更新」而重复重启。
                        CalendarUpdater.run(appCtx, true,
                                CalendarUpdater.SRC_SCHEDULED);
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
    }
}
