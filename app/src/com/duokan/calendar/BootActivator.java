package com.duokan.calendar;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.IBinder;
import android.util.Log;

/**
 * 开机自启用的「激活器」。
 *
 * ★ 为什么需要它（2026-12-27 实测）：
 *
 *   免重启链的常驻服务是后台 Service。开机时 BootReceiver 收到
 *   BOOT_COMPLETED 后直接启动它，AMS 会拒绝：
 *
 *     BootReceiver: ★ 警告：startForegroundService 后服务仍未出现在运行列表
 *
 *   实测对照（同一台设备、同一个进程、同一种调用方式）：
 *
 *     开机进程 + 只发广播                → 服务起不来
 *     开机进程 + 先起一个 Activity 再发 → 服务正常起来
 *     force-stop 后 + 只发广播           → 服务正常起来
 *
 *   结论：这是 Android 8.0 起的「后台执行限制」——
 *   App 没有前台 Activity 时，AMS 不允许它在后台启动 Service。
 *   system uid 在这个 ROM 上没有豁免（实测确认）。
 *
 *   所以开机时先用这个「透明 Activity」把进程提到前台，
 *   再启动常驻服务，然后立即 finish 退到后台。
 *
 * ★ 关键细节：必须在 onResume 里启动服务，不能在 onCreate 里。
 *   实测：在 onCreate 里调 startForegroundServiceAsUser 依然起不来
 *   （Activity 已被 AMS 创建，但还没被标记为 resumed/前台）；
 *   挪到 onResume 后正常。
 *
 *   这个 Activity 全透明、无标题、不在最近任务里显示，用户看不到。
 */
public class BootActivator extends Activity {

    private static final String TAG = "BootActivator";

    private boolean done = false;

    /**
     * ★ 绑定句柄。
     *
     * 2026-12-27 修：之前 bindService 之后从不 unbindService，
     * 导致后面切回「重启模式」时 stopService() 无效 ——
     * AMS 认为还有客户端绑着这个服务，不销毁它，
     * 于是悬浮层窗口一直 isOnScreen=true，会盖住方案 A 的图。
     *
     * 现象：日志明明打了「常驻服务已停止」，
     * 但 dumpsys 里 ServiceRecord 和 CalendarOverlay 窗口都还在。
     *
     * 修法：finish 前 unbindService，绑定只用来「确保 AMS 建出 ServiceRecord」，
     * 服务起来之后就不再需要绑定关系。
     */
    private android.content.ServiceConnection conn;
    private boolean bound;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);

        // 不显示任何界面
        try {
            getWindow().setBackgroundDrawable(null);
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (done) return;
        done = true;

        try {
            Context app = getApplicationContext();
            Log.i(TAG, "开机激活：尝试启动常驻服务");

            // 两条路都试：
            //   a) startForegroundServiceAsUser —— 正常服务启动
            //   b) bindService —— AMS 侧一定会创建 Service，
            //      不受「后台启动限制」影响，是兜底
            boolean ok = CalendarUpdater.startStandbyService(app);
            Log.i(TAG, "startForegroundServiceAsUser 返回 " + ok);

            try {
                Intent si = new Intent(app, StandbyCalendarService.class);
                conn = new android.content.ServiceConnection() {
                    @Override
                    public void onServiceConnected(ComponentName name, IBinder b) {
                        Log.i(TAG, "bindService 已连接 " + name);
                    }

                    @Override
                    public void onServiceDisconnected(ComponentName name) {
                        Log.i(TAG, "bindService 断开 " + name);
                    }
                };
                bound = app.bindService(si, conn, Context.BIND_AUTO_CREATE);
                Log.i(TAG, "bindService 返回 " + bound);
            } catch (Throwable t) {
                Log.e(TAG, "bindService 失败", t);
            }

            // 启动请求是异步的，等一会儿再退到后台，
            // 免得进程在 AMS 建立 ServiceRecord 之前就被判定为后台。
            new android.os.Handler(android.os.Looper.getMainLooper())
                    .postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            // ★ 先解绑：绑定只是为了保证 AMS 建出 ServiceRecord。
                            //   不解绑的话，之后切回「重启模式」时 stopService() 会失效
                            //   （AMS 认为还有客户端绑着），悬浮层会一直挂在屏幕上
                            //   盖住方案 A 的图。
                            try {
                                if (bound) {
                                    getApplicationContext().unbindService(conn);
                                    bound = false;
                                    Log.i(TAG, "bindService 已解绑");
                                }
                            } catch (Throwable t) {
                                Log.w(TAG, "unbindService 失败: " + t);
                            }
                            try {
                                finish();
                                Log.i(TAG, "开机激活完成，已退到后台");
                            } catch (Throwable t) {
                                Log.i(TAG, "finish 失败: " + t);
                            }
                        }
                    }, 8000);
        } catch (Throwable t) {
            Log.e(TAG, "开机激活失败", t);
            try {
                finish();
            } catch (Throwable ignored) {
            }
        }
    }
}
