package com.duokan.calendar;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * 开机自启：开机后重新安排每日闹钟，
 * 并立即检查一次今天的图是否已经是最新（避免关机跨天导致漏更新）。
 */
public class BootReceiver extends BroadcastReceiver {
    private static final String TAG = "BootReceiver";

    @Override
    public void onReceive(Context ctx, Intent intent) {
        Log.i(TAG, "boot: " + intent.getAction());
        CalendarUpdater.scheduleDaily(ctx);

        // 检查今天是否已更新过；没有则立即补一次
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
    }
}
