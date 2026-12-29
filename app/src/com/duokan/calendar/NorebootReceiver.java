package com.duokan.calendar;


/*
 * ============================================================
 * ★★★ 已作废 / 冻结（2026-12-29 路线决策）
 *
 *   本文件属于【免重启悬浮层路线】，该路线已作废。
 *
 *   作废原因：App 自建 Surface（type=2010）与系统 SuspendLogo
 *   （type=2006）是两条平行链，互不参与对方的合成与 e-ink 提交流程，
 *   导致「显示不等价」，且叠加层随熄屏次数增加会彻底消失。
 *
 *   主线改走【路线丙】：LSPosed hook 系统原生 LunarCalendarView，
 *   接管系统自己那条链。详见 docs/ROUTE-DECISION-2026-12-29.md
 *
 *   代码保留不删，理由：
 *     ① 免重启链从未转正（默认模式一直是 reboot）
 *     ② 删除要动 20+ 处引用，重启链的 AlarmManager 排程共用其中一部分
 *     ③ 路线丙万一失败时的备用思考路径
 *     ④ 删代码风险 >> 留着不用的风险
 *
 *   处置：路线丙实测跑通后，一次性删除本路线全部代码 + UI 切换项。
 *         在那之前【不要】继续演进本文件。
 * ============================================================
 */
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;
import android.util.Log;

import java.lang.reflect.Method;

/**
 * 免重启息屏链 —— 广播入口（正式可选模式）。
 *
 * ★ 两条更新路线（App 内互斥，默认「重启」）
 *
 *   重启模式（方案 A，正式默认）
 *     AlarmManager → UpdateReceiver → RecoveryUpdater
 *     → 改写 framework-res 的 14 个资源 → recovery 安装 → 重启生效
 *
 *   免重启模式（可选）
 *     AlarmManager → UpdateReceiver → NorebootUpdater
 *     → 生成当天 PNG → 写 standby_bg.png → reload 悬浮层（不重启）
 *
 * ★ 两种模式都排每日精确闹钟（不依赖进程存活）；
 *   两条链的记账完全隔离：
 *     重启链   last_update_day / scheduled_run_day
 *     免重启链 standby_content_day
 *
 * ★ 已确认不可用的路线（保留记录，勿再尝试）
 *   PowerManager.setCustomerWallPaper(path)  返回 true，但真实息屏不加载
 *   —— ROM 里 showCustomWallPaper() 恒返回 false，未接线。
 *   坑：源文件必须放 App 自己能读的位置（/data/local/tmp 等 shell 域路径
 *   App 读不到，SELinux 拒绝），且 App 生成的息屏图必须与写入 framework-res
 *   的那张同源，否则会出现「背景新、日期层旧」的错位。
 *
 * 保留的运维入口（正式可用）：
 *   mode2=reboot|noreboot   切换显示模式
 *   gen=YYYY-MM-DD           指定日期生成（换图验证）
 *   dumpstate=1              打印状态
 *   setsched=YYYY-MM-DD|clear 设定定时任务完成日标记
 *   ut=HH:MM                 设定今日更新时间（测试用）
 *   patchonly                只做生成+patch+校验，不触发 reboot
 */
public class NorebootReceiver extends BroadcastReceiver {

    private static final String TAG = "Noreboot";
    public static final String ACTION = "com.duokan.calendar.action.NOREBOOT";
    public static final String EXTRA_CLEAR = "clear";
    public static final String EXTRA_MODE = "mode";   // prop | full | pm

    @Override
    public void onReceive(Context ctx, Intent intent) {
        Context app = ctx.getApplicationContext();
        try {
            if (intent.getBooleanExtra(EXTRA_CLEAR, false)) {
                // 优先用 framework 的完整清理
                try {
                    Class<?> mogu = Class.forName("android.util.MoguWallPaper");
                    Method del = mogu.getMethod("delteCustomerWallPaper");
                    del.invoke(null);
                    Log.i(TAG, "MoguWallPaper.delteCustomerWallPaper() → done");
                } catch (Throwable t1) {
                    Log.w(TAG, "mogu delte failed, fallback to pm", t1);
                }
                try {
                    PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
                    Method m = pm.getClass().getMethod("clearCustomerWallPaper");
                    m.invoke(pm);
                    Log.i(TAG, "PowerManager.clearCustomerWallPaper() → done");
                } catch (Throwable t2) {
                    Log.e(TAG, "clear failed: " + t2);
                }
                return;
            }

            String mode = intent.getStringExtra(EXTRA_MODE);
            if (mode == null) mode = "full";

            if ("patchonly".equals(mode)) {
                // ★ 只做「生成 + patch + 校验」，不触发 reboot。
                // 用于在刷机前验证 14 个条目全部替换成功、arsc 未变。
                RecoveryUpdater.Result pr = RecoveryUpdater.prepareOnly(app);
                Log.i(TAG, "patchonly: ok=" + pr.ok + " step=" + pr.step
                        + " msg=" + pr.message);
                return;
            }

            if ("sysdecode".equals(mode)) {
                // 走系统同款解码路径（密度放大 1.25× → FIT_XY 缩回）
                StateStore.setSystemDecodePath(app, true);
                Log.i(TAG, "系统同款解码路径：开（与重启链显示一致）");
                return;
            }

            if ("nodecode".equals(mode)) {
                // 旧的 decodeFile(inScaled=false) 路径（细线更锐利，但与重启链不一致）
                StateStore.setSystemDecodePath(app, false);
                Log.i(TAG, "系统同款解码路径：关（细线更锐利）");
                return;
            }

            if (mode != null && mode.startsWith("rm")) {
                // refreshMode：e-ink 面板是否刷新该层（系统用 4）
                try {
                    int m = Integer.parseInt(mode.substring(2));
                    StateStore.setRefreshMode(app, m);
                    Log.i(TAG, "refreshMode → " + m);
                } catch (NumberFormatException e) {
                    Log.e(TAG, "rm 参数无效: " + mode);
                }
                return;
            }

            // ★ 免重启换图（指定日期，验证「App 换图 → 息屏显示跟着变」）
            //   adb 入口：
            //     am broadcast -f 0x20 \
            //       -a com.duokan.calendar.action.NOREBOOT \
            //       --es gen 2026-12-28 \
            //       -n com.duokan.calendar/.NorebootReceiver
            if (intent.hasExtra("gen")) {
                try {
                    String s = intent.getStringExtra("gen");
                    String[] p = s.split("-");
                    int y = Integer.parseInt(p[0].trim());
                    int m = Integer.parseInt(p[1].trim());
                    int d = Integer.parseInt(p[2].trim());
                    boolean ok = NorebootUpdater.run(app, true, y, m, d);
                    Log.i(TAG, "免重启换图 " + s + " → " + ok);
                } catch (Throwable t) {
                    Log.e(TAG, "gen 失败: " + t);
                }
                return;
            }

            // ★ 熔断逻辑自测钩子（2026-12-28）
            //   熔断的连续性判定跨多天，靠自然等待没法验证；
            //   设备又无 root 读不到 SharedPreferences。
            //   这里提供「注入指定日期的失败/成功」入口，
            //   用真实 Java 代码跑完整状态机，结果打到 logcat。
            //
            //   --es failtest fail --es failday 2026-12-01   注入一次失败
            //   --es failtest ok   --es failday 2026-12-04   注入一次成功
            //   --es failtest read                          打印当前 streak 状态
            //   --es failtest circuit --es failday 2026-12-04 判断熔断是否打开
            //   --es failtest clear                         清空失败计数
            if (intent.hasExtra("failtest")) {
                try {
                    String op = intent.getStringExtra("failtest");
                    String day = intent.getStringExtra("failday");
                    if ("fail".equals(op)) {
                        int s = StateStore.debugMarkFailOn(app, day);
                        Log.i(TAG, "FAILTEST inject fail on " + day
                                + " → streak=" + s);
                    } else if ("ok".equals(op)) {
                        int s = StateStore.debugMarkSuccessOn(app, day);
                        Log.i(TAG, "FAILTEST inject success on " + day
                                + " → streak=" + s);
                    } else if ("circuit".equals(op)) {
                        boolean open = StateStore.debugCircuitOpenOn(app, day);
                        Log.i(TAG, "FAILTEST circuit on " + day + " → " + open);
                    } else if ("clear".equals(op)) {
                        StateStore.debugClearFail(app);
                        Log.i(TAG, "FAILTEST cleared");
                    } else {
                        Log.i(TAG, "FAILTEST state: " + StateStore.debugFailRaw(app));
                    }
                } catch (Throwable t) {
                    Log.e(TAG, "failtest 失败: " + t);
                }
                return;
            }

            // ★ 设定「定时任务完成日」标记（测试用）
            //   --es setsched 2026-12-26   设为该日期
            //   --es setsched clear         清空
            if (intent.hasExtra("setsched")) {
                try {
                    String s = intent.getStringExtra("setsched");
                    if ("clear".equals(s)) {
                        StateStore.clearScheduledRunMark(app);
                        Log.i(TAG, "scheduled_run_day 已清空");
                    } else {
                        StateStore.setScheduledRunDay(app, s);
                        Log.i(TAG, "scheduled_run_day → " + s);
                    }
                } catch (Throwable t) {
                    Log.e(TAG, "setsched 失败: " + t);
                }
                return;
            }

            // ★ 导出关键状态到日志（调试用，离线也能查）
            //   adb 入口：
            //     am broadcast -f 0x20 \
            //       -a com.duokan.calendar.action.NOREBOOT \
            //       --es dumpstate 1 \
            //       -n com.duokan.calendar/.NorebootReceiver
            if (intent.hasExtra("dumpstate")) {
                Log.i(TAG, "=== STATE DUMP ===");
                Log.i(TAG, "display_mode      = " + StateStore.displayMode(app));
                Log.i(TAG, "last_update_day   = " + StateStore.lastUpdateDay(app));
                Log.i(TAG, "scheduled_run_day = " + StateStore.scheduledRunDay(app));
                Log.i(TAG, "standby_day       = " + StateStore.standbyContentDay(app));
                Log.i(TAG, "fail_count        = " + StateStore.failCount(app));
                Log.i(TAG, "fail_raw          = " + StateStore.debugFailRaw(app));
                Log.i(TAG, "fail_circuit_open = " + StateStore.isFailCircuitOpen(app));
                Log.i(TAG, "update_time       = "
                        + StateStore.updateHour(app) + ":" + StateStore.updateMinute(app));
                // ★ 显示相关的调试开关也要 dump 出来。
                //   ab_no_bg=true 时悬浮层不贴背景（息屏会显示系统 photo5 或空白），
                //   system_decode_path=false 时解码路径与方案 A 不一致。
                //   这些是研究期留下的开关，残留会让免重启模式「看起来坏了」。
                Log.i(TAG, "ab_no_bg          = " + StateStore.isAbNoBg(app));
                Log.i(TAG, "system_decode_path= " + StateStore.isSystemDecodePath(app));
                Log.i(TAG, "refresh_mode      = " + StateStore.getRefreshMode(app));
                Log.i(TAG, "=== END DUMP ===");
                return;
            }

            // ★ 设定每日自动更新时刻（调试用，避免手点 UI）
            //   adb 入口：
            //     am broadcast -f 0x20 \
            //       -a com.duokan.calendar.action.NOREBOOT \
            //       --es ut "12:30" \
            //       -n com.duokan.calendar/.NorebootReceiver
            if (intent.hasExtra("ut")) {
                try {
                    String s = intent.getStringExtra("ut");
                    String[] hp = s.split(":");
                    int hh = Integer.parseInt(hp[0].trim());
                    int mm = Integer.parseInt(hp[1].trim());
                    StateStore.setUpdateTime(app, hh, mm);
                    Log.i(TAG, "每日自动更新时刻 → " + hh + ":" + mm);
                } catch (Throwable t) {
                    Log.e(TAG, "ut 解析失败: " + t);
                }
                return;
            }

            // ★ 显示模式开关（重启 / 免重启）—— 独立分支，不依赖 cfg。
            //   adb 入口：
            //     am broadcast -f 0x20 \
            //       -a com.duokan.calendar.action.NOREBOOT \
            //       --es mode2 reboot|noreboot \
            //       -n com.duokan.calendar/.NorebootReceiver
            if (intent.hasExtra("mode2")) {
                try {
                    String m2 = intent.getStringExtra("mode2");
                    StateStore.setDisplayMode(app, m2);
                    CalendarUpdater.applyScheduleForMode(app);
                    Log.i(TAG, "显示模式 → " + m2);
                    if (StateStore.MODE_NOREBOOT.equals(m2)) {
                        // ★ 必须 goAsync()：广播返回后进程会被 AMS 判为空闲回收，
                        //   startForegroundService 的意图还没被 Service 消费掉，
                        //   服务就死了。用 PendingResult 吊住进程直到服务起来。
                        final android.content.BroadcastReceiver.PendingResult pr =
                                goAsync();
                        final Context appCtx = app.getApplicationContext();
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    // ★ system uid 下要用 startForegroundServiceAsUser
                                    CalendarUpdater.startStandbyService(appCtx);
                                    // 等服务真的起来
                                    for (int i = 0; i < 20; i++) {
                                        Thread.sleep(300);
                                        android.app.ActivityManager am =
                                                (android.app.ActivityManager) appCtx
                                                        .getSystemService(
                                                                Context.ACTIVITY_SERVICE);
                                        if (am != null) {
                                            java.util.List<android.app.ActivityManager
                                                    .RunningServiceInfo> list =
                                                    am.getRunningServices(100);
                                            if (list != null) {
                                                for (android.app.ActivityManager
                                                        .RunningServiceInfo si : list) {
                                                    if (si.service != null
                                                            && si.service.getClassName()
                                                                    .equals(
                                                            StandbyCalendarService.class
                                                                    .getName())) {
                                                        Log.i(TAG, "常驻服务已运行");
                                                        pr.finish();
                                                        return;
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    Log.w(TAG, "常驻服务未在 6 秒内出现");
                                } catch (Throwable t) {
                                    Log.e(TAG, "拉起常驻服务失败", t);
                                } finally {
                                    try { pr.finish(); } catch (Throwable ignore) { }
                                }
                            }
                        }).start();
                        return;
                    } else {
                        // ★ 走统一入口：发「停用」信号让服务撤掉悬浮层 + stopSelf，
                        //   再补一次 stopService 兜底。
                        //   只调 stopService() 的话，AMS 可能因为还有绑定关系
                        //   而不销毁服务，悬浮层会一直挂在屏幕上盖住方案 A 的图。
                        CalendarUpdater.stopStandbyService(app);
                        Log.i(TAG, "常驻服务已停止");
                    }
                    return;
                } catch (Throwable t) {
                    Log.e(TAG, "设置显示模式失败", t);
                    return;
                }
            }

            if ("cfg".equals(mode)) {
                // 一次性设齐悬浮层参数（extra: type / title / rm / tc）
                try {
                    if (intent.hasExtra("type")) {
                        int t = intent.getIntExtra("type", 2010);
                        StateStore.setOverlayType(app, t);
                        Log.i(TAG, "type → " + t);
                    }
                    if (intent.hasExtra("title")) {
                        String t = intent.getStringExtra("title");
                        StateStore.setOverlayTitle(app, t);
                        Log.i(TAG, "title → " + t);
                    }
                    if (intent.hasExtra("rm")) {
                        int m = intent.getIntExtra("rm", 4);
                        StateStore.setRefreshMode(app, m);
                        Log.i(TAG, "refreshMode → " + m);
                    }
                    if (intent.hasExtra("tc")) {
                        int c = intent.getIntExtra("tc", 0);
                        StateStore.setTestColor(app, c);
                        Log.i(TAG, "testColor → " + Integer.toHexString(c));
                    }
                    if (intent.hasExtra("marker")) {
                        boolean m = intent.getBooleanExtra("marker", false);
                        StateStore.setMarker(app, m);
                        Log.i(TAG, "marker → " + m);
                    }
                    if (intent.hasExtra("nocontent")) {
                        boolean m = intent.getBooleanExtra("nocontent", false);
                        StateStore.setNoContent(app, m);
                        Log.i(TAG, "nocontent → " + m);
                    }
                    if (intent.hasExtra("hidetext")) {
                        boolean m = intent.getBooleanExtra("hidetext", false);
                        StateStore.setHideText(app, m);
                        Log.i(TAG, "hidetext → " + m);
                    }
                    Log.i(TAG, "cfg 完成");
                } catch (Throwable t) {
                    Log.e(TAG, "cfg 失败", t);
                }
                return;
            }

            // ★ 设定「定时任务完成日」标记（测试用）
            //   --es setsched 2026-12-26   设为该日期
            //   --es setsched clear         清空
            if (intent.hasExtra("setsched")) {
                try {
                    String s = intent.getStringExtra("setsched");
                    if ("clear".equals(s)) {
                        StateStore.clearScheduledRunMark(app);
                        Log.i(TAG, "scheduled_run_day 已清空");
                    } else {
                        StateStore.setScheduledRunDay(app, s);
                        Log.i(TAG, "scheduled_run_day → " + s);
                    }
                } catch (Throwable t) {
                    Log.e(TAG, "setsched 失败: " + t);
                }
                return;
            }

            // ★ 导出关键状态到日志（调试用，离线也能查）
            //   adb 入口：
            //     am broadcast -f 0x20 \
            //       -a com.duokan.calendar.action.NOREBOOT \
            //       --es dumpstate 1 \
            //       -n com.duokan.calendar/.NorebootReceiver
            if (intent.hasExtra("dumpstate")) {
                Log.i(TAG, "=== STATE DUMP ===");
                Log.i(TAG, "display_mode      = " + StateStore.displayMode(app));
                Log.i(TAG, "last_update_day   = " + StateStore.lastUpdateDay(app));
                Log.i(TAG, "scheduled_run_day = " + StateStore.scheduledRunDay(app));
                Log.i(TAG, "standby_day       = " + StateStore.standbyContentDay(app));
                Log.i(TAG, "fail_count        = " + StateStore.failCount(app));
                Log.i(TAG, "fail_raw          = " + StateStore.debugFailRaw(app));
                Log.i(TAG, "fail_circuit_open = " + StateStore.isFailCircuitOpen(app));
                Log.i(TAG, "update_time       = "
                        + StateStore.updateHour(app) + ":" + StateStore.updateMinute(app));
                // ★ 显示相关的调试开关也要 dump 出来。
                //   ab_no_bg=true 时悬浮层不贴背景（息屏会显示系统 photo5 或空白），
                //   system_decode_path=false 时解码路径与方案 A 不一致。
                //   这些是研究期留下的开关，残留会让免重启模式「看起来坏了」。
                Log.i(TAG, "ab_no_bg          = " + StateStore.isAbNoBg(app));
                Log.i(TAG, "system_decode_path= " + StateStore.isSystemDecodePath(app));
                Log.i(TAG, "refresh_mode      = " + StateStore.getRefreshMode(app));
                Log.i(TAG, "=== END DUMP ===");
                return;
            }

            // ★ 设定每日自动更新时刻（调试用，避免手点 UI）
            //   adb 入口：
            //     am broadcast -f 0x20 \
            //       -a com.duokan.calendar.action.NOREBOOT \
            //       --es ut "12:30" \
            //       -n com.duokan.calendar/.NorebootReceiver
            if (intent.hasExtra("ut")) {
                try {
                    String s = intent.getStringExtra("ut");
                    String[] hp = s.split(":");
                    int hh = Integer.parseInt(hp[0].trim());
                    int mm = Integer.parseInt(hp[1].trim());
                    StateStore.setUpdateTime(app, hh, mm);
                    Log.i(TAG, "每日自动更新时刻 → " + hh + ":" + mm);
                } catch (Throwable t) {
                    Log.e(TAG, "ut 解析失败: " + t);
                }
                return;
            }

            // ★ 显示模式开关（重启 / 免重启）—— 独立分支，不依赖 cfg。
            //   adb 入口：
            //     am broadcast -f 0x20 \
            //       -a com.duokan.calendar.action.NOREBOOT \
            //       --es mode2 reboot|noreboot \
            //       -n com.duokan.calendar/.NorebootReceiver
            if (intent.hasExtra("mode2")) {
                try {
                    String m2 = intent.getStringExtra("mode2");
                    StateStore.setDisplayMode(app, m2);
                    CalendarUpdater.applyScheduleForMode(app);
                    Log.i(TAG, "显示模式 → " + m2);
                    if (StateStore.MODE_NOREBOOT.equals(m2)) {
                        // ★ 必须 goAsync()：广播返回后进程会被 AMS 判为空闲回收，
                        //   startForegroundService 的意图还没被 Service 消费掉，
                        //   服务就死了。用 PendingResult 吊住进程直到服务起来。
                        final android.content.BroadcastReceiver.PendingResult pr =
                                goAsync();
                        final Context appCtx = app.getApplicationContext();
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    // ★ system uid 下要用 startForegroundServiceAsUser
                                    CalendarUpdater.startStandbyService(appCtx);
                                    // 等服务真的起来
                                    for (int i = 0; i < 20; i++) {
                                        Thread.sleep(300);
                                        android.app.ActivityManager am =
                                                (android.app.ActivityManager) appCtx
                                                        .getSystemService(
                                                                Context.ACTIVITY_SERVICE);
                                        if (am != null) {
                                            java.util.List<android.app.ActivityManager
                                                    .RunningServiceInfo> list =
                                                    am.getRunningServices(100);
                                            if (list != null) {
                                                for (android.app.ActivityManager
                                                        .RunningServiceInfo si : list) {
                                                    if (si.service != null
                                                            && si.service.getClassName()
                                                                    .equals(
                                                            StandbyCalendarService.class
                                                                    .getName())) {
                                                        Log.i(TAG, "常驻服务已运行");
                                                        pr.finish();
                                                        return;
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    Log.w(TAG, "常驻服务未在 6 秒内出现");
                                } catch (Throwable t) {
                                    Log.e(TAG, "拉起常驻服务失败", t);
                                } finally {
                                    try { pr.finish(); } catch (Throwable ignore) { }
                                }
                            }
                        }).start();
                        return;
                    } else {
                        // ★ 走统一入口：发「停用」信号让服务撤掉悬浮层 + stopSelf，
                        //   再补一次 stopService 兜底。
                        //   只调 stopService() 的话，AMS 可能因为还有绑定关系
                        //   而不销毁服务，悬浮层会一直挂在屏幕上盖住方案 A 的图。
                        CalendarUpdater.stopStandbyService(app);
                        Log.i(TAG, "常驻服务已停止");
                    }
                    return;
                } catch (Throwable t) {
                    Log.e(TAG, "设置显示模式失败", t);
                    return;
                }
            }

            if ("cfg".equals(mode)) {
                // 一次性设齐悬浮层参数（extra: type / title / rm / tc）
                try {
                    if (intent.hasExtra("type")) {
                        int t = intent.getIntExtra("type", 2010);
                        StateStore.setOverlayType(app, t);
                        Log.i(TAG, "type → " + t);
                    }
                    if (intent.hasExtra("title")) {
                        String t = intent.getStringExtra("title");
                        StateStore.setOverlayTitle(app, t);
                        Log.i(TAG, "title → " + t);
                    }
                    if (intent.hasExtra("rm")) {
                        int m = intent.getIntExtra("rm", 4);
                        StateStore.setRefreshMode(app, m);
                        Log.i(TAG, "refreshMode → " + m);
                    }
                    if (intent.hasExtra("tc")) {
                        int c = intent.getIntExtra("tc", 0);
                        StateStore.setTestColor(app, c);
                        Log.i(TAG, "testColor → " + Integer.toHexString(c));
                    }
                    if (intent.hasExtra("marker")) {
                        boolean m = intent.getBooleanExtra("marker", false);
                        StateStore.setMarker(app, m);
                        Log.i(TAG, "marker → " + m);
                    }
                    if (intent.hasExtra("nocontent")) {
                        boolean m = intent.getBooleanExtra("nocontent", false);
                        StateStore.setNoContent(app, m);
                        Log.i(TAG, "nocontent → " + m);
                    }
                    if (intent.hasExtra("hidetext")) {
                        boolean m = intent.getBooleanExtra("hidetext", false);
                        StateStore.setHideText(app, m);
                        Log.i(TAG, "hidetext → " + m);
                    }
                    Log.i(TAG, "cfg 完成");
                } catch (Throwable t) {
                    Log.e(TAG, "cfg 失败", t);
                }
                return;
            }

        } catch (Throwable t) {
            Log.e(TAG, "noreboot op failed: " + t, t);
        }
    }
}
