package com.duokan.calendar;

import android.app.Application;
import android.content.Intent;
import android.util.Log;

/**
 * 进程启动即按启用模式同步重启闹钟。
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
            // ★ 2026-12-29 路线决策修正（老大明确要求）：
            //   「免重启模式跟闹钟无关」。
            //
            //   applyScheduleForMode 按当前启用模式分流：
            //     重启模式   → 排每日闹钟（跨天更新靠它）
            //     免重启模式 → 取消闹钟（路线丙模块自己管跨天）
            //
            //   不再需要拉起常驻服务（旧免重启悬浮层路线已删除，
            //   路线丙由 LSPosed 在系统链内接管，与 App 进程存活无关）。
            CalendarUpdater.applyScheduleForMode(this);
        } catch (Throwable t) {
            Log.w("CalendarApp", "启动时按模式同步每日闹钟失败", t);
        }
    }
}
