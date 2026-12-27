package com.duokan.calendar;

import android.app.Application;
import android.content.Intent;
import android.util.Log;

/**
 * 进程启动即补排每日闹钟。
 *
 * ★ 为什么需要（2026-12-27 实测发现）：
 *   AlarmManager 里的闹钟在 App 进程被 force-stop 或被系统杀时
 *   会**一并被取消**，且不会自动恢复。
 *   后果：某天用户/system 清掉进程后，之后就再也不会自动更新息屏图，
 *   而且没有任何报错 —— 看起来「就是突然不更新了」。
 *
 *   重启链自身有两条兜底：
 *     ① BootReceiver（开机时排）
 *     ② UpdateReceiver 每次触发后重排下一天
 *   但「进程被杀且设备没重启」这条路没人管。
 *
 *   Application.onCreate 是最早能拿到的执行点，幂等补排一次最省事
 *   （同一个 PendingIntent，重复排只是覆盖，不会产生多个闹钟）。
 */
public class CalendarApp extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        try {
            // ★ 2026-12-27：按显示模式分派。
            //   重启模式 → 补排每日闹钟。
            //   免重启模式 → 同样要补排闹钟！
            //     免重启链的跨天更新也依赖这个闹钟
            //     （AlarmManager → UpdateReceiver → NorebootUpdater），
            //     不再只依赖常驻服务的 poll 循环。
            //     同时确保常驻服务在跑（负责显示和熄屏前加载）。
            if (StateStore.isNorebootMode(this)) {
                Log.i("CalendarApp", "免重启模式：补排每日闹钟 + 确保常驻服务在运行");
                CalendarUpdater.scheduleDaily(this);
                CalendarUpdater.startStandbyService(this);
            } else {
                CalendarUpdater.scheduleDaily(this);
            }
        } catch (Throwable t) {
            Log.w("CalendarApp", "启动时补排每日闹钟失败", t);
        }
    }
}
