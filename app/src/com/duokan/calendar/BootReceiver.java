package com.duokan.calendar;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * 开机自启：按显示模式只启动需要的那一条链。
 *
 * 2026-12-27 加入显示模式开关后，两条链互斥：
 *
 * 【重启模式】（默认，方案 A，正式生产路线）
 *   - 安排每日 05:10 闹钟
 *   - 开机后检查今天是否已更新，没有则立即补一次
 *   - 更新流程会 reboot recovery，进程被杀属正常现象
 *   - **不拉起常驻服务**（悬浮层会遮住系统的方案 A 图）
 *
 * 【免重启模式】（研究中）
 *   - 拉起 StandbyCalendarService 常驻服务
 *   - 服务在熄屏前实时生成当天图，无需 reboot
 *   - **不排每日闹钟**（免重启靠服务自己跨天检测）
 *
 * 两条链状态键完全独立，互不干扰：
 *   last_update_day     ← 重启链
 *   standby_content_day ← 免重启链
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
        //   这个阶段本来也做不了什么（排闹钟要读设置、
        //   拉服务要起 Activity），直接返回，等 BOOT_COMPLETED 再来。
        try {
            StateStore.displayMode(ctx);
        } catch (Throwable t) {
            Log.w(TAG, "direct boot 阶段读不到状态（存储未解锁），本次跳过，"
                    + "等 BOOT_COMPLETED", t);
            return;
        }

        Log.i(TAG, "mode=" + StateStore.displayMode(ctx));

        final Context appCtx = ctx.getApplicationContext();
        if (StateStore.isNorebootMode(appCtx)) {
            // ---------- 免重启模式：只拉常驻服务 ----------
            //
            // ★ 只在 BOOT_COMPLETED（用户已解锁）时拉服务。
            //   LOCKED_BOOT_COMPLETED 属于 direct boot 阶段，
            //   此时不能启动 Activity（AMS 会拒绝），也就无法用
            //   「透明 Activity 激活」这条路径。
            String act2 = intent == null ? null : intent.getAction();
            if (Intent.ACTION_BOOT_COMPLETED.equals(act2)
                    || Intent.ACTION_MY_PACKAGE_REPLACED.equals(act2)) {
                startStandbyService(ctx);
            } else {
                Log.i(TAG, "免重启模式：等 BOOT_COMPLETED 再拉服务（当前 " + act2 + "）");
            }
            // ★ 免重启模式也要排每日闹钟（2026-12-27 改）。
            //   理由：跨天更新不能只依赖常驻进程的 poll 循环 ——
            //   进程被杀后 poll 就断了，而 START_STICKY 的重建会撞上
            //   后台启动限制。闹钟由系统持有，不依赖进程存活。
            //   设备重启后 AlarmManager 里的闹钟会全部清空，
            //   所以开机时必须重新排一次。
            try {
                CalendarUpdater.scheduleDaily(ctx);
            } catch (Throwable t) {
                Log.e(TAG, "排每日闹钟失败", t);
            }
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

    /**
     * 拉起免重启链的常驻服务。
     *
     * ★ 2026-12-27 实测：直接在这里启动服务是【不行的】。
     *
     *   Android 8.0 起的后台执行限制：App 没有前台 Activity 时，
     *   AMS 不允许后台启动 Service。system uid 在本 ROM 上没有豁免。
     *
     *   实测对照（同一进程、同一调用方式）：
     *     开机进程 + 只发广播             → 服务起不来
     *     开机进程 + 先起一个 Activity 再发 → 服务正常起来
     *
     *   所以改为启动透明 Activity（BootActivator），
     *   由它在 onCreate 里启动服务，然后自动 finish。
     */
    private void startStandbyService(Context ctx) {
        try {
            Intent act = new Intent(ctx, BootActivator.class);
            act.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                    | Intent.FLAG_ACTIVITY_NO_ANIMATION);
            ctx.startActivity(act);
            Log.i(TAG, "已启动开机激活 Activity（透明）");
        } catch (Throwable t) {
            Log.e(TAG, "启动激活 Activity 失败，回退到直接启动服务", t);
            try {
                CalendarUpdater.startStandbyService(ctx);
            } catch (Throwable t2) {
                Log.e(TAG, "拉起常驻服务失败（免重启链不可用）", t2);
            }
        }
    }
}
