package com.duokan.calendar;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 每日定时更新的接收端。
 *
 * 注意：整个流程会触发 reboot recovery，进程会被杀掉，属正常现象。
 *
 * ============================================================
 * ★ 2026-12-28 息屏不重启的修复（真机实测复现后修正）
 * ============================================================
 *
 * 【现象】
 *   21:26 闹钟准时到点，设备全程熄屏、毫无动静；
 *   直到 21:32 手动按电源键点亮屏幕，设备才开始走更新链并重启。
 *
 * 【取证】
 *   - dumpsys batterystats:
 *       "Wakeup alarm *walarm*:com.duokan.calendar.action.UPDATE: 1 times"
 *       "Wake lock *alarm*: 184ms (2 times)"
 *     → 闹钟【确实唤醒了设备】，CPU 确实醒过，不是 ROM 不投 alarm。
 *   - /system/framework/framework-res.apk 写盘时间 = 21:32（而非 21:26）
 *     → 整条更新链（生成→patch 71MB→写盘）都是在下一次真实唤醒
 *       之后才执行的，说明线程在休眠期间被冻住了。
 *
 * 【根因】
 *   原实现是「onReceive 里 new Thread(...).start() 然后立刻 return」。
 *   Android 8.1 起，广播 onReceive 一返回，AMS 就认为这个 App 空闲：
 *     - 裸线程不属于任何受管控的执行上下文，进程随时被回收；
 *     - 设备随即进入深度休眠，CPU 被挂起，裸线程冻结在原地。
 *   而本项目里做对了的 NorebootReceiver 早就用了 goAsync()，注释写得很清楚：
 *     "必须 goAsync()：广播返回后进程会被 AMS 判为空闲回收，服务就死了。"
 *
 * 【修复】两道锁
 *   1) goAsync()：让 AMS 在 PendingResult.finish() 之前不把本进程当空闲，
 *      不回收、也不允许进入深度休眠。
 *   2) PARTIAL_WAKE_LOCK：显式阻止 CPU 进入 suspend，直到 reboot 请求发出。
 *      ★ 只挡住 CPU suspend，【不会点亮屏幕】，e-ink 仍然保持全黑。
 *
 * 【耗电代价】可忽略
 *   本机实测（dumpsys batterystats --charged）：
 *     Screen off discharge: 8.00 mAh/h  →  息屏基线约 192 mAh/天
 *   WakeLock 只在 alarm 投递到 reboot 请求发出之间持有，实测约 5～6 秒：
 *     8s × (4 mAh/h ÷ 3600) ≈ 0.009 mAh   →  占每日耗电约 0.005%
 *   真正的耗电大头是重启本身（约 30～50 mAh/次），而那是本功能的目的。
 *
 * 【安全阀】
 *   - WakeLock 用 acquire(timeout) 版本，即使异常也不会永久持有。
 *   - Watchdog 线程：后台线程若超时未收尾，强制 finish PendingResult，
 *     避免 AMS 一直吊着广播（超时会弹 ANR）。
 *   - reboot 请求一发出就 finally 释放 WakeLock。
 */
public class UpdateReceiver extends BroadcastReceiver {
    private static final String TAG = "UpdateReceiver";

    /** 广播可带 extra "force"=true，忽略去重判断强制重跑（调试/手动用）。 */
    public static final String EXTRA_FORCE = "force";

    /** PARTIAL_WAKE_LOCK 最长持有时间：够跑完 patch 71MB APK 即可 */
    private static final long WAKE_LOCK_TIMEOUT_MS = 120000L;

    /**
     * 后台线程最长允许时间。留出余量给 AMS 的广播超时
     * （前台广播 10s），避免超时弹 ANR。
     */
    private static final long PENDING_TIMEOUT_MS = 8000L;

    /** 保证 PendingResult 只 finish 一次（工作线程 + watchdog 竞争） */
    private final AtomicBoolean finished = new AtomicBoolean(false);

    private PowerManager.WakeLock wakeLock;

    @Override
    public void onReceive(Context ctx, Intent intent) {
        final long t0 = SystemClock.uptimeMillis();
        Log.i(TAG, "update triggered: " + (intent == null ? "null" : intent.getAction())
                + " last=" + StateStore.lastUpdateDay(ctx));

        final boolean force = intent != null
                && intent.getBooleanExtra(EXTRA_FORCE, false);
        final Context appCtx = ctx.getApplicationContext();

        // ==========================================================
        // 第 1 道锁：PARTIAL_WAKE_LOCK
        //   必须【在 onReceive 内同步】获取 —— 一旦 onReceive 返回，
        //   系统可能立刻进入深度休眠，那时再获取就晚了。
        //   PARTIAL_WAKE_LOCK 不会点亮屏幕。
        // ==========================================================
        acquireWakeLock(appCtx);

        // ==========================================================
        // 第 2 道锁：goAsync()
        //   让 AMS 在 finish() 之前不把本进程判为空闲、不回收、不允许深度休眠。
        // ==========================================================
        final PendingResult pendingResult = goAsync();

        // ==========================================================
        // 排次日闹钟 —— 放这里同步做（不是后台线程里）。
        //   理由：setExactAndAllowWhileIdle 是单次闹钟，设备重启后
        //   AlarmManager 里的闹钟会全部清空。若这一步放在后台线程里，
        //   而线程恰好在休眠中被冻住，明天就再也不会自动触发了。
        //   同步执行只要几毫秒，且这一步失败也不影响本次更新。
        //
        // ★ 2026-12-29 路线决策修正（老大明确要求）：
        //   「免重启模式跟闹钟无关」。
        //   → 只有重启模式才重排。免重启模式下这里要【取消】闹钟，
        //     因为免重启模式本来就不该有闹钟在跑；
        //     若因历史遗留还挂着（用户先前在重启模式排过），
        //     顺手续掉，避免触发一次无意义的 root 拷贝。
        // ==========================================================
        try {
            if (StateStore.isNorebootMode(appCtx)) {
                CalendarUpdater.cancelDaily(appCtx);
                Log.i(TAG, "免重启模式：不重排每日闹钟，已确保取消");
            } else {
                CalendarUpdater.rearmNextDay(appCtx);
            }
        } catch (Throwable t) {
            Log.e(TAG, "rearmNextDay failed", t);
        }

        // 后台执行耗时部分：生成 PNG + patch 71MB APK + 写盘 + reboot
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    boolean ok;
                    if (StateStore.isNorebootMode(appCtx)) {
                        // ★ 免重启模式（路线丙）：写运行时目录，不重启。
                        //   已删除旧的 App 自建悬浮层实现。
                        ok = RouteCUpdater.run(appCtx, force);
                    } else {
                        // ★ 定时任务走 SRC_SCHEDULED —— 到点无条件执行并重启，
                        //   不因「今天已更新过」而 skip。
                        ok = CalendarUpdater.run(appCtx, force,
                                CalendarUpdater.SRC_SCHEDULED);
                    }
                    Log.i(TAG, "update result ok=" + ok
                            + " mode=" + StateStore.displayMode(appCtx)
                            + " elapsed=" + (SystemClock.uptimeMillis() - t0) + "ms");
                } catch (Throwable t) {
                    Log.e(TAG, "update crashed", t);
                } finally {
                    // reboot 已请求（或已失败），放开 CPU 让系统正常走重启流程
                    releaseWakeLock();
                    finishPending(pendingResult);
                    Log.i(TAG, "broadcast finished, elapsed="
                            + (SystemClock.uptimeMillis() - t0) + "ms");
                }
            }
        }, "cal-update").start();

        // ==========================================================
        // Watchdog：后台线程若卡住，强制结束 PendingResult。
        //   否则 AMS 会一直吊着这个广播直到超时，弹 ANR 对话框
        //   ——那会把屏幕点亮，反而破坏「息屏静默重启」的目标。
        // ==========================================================
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(PENDING_TIMEOUT_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                // ★ 注意：这里【不释放 WakeLock】。
                //   工作线程可能还在 patch 71MB APK（实测约 6 秒，
                //   慢时更久），此时释放 wakelock 会让 CPU 立刻进 suspend，
                //   线程又被冻住 —— 正好是这次要修的 bug。
                //   WakeLock 自身有 acquire(120000) 的超时兜底，
                //   不会永久持有。
                Log.w(TAG, "watchdog: pending result timeout after "
                        + PENDING_TIMEOUT_MS + "ms, force finish");
                finishPending(pendingResult);
            }
        }, "cal-watchdog").start();
    }

    /** 获取 PARTIAL_WAKE_LOCK，阻止 CPU 进入 suspend（不点亮屏幕）。 */
    private void acquireWakeLock(Context ctx) {
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            if (pm == null) {
                Log.w(TAG, "power manager is null");
                return;
            }
            if (wakeLock == null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,
                        "calendar:update");
                wakeLock.setReferenceCounted(false);
            }
            if (!wakeLock.isHeld()) {
                // 带超时的 acquire：即使异常也不会永久持有
                wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS);
                Log.i(TAG, "PARTIAL_WAKE_LOCK acquired, timeout="
                        + WAKE_LOCK_TIMEOUT_MS + "ms");
            }
        } catch (Throwable t) {
            Log.e(TAG, "acquire wakelock failed", t);
        }
    }

    private void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
                Log.i(TAG, "PARTIAL_WAKE_LOCK released");
            }
        } catch (Throwable t) {
            Log.e(TAG, "release wakelock failed", t);
        }
    }

    /** 只 finish 一次。 */
    private void finishPending(PendingResult pendingResult) {
        if (pendingResult == null) {
            return;
        }
        if (finished.compareAndSet(false, true)) {
            try {
                pendingResult.finish();
            } catch (Throwable t) {
                Log.e(TAG, "finish pending result failed", t);
            }
        }
    }
}
