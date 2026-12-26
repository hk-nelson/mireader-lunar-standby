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
                boolean ok = CalendarUpdater.run(appCtx, force);
                Log.i(TAG, "update result ok=" + ok);
            }
        }).start();
    }
}
