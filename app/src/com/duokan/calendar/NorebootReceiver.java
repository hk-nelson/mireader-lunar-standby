package com.duokan.calendar;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;

/**
 * 免重启息屏壁纸 —— 试验入口（2026-12-27）。
 *
 * 设备取证结论（来自 system_server / framework 反汇编与运行时日志）：
 *
 *   android.os.PowerManager
 *     ├─ setCustomerWallPaper(String) : boolean   [隐藏 API]
 *     └─ clearCustomerWallPaper()
 *
 *   android.util.MoguWallPaper
 *     ├─ setCustomWallPaper(Context, String) : boolean   ← 完整流程
 *     ├─ setWallPaperPath(Context, String) : void
 *     ├─ setWallPaperProp(String) : void        → persist.sys.mogu.wallpaper
 *     ├─ getWallPaperPathProp() : String        → persist.sys.mogu.wallpaper.path
 *     ├─ prepareStageDir(File) / copyFile(src,dst) / clearCutomerWallPaper(Context)
 *     └─ MOGU_WALLPAPER_PATH = "data/mogu/"（相对路径）
 *
 *   system_server 侧：
 *     PowerManagerService.setMoguCustomerWallPaper(String)
 *       → invoke-static MoguWallPaper.setWallPaperProp(String)   （只写 property）
 *     PowerManagerService.showCustomWallPaper()  恒返回 false
 *     PowerManagerService.showSuspendLogo()
 *       → showCustomWallPaper() ? 自定义壁纸窗口 : photo5..8 轮换
 *
 * 用法：
 *   am broadcast -a com.duokan.calendar.action.NOREBOOT \
 *      --es path /data/local/tmp/cal.png -n com.duokan.calendar/.NorebootReceiver
 *   am broadcast -a com.duokan.calendar.action.NOREBOOT \
 *      --ez clear true -n com.duokan.calendar/.NorebootReceiver
 */
public class NorebootReceiver extends BroadcastReceiver {

    private static final String TAG = "Noreboot";
    public static final String ACTION = "com.duokan.calendar.action.NOREBOOT";
    public static final String EXTRA_PATH = "path";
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

            String path = intent.getStringExtra(EXTRA_PATH);
            String mode = intent.getStringExtra(EXTRA_MODE);
            if (mode == null) mode = "full";

            if ("probe".equals(mode)) {
                // dump 各 resId × charging 组合的 View 树与 drawable 层级
                LcvProbe.probe(app, 0x01080614, false);
                LcvProbe.probe(app, 0x01080614, true);
                LcvProbe.probe(app, 0x01080617, false);
                LcvProbe.probe(app, 0x0108061a, false);
                // ★ resId=0：原来每次熄屏 4 次里有 1 次走这个分支，
                //   容器 background 是原厂米白 top_bg → 用户看到「米白版」。
                //   刷入方案 A 后，这里应该显示我们的日历图。
                LcvProbe.probe(app, 0, false);
                return;
            }

            if ("renderZero".equals(mode)) {
                // 渲染 resId=0 的 LunarCalendarView（原来出「米白版」的那一次），
                // 导出 PNG 供像素验证：方案 A 生效后这里应该是我们的日历图。
                try {
                    Class<?> cls = Class.forName("android.widget.LunarCalendarView");
                    java.lang.reflect.Constructor<?> ctor = cls.getConstructor(
                            Context.class, boolean.class, int.class, boolean.class);
                    View lcv = (View) ctor.newInstance(app, false, 0, false);
                    FrameLayout wrap = new FrameLayout(app);
                    FrameLayout.LayoutParams wlp = new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
                    wrap.addView(lcv, wlp);
                    wrap.measure(
                            View.MeasureSpec.makeMeasureSpec(1404, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(1872, View.MeasureSpec.EXACTLY));
                    wrap.layout(0, 0, 1404, 1872);
                    android.graphics.Bitmap out = android.graphics.Bitmap
                            .createBitmap(1404, 1872, android.graphics.Bitmap.Config.ARGB_8888);
                    android.graphics.Canvas cv = new android.graphics.Canvas(out);
                    cv.drawColor(android.graphics.Color.BLACK);
                    wrap.draw(cv);
                    LunarStandbyView.export(out, "/sdcard/mireader_zero.png");
                    Log.i(TAG, "renderZero done");
                } catch (Throwable t) {
                    Log.e(TAG, "renderZero failed", t);
                }
                return;
            }

            if ("simA".equals(mode)) {
                // 模拟方案 A：RelativeLayout 的 background 与 ImageView 都是我们的图。
                // 验证两层缩放不一致时会不会重影。
                try {
                    android.graphics.Bitmap cal = DarkCalendarBuilder.build(app);
                    LunarStandbyView v = new LunarStandbyView(app, cal, true);
                    v.setContainerBackground(cal);
                    android.graphics.Bitmap out = v.renderToBitmap(1404, 1872);
                    LunarStandbyView.export(out, "/sdcard/mireader_simA.png");
                    LunarStandbyView.export(cal, "/sdcard/mireader_simA_bg.png");
                    Log.i(TAG, "simA compose done");
                } catch (Throwable t) {
                    Log.e(TAG, "simA failed", t);
                }
                return;
            }

            if ("simA2".equals(mode)) {
                // 模拟方案 A 的真实解码分辨率：
                // 系统把 top_bg（1404x1872）解码成 1755x2340（hdpi 240 → 设备 300dpi），
                // 再由 BitmapDrawable 缩放到 RelativeLayout 实际尺寸。
                // 这里用 1755x2340 的位图作为 container background，验证是否会重影。
                try {
                    android.graphics.Bitmap cal = DarkCalendarBuilder.build(app);
                    android.graphics.Bitmap big = android.graphics.Bitmap
                            .createScaledBitmap(cal, 1755, 2340, true);
                    LunarStandbyView v = new LunarStandbyView(app, cal, true);
                    v.setContainerBackground(big);
                    android.graphics.Bitmap out = v.renderToBitmap(1404, 1872);
                    LunarStandbyView.export(out, "/sdcard/mireader_simA2.png");
                    LunarStandbyView.export(cal, "/sdcard/mireader_simA2_bg.png");
                    Log.i(TAG, "simA2 compose done, container=1755x2340");
                } catch (Throwable t) {
                    Log.e(TAG, "simA2 failed", t);
                }
                return;
            }

            if ("patchonly".equals(mode)) {
                // ★ 只做「生成 + patch + 校验」，不触发 reboot。
                // 用于在刷机前验证 14 个条目全部替换成功、arsc 未变。
                RecoveryUpdater.Result pr = RecoveryUpdater.prepareOnly(app);
                Log.i(TAG, "patchonly: ok=" + pr.ok + " step=" + pr.step
                        + " msg=" + pr.message);
                return;
            }

            if ("reset".equals(mode)) {
                // 清掉「今日已生成」标记并重建息屏背景（不重启 App）
                StateStore.clearStandbyContentDay(app);
                Log.i(TAG, "已清除今日内容标记");
                try {
                    android.graphics.Bitmap cal = DarkCalendarBuilder.build(app);
                    LunarStandbyView v = new LunarStandbyView(app, cal, true);
                    android.graphics.Bitmap out = v.renderToBitmap(1404, 1872);
                    LunarStandbyView.export(out, "/sdcard/mireader_compose.png");
                    LunarStandbyView.export(cal, "/sdcard/mireader_bg_only.png");
                    Log.i(TAG, "reset+compose done");
                } catch (Throwable t) {
                    Log.e(TAG, "reset failed: " + t, t);
                }
                return;
            }

            if ("ab".equals(mode)) {
                // A/B 实验：不替换背景，让系统 photo5 资源原样显示
                StateStore.setAbNoBg(app, true);
                Log.i(TAG, "AB 模式开启：不替换背景");
                return;
            }

            if ("aboff".equals(mode)) {
                StateStore.setAbNoBg(app, false);
                Log.i(TAG, "AB 模式关闭");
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

            // ★ 启动方式对照实验（研究用）
            //   逐个尝试各种启动 API，把每种方式的成败打出来，
            //   用来定位「服务拉不起来」的真正原因。
            if ("modesvc".equals(mode)) {
                final android.app.ActivityManager am =
                        (android.app.ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
                final Intent si = new Intent(app, StandbyCalendarService.class);

                // ★ 这个 SDK stub 里 UserHandle 没有公开的 of(int)，
                //   全部走反射拿。
                Object user0 = null;
                try {
                    java.lang.reflect.Method of =
                            Class.forName("android.os.UserHandle")
                                    .getDeclaredMethod("of", int.class);
                    of.setAccessible(true);
                    user0 = of.invoke(null, Integer.valueOf(0));
                } catch (Throwable t) {
                    Log.i(TAG, "modesvc 拿 UserHandle 失败: " + t);
                }
                Log.i(TAG, "modesvc UserHandle(0) = " + user0);

                // ★ only 用于隔离验证：--es only=3 只测 startForegroundServiceAsUser；
                //   --es only=2 只测普通 startForegroundService。
                final String only = intent.getStringExtra("only");

                // 方式 1：普通 startService
                if (!"3".equals(only) && !"2".equals(only)) {
                    try {
                        app.startService(si);
                        Log.i(TAG, "modesvc[1] startService 提交成功");
                    } catch (Throwable t) {
                        Log.i(TAG, "modesvc[1] startService 失败: " + t);
                    }
                } else {
                    Log.i(TAG, "modesvc 跳过方式1（only=" + only + "）");
                }

                // 方式 2：startForegroundService（普通）
                if (!"3".equals(only)) {
                    try {
                        app.startForegroundService(si);
                        Log.i(TAG, "modesvc[2] startForegroundService 提交成功");
                    } catch (Throwable t) {
                        Log.i(TAG, "modesvc[2] startForegroundService 失败: " + t);
                    }
                } else {
                    Log.i(TAG, "modesvc 跳过方式2（only=3）");
                }

                // 方式 3：Context.startForegroundServiceAsUser(UserHandle)
                if (user0 != null) {
                    try {
                        java.lang.reflect.Method m = Class.forName("android.content.Context")
                                .getDeclaredMethod("startForegroundServiceAsUser",
                                        Intent.class, Class.forName("android.os.UserHandle"));
                        m.setAccessible(true);
                        m.invoke(app, si, user0);
                        Log.i(TAG, "modesvc[3] startForegroundServiceAsUser 提交成功");
                    } catch (Throwable t) {
                        Log.i(TAG, "modesvc[3] 失败: " + t);
                    }
                }

                // 方式 4：ActivityManager.startForegroundServiceWithListener（隐藏 API）
                try {
                    java.lang.reflect.Method m = null;
                    for (java.lang.reflect.Method mm : am.getClass().getDeclaredMethods()) {
                        if (mm.getName().startsWith("startForegroundServiceWithListener")
                                && mm.getParameterTypes().length == 4) {
                            m = mm;
                            break;
                        }
                    }
                    if (m == null) {
                        Log.i(TAG, "modesvc[4] 找不到 startForegroundServiceWithListener");
                    } else {
                        m.setAccessible(true);
                        java.lang.reflect.Constructor<?>[] cs = m.getParameterTypes()[2].getConstructors();
                        Object ath = null;
                        for (java.lang.reflect.Constructor<?> c : cs) {
                            if (c.getParameterTypes().length == 0) {
                                c.setAccessible(true);
                                ath = c.newInstance();
                                break;
                            }
                        }
                        m.invoke(am, si, user0, ath, Integer.valueOf(0));
                        Log.i(TAG, "modesvc[4] AM.startForegroundServiceWithListener 提交成功");
                    }
                } catch (Throwable t) {
                    Log.i(TAG, "modesvc[4] 失败: " + t);
                }

                // 5 秒后回报服务是否真在跑
                new android.os.Handler(android.os.Looper.getMainLooper())
                        .postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            java.util.List<android.app.ActivityManager.RunningServiceInfo> l =
                                    am.getRunningServices(200);
                            boolean ok = false;
                            if (l != null) {
                                for (android.app.ActivityManager.RunningServiceInfo si : l) {
                                    if (si.service != null && si.service.getPackageName()
                                            .equals(app.getPackageName())) {
                                        ok = true;
                                        Log.i(TAG, "modesvc 结果：服务在跑 "
                                                + si.service.getClassName()
                                                + " foreground=" + si.foreground);
                                        break;
                                    }
                                }
                            }
                            if (!ok) Log.i(TAG, "modesvc 结果：服务仍不在运行列表");
                        } catch (Throwable t) {
                            Log.i(TAG, "modesvc 查询失败: " + t);
                        }
                    }
                }, 5000);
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
                Log.i(TAG, "update_time       = "
                        + StateStore.updateHour(app) + ":" + StateStore.updateMinute(app));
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
                        app.stopService(new Intent(app, StandbyCalendarService.class));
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

            if ("tc0".equals(mode)) {
                StateStore.setTestColor(app, 0);
                Log.i(TAG, "测试色 → 关闭");
                return;
            }

            if (mode != null && mode.startsWith("title:")) {
                // 改窗口 title，绕过 WMS 对 SuspendLogo 的特殊层级处理
                String t = mode.substring(6);
                StateStore.setOverlayTitle(app, t);
                Log.i(TAG, "悬浮层 title → " + t);
                return;
            }

            if (mode != null && mode.startsWith("tc")) {
                // 测试色：整层刷纯色，验证我们的层是否真的参与显示
                try {
                    int c = Integer.parseInt(mode.substring(2), 16);
                    StateStore.setTestColor(app, c);
                    Log.i(TAG, "测试色 → " + Integer.toHexString(c));
                } catch (NumberFormatException e) {
                    Log.e(TAG, "tc 参数无效: " + mode);
                }
                return;
            }

            if (mode != null && mode.startsWith("type")) {
                // 切换悬浮层窗口 type（实验用）
                try {
                    int t = Integer.parseInt(mode.substring(4));
                    StateStore.setOverlayType(app, t);
                    Log.i(TAG, "悬浮层 type → " + t);
                } catch (NumberFormatException e) {
                    Log.e(TAG, "type 参数无效: " + mode);
                }
                return;
            }

            if ("compose".equals(mode)) {
                try {
                    android.graphics.Bitmap cal = DarkCalendarBuilder.build(app);
                    LunarStandbyView v = new LunarStandbyView(app, cal, true);
                    v.dumpInfo();
                    android.graphics.Bitmap out = v.renderToBitmap(1404, 1872);
                    LunarStandbyView.export(out, "/sdcard/mireader_compose.png");
                    LunarStandbyView.export(cal, "/sdcard/mireader_bg_only.png");
                    Log.i(TAG, "compose done");
                } catch (Throwable t) {
                    Log.e(TAG, "compose failed: " + t, t);
                }
                return;
            }

            if ("match".equals(mode)) {
                // 对照实验：用 12-26 的背景 + 强制文字「26」，
                // 与 usb_real_screenshot.png（真实息屏截图）逐像素比对。
                try {
                    android.graphics.Bitmap bg = null;
                    String bgPath = "/sdcard/mireader_bg_1226.png";
                    java.io.File f = new java.io.File(bgPath);
                    if (f.exists()) {
                        bg = LunarStandbyView.loadPng(app, bgPath);
                    }
                    if (bg == null) {
                        bg = DarkCalendarBuilder.build(app);
                    }
                    LunarStandbyView v = new LunarStandbyView(app, bg, true);
                    v.overrideTexts("26", "2026 年 12 月");
                    v.dumpInfo();
                    android.graphics.Bitmap out = v.renderToBitmap(1404, 1872);
                    LunarStandbyView.export(out, "/sdcard/mireader_match.png");
                    Log.i(TAG, "match done");
                } catch (Throwable t) {
                    Log.e(TAG, "match failed: " + t, t);
                }
                return;
            }

            // 关键：厂商有「待机组（Standby）」模式。运行时日志里
            //   D/ysh: screenTurnedOff  mStandbyMode = 1
            // 息屏走普通壁纸还是自定义壁纸，可能取决于这个模式开关。
            if (intent.getBooleanExtra("standby", false)) {
                PowerManager pm0 = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
                try {
                    Method sm = pm0.getClass().getMethod("setPowerSaveMode", boolean.class);
                    Object sr = sm.invoke(pm0, true);
                    Log.i(TAG, "setPowerSaveMode(true) → " + sr);
                } catch (Throwable t3) {
                    Log.e(TAG, "setPowerSaveMode failed: " + t3);
                }
                try {
                    Method om = pm0.getClass().getMethod("isPowerStandbyModeOpen");
                    Log.i(TAG, "isPowerStandbyModeOpen() → " + om.invoke(pm0));
                } catch (Throwable t4) {
                    Log.w(TAG, "isPowerStandbyModeOpen failed: " + t4);
                }
            }

            if ("full".equals(mode) || "mogu".equals(mode)) {
                // 完整流程：prepareStageDir + copyFile + setWallPaperPath + setWallPaperProp
                // ★ 坑1：源文件必须放在 App 自己能读的位置。
                //   /data/local/tmp 等 shell 域路径 App 读不到（SELinux 拒绝 FileNotFoundException: Permission denied），
                //   即使文件是 0644。所以先落到 App 私有目录再交给系统 copy。
                // ★ 坑2：App 生成的息屏图必须与 RecoveryUpdater 写入 framework-res 的那张完全同源，
                //   否则会出现「背景新、日期层旧」的错位。这里直接复用 DarkCalendarBuilder。
                File src;
                try {
                    android.graphics.Bitmap bmp = DarkCalendarBuilder.build(app);
                    // 落点选择：App 私有目录（/data/user/0/<pkg>/files/）。
                    //   - App 自己可读（SELinux 同域）
                    //   - system_server（system 域）也可读 → 息屏时系统能加载
                    //   ★ 不能用 /data/local/tmp：App 读不到（Permission denied）
                    //   ★ 不能用 /cache/recovery/mib：那是给 recovery 安装链用的
                    File own = new File(app.getFilesDir(), "mogu_src.png");
                    java.io.FileOutputStream fos = new java.io.FileOutputStream(own);
                    bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, fos);
                    fos.close();
                    src = own;
                    Log.i(TAG, "generated calendar PNG: " + src.getAbsolutePath()
                            + " size=" + src.length() + " canRead=" + src.canRead());
                } catch (Throwable tg) {
                    Log.e(TAG, "generate failed: " + tg);
                    if (path == null || path.length() == 0) {
                        Log.e(TAG, "no fallback path given");
                        return;
                    }
                    src = new File(path);
                    if (!src.canRead()) {
                        Log.e(TAG, "source not readable by app: " + path);
                        return;
                    }
                }
                Class<?> mogu = Class.forName("android.util.MoguWallPaper");
                Method m = mogu.getMethod("setCustomWallPaper", Context.class, String.class);
                Object r = m.invoke(null, app, src.getAbsolutePath());
                Log.i(TAG, "MoguWallPaper.setCustomWallPaper(ctx," + src.getAbsolutePath() + ") → " + r);

                // 直接写两个 system property（system_app 域有权限）
                //   persist.sys.mogu.wallpaper       ← MoguWallPaper.setWallPaperProp 写的就是这个
                //   persist.sys.mogu.wallpaper.path  ← getWallPaperPathProp 读的那个
                try {
                    Class<?> sp = Class.forName("android.os.SystemProperties");
                    Method set = sp.getMethod("set", String.class, String.class);
                    set.invoke(null, "persist.sys.mogu.wallpaper", src.getAbsolutePath());
                    set.invoke(null, "persist.sys.mogu.wallpaper.path", src.getAbsolutePath());
                    Log.i(TAG, "setprop mogu.wallpaper(.path) = " + src.getAbsolutePath());
                } catch (Throwable t5) {
                    Log.e(TAG, "setprop failed: " + t5);
                }
                return;
            }

            // 只走 PowerManager（写 property）
            PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
            Method m = pm.getClass().getMethod("setCustomerWallPaper", String.class);
            Object r = m.invoke(pm, path);
            Log.i(TAG, "PowerManager.setCustomerWallPaper(" + path + ") → " + r);
        } catch (Throwable t) {
            Log.e(TAG, "noreboot op failed: " + t, t);
        }
    }
}
