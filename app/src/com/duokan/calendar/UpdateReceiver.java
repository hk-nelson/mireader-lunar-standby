package com.duokan.calendar;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * 每日定时更新的接收端。
 *
 * 注意：整个流程会触发 reboot recovery，进程会被杀掉，属正常现象。
 */
public class UpdateReceiver extends BroadcastReceiver {
    private static final String TAG = "UpdateReceiver";

    /** 广播可带 extra "force"=true，忽略「今天已更新」判断强制重跑（调试/手动用）。 */
    public static final String EXTRA_FORCE = "force";

    @Override
    public void onReceive(Context ctx, Intent intent) {
        Log.i(TAG, "update triggered: " + intent.getAction()
                + " last=" + StateStore.lastUpdateDay(ctx));
        final boolean force = intent != null
                && intent.getBooleanExtra(EXTRA_FORCE, false);
        // 用独立线程，避免 ANR（生成 PNG + patch 71MB APK 需要几秒）
        final Context appCtx = ctx.getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                // ★ 必须在 reboot 之前排下一天的闹钟。
                //   原因：setExactAndAllowWhileIdle 是单次闹钟（不重复），
                //   而且设备重启后 AlarmManager 里的闹钟会全部清空，
                //   必须在重启前排好才能保证明天同一时刻还会触发。
                CalendarUpdater.rearmNextDay(appCtx);

                // ★ 按显示模式分派：免重启模式不重启设备。
                //   重启模式走 SRC_SCHEDULED —— 2026-12-28 起，
                //   定时任务到点【无条件】执行更新并重启，不再因为
                //   「今天已更新过」而 skip。
                boolean ok;
                if (StateStore.isNorebootMode(appCtx)) {
                    ok = NorebootUpdater.run(appCtx, force);
                } else {
                    ok = CalendarUpdater.run(appCtx, force,
                            CalendarUpdater.SRC_SCHEDULED);
                }
                Log.i(TAG, "update result ok=" + ok
                        + " mode=" + StateStore.displayMode(appCtx));
            }
        }).start();
    }
}
