package com.duokan.calendar;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

import java.lang.reflect.Method;
import java.util.Calendar;

/**
 * 每日农历息屏图的调度与执行（recovery 路线）。
 *
 * 完整链路，全部在设备端完成，不需要电脑：
 *   1. 生成当天 1404x1872 黑底农历 PNG
 *   2. 用纯 Java ZIP 替换器把 PNG 写进 framework-res.apk 的 photo5..8
 *   3. 拷预制 OTA 包到 /cache/recovery/update.zip
 *   4. 写 /cache/recovery/command
 *   5. reboot recovery -> recovery 自动安装 -> 自动重启回 Android
 *
 * 幂等：同一天只做一次（StateStore）。
 *
 * ★ 2026-12-27：这一整套只服务于「重启模式」（方案 A）。
 *   免重启模式由常驻服务自己在息屏时检查日期跨天，不用 AlarmManager，
 *   见 StateStore.displayMode / NorebootUpdater。
 */
public class CalendarUpdater {

    private static final String TAG = "CalUpdater";

    private static final String ACTION_UPDATE = "com.duokan.calendar.action.UPDATE";

    /** 每日更新时刻（时）。默认值，最终以 StateStore 里存的值为准。 */
    public static final int UPDATE_HOUR = 5;
    /** 每日更新时刻（分）。默认值，最终以 StateStore 里存的值为准。 */
    public static final int UPDATE_MINUTE = 10;

    /** 保证同一时刻只有一个更新流程在跑 */
    private static final Object LOCK = new Object();

    /** 更新来源：定时任务（闹钟触发） */
    public static final int SRC_SCHEDULED = 0;
    /** 更新来源：手动触发（App 按钮 / 调试广播） */
    public static final int SRC_MANUAL = 1;

    // -----------------------------------------------------------------
    // 对外入口
    // -----------------------------------------------------------------

    /**
     * 执行一次完整更新（含 reboot recovery）。
     *
     * @param force true 时忽略去重判断
     */
    public static boolean run(Context ctx, boolean force) {
        // 兼容旧调用：默认当作定时任务（这是闹钟路径的语义）
        return run(ctx, force, SRC_SCHEDULED);
    }

    /**
     * 执行一次完整更新（含 reboot recovery）。
     *
     * ★ 2026-12-28 语义变更（用户明确要求）：
     *   「只要闹钟到点，就必须重启，不管之前有没有更新。」
     *
     *   之前（2026-12-27）的语义是「定时任务一天只跑一次」：
     *     定时任务 → 跟 scheduled_run_day 去重，当天跑过就 skip。
     *   这导致：当天任何一次更新（手动按钮 / 补更 / 失败重试）
     *   都会把当天的闹钟废掉 —— 表现为「到点没动静、不重启」。
     *   2026-12-28 实测复现：20:25 闹钟准时触发，但打印
     *   「定时任务今天已跑过（2026-12-28），skip」后什么都没做。
     *
     *   现在的语义：
     *     定时任务（闹钟） → 【无条件】执行完整更新链并重启。
     *                        不再看任何「今天已跑过」标记。
     *     手动触发 → 保持原语义（跟 last_update_day 去重），
     *                 避免点一次按钮就平白多重启一次。
     *
     *   唯一的例外是【失败熔断】：当天定时任务连续失败达上限时跳过，
     *   防止设备每天定时重启失败（详见下方 failCircuitOpen 判断）。
     *
     * @param force  true 时忽略所有去重判断（含熔断）
     * @param source SRC_SCHEDULED / SRC_MANUAL
     */
    public static boolean run(Context ctx, boolean force, int source) {
        synchronized (LOCK) {
            if (source == SRC_SCHEDULED) {
                // ★ 定时任务：到点必执行，不做「今天已跑过」去重。
                //   只保留失败熔断 —— 连续失败太多次说明设备端
                //   出了系统性问题（如 recovery 装不上），再每天重启
                //   只会耗电且永远修不好，不如停掉等人工介入。
                if (!force && failCircuitOpen(ctx)) {
                    Log.w(TAG, "定时任务失败熔断（连续失败 "
                            + StateStore.failCount(ctx) + " 天 >= "
                            + StateStore.MAX_FAIL_DAYS + "），本次不再自动重启"
                            + "（冷却期结束后会放行一次试探）");
                    return true;
                }
                Log.i(TAG, "定时任务：到点无条件执行更新并重启"
                        + "（忽略「今天已更新」标记，last="
                        + StateStore.lastUpdateDay(ctx) + "）");
            } else if (!force) {
                // 手动触发：跟真实更新状态去重，保持原语义。
                if (StateStore.isUpdatedToday(ctx)) {
                    Log.i(TAG, "手动触发：今天已更新过（"
                            + StateStore.lastUpdateDay(ctx) + "），skip");
                    return true;
                }
            }
            return doRun(ctx, source);
        }
    }

    /**
     * 定时任务的失败熔断是否打开。
     *
     * ★ 2026-12-28 语义修正：
     *   原来是「当天连续失败次数 >= 3」，但定时任务一天只触发一次，
     *   永远达不到 3 次 → 熔断形同虚设 → recovery 装不上时
     *   设备会每天定时重启失败且永远修不好。
     *   现在改为「连续失败 N 天」，阈值可实际触发。
     */
    private static boolean failCircuitOpen(Context ctx) {
        return StateStore.isFailCircuitOpen(ctx);
    }

    private static boolean doRun(Context ctx, final int source) {
        try {
            Log.i(TAG, "=== daily update start " + StateStore.today()
                    + " source=" + (source == SRC_MANUAL ? "manual" : "scheduled") + " ===");

            RecoveryUpdater.Result r = RecoveryUpdater.runFull(ctx, true, new Runnable() {
                @Override
                public void run() {
                    // reboot 前落盘「今天已更新」，否则进程被杀会丢标记，
                    // recovery 装完重启回来后会重复更新。
                    StateStore.markUpdatedToday(ctx);
                    // ★ 定时任务的完成日也必须在这里落盘（2026-12-27）：
                    //   runFull 内部会触发 reboot recovery，进程随即被杀，
                    //   doRun 后面的代码根本执行不到。
                    //   所以凡是「跨进程存活」必须记的账，都放在这个回调里。
                    //
                    // ★ 2026-12-28：此标记不再用于「今天要不要执行」的去重
                    //   （定时任务已改为到点无条件执行），只作审计/显示用。
                    if (source == SRC_SCHEDULED) {
                        StateStore.markScheduledRunToday(ctx);
                        Log.i(TAG, "定时任务完成日已记录(pre-reboot): "
                                + StateStore.scheduledRunDay(ctx));
                    }
                    Log.i(TAG, "state marked updated today (pre-reboot)");
                }
            });
            Log.i(TAG, "recovery updater ok=" + r.ok + " step=" + r.step + " msg=" + r.message);

            if (!r.ok) {
                int fail = StateStore.markAttempt(ctx, false);
                Log.e(TAG, "update failed at step " + r.step
                        + " (连续失败 " + fail + " 天，熔断阈值 "
                        + StateStore.MAX_FAIL_DAYS + " 天)");
                return false;
            }

            Log.i(TAG, "=== daily update done, ok=true ===");
            return true;
        } catch (Throwable t) {
            StateStore.markAttempt(ctx, false);
            Log.e(TAG, "daily update failed", t);
            return false;
        }
    }

    // -----------------------------------------------------------------
    // 调度
    // -----------------------------------------------------------------

    /**
     * 安排每天 UPDATE_HOUR:UPDATE_MINUTE 更新（仅重启模式用）。
     *
     * ★ 2026-12-27：免重启模式不排这个闹钟。
     *   免重启链是常驻服务自己在息屏时检查日期跨天，
     *   根本用不到 AlarmManager —— 排了反而会让系统反复拉起服务，徒增功耗。
     *   开关切到免重启时会把已排的闹钟取消掉（见 cancelDaily）。
     *
     * ★ 关键坑（2026-12-27 实测踩到）：
     *   原来用的是 setInexactRepeating()，Android 8.1 会给它强制加一个
     *   最长 18 小时的延迟窗口。dumpsys alarm 实测：
     *       when=2026-12-27 05:10:00
     *       window=+18h0m0s0ms        ← 系统强加
     *   结果名义上的 05:10 根本不会按时响（最早 23:10 之后）。
     *   换成 setExactAndAllowWhileIdle() —— 精确唤醒、不受 doze 推迟。
     *
     * 注意：setExactAndAllowWhileIdle 是单次闹钟，不能传 interval，
     * 所以每次触发后要重新排下一天的（见 rearmNextDay()）。
     */
    public static void scheduleDaily(Context ctx) {
        scheduleDaily(ctx, StateStore.updateHour(ctx), StateStore.updateMinute(ctx));
    }

    /** 排下一次闹钟；hour/minute 指定的时刻若已过则顺延到明天。 */
    public static void scheduleDaily(Context ctx, int hour, int minute) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) {
            Log.e(TAG, "no AlarmManager");
            return;
        }
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, hour);
        cal.set(Calendar.MINUTE, minute);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        if (cal.getTimeInMillis() <= System.currentTimeMillis()) {
            cal.add(Calendar.DAY_OF_YEAR, 1);
        }
        PendingIntent pi = pendingIntent(ctx);
        try {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,
                    cal.getTimeInMillis(), pi);
            Log.i(TAG, "daily alarm scheduled at " + cal.getTime()
                    + " (exact, setExactAndAllowWhileIdle)");
        } catch (Throwable t) {
            // 极少数 ROM 上 setExactAndAllowWhileIdle 会抛
            // SecurityException（缺 SCHEDULE_EXACT_ALARM），退回 inexact
            // 至少还能跑，只是不保证准点。
            Log.e(TAG, "setExactAndAllowWhileIdle failed, fallback to inexact", t);
            am.setInexactRepeating(AlarmManager.RTC_WAKEUP,
                    cal.getTimeInMillis(), AlarmManager.INTERVAL_DAY, pi);
        }
    }

    /**
     * 取消每日闹钟（切到免重启模式时调用）。
     *
     * 用同一个 PendingIntent 取消，否则系统会认为是另一个闹钟而取消不掉。
     */
    public static void cancelDaily(Context ctx) {
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            PendingIntent pi = pendingIntent(ctx);
            am.cancel(pi);
            Log.i(TAG, "daily alarm cancelled");
        } catch (Throwable t) {
            Log.w(TAG, "cancel daily alarm failed", t);
        }
    }

    /**
     * 按当前显示模式决定要不要排闹钟。
     *
     * ★ 2026-12-27 改：两种模式【都排】闹钟。
     *
     *   原来：免重启模式不排，靠常驻服务自己 poll 跨天。
     *   问题：poll 是 Handler.postDelayed，住在进程内存里。
     *         进程被系统杀掉 → poll 断 → 当天图不再更新，
     *         而且 START_STICKY 的「重建进程」会撞上
     *         Android 8.0 起的后台执行限制（system uid 也无豁免），
     *         服务很可能永远起不来。
     *
     *   现在：免重启模式也排每日精确闹钟，
     *         复用同一条 AlarmManager → UpdateReceiver → NorebootUpdater 链。
     *         终点从「recovery + 重启」换成「生成 PNG + 重载悬浮层」，
     *         设备不重启。
     *         好处是不依赖进程常驻 —— 闹钟由系统持有，到点系统会拉起进程；
     *         广播执行期间 App 有临时后台豁免窗口，服务能正常起来。
     *
     *   常驻服务的 poll 跨天检测保留，作为第二条兜底路径。
     */
    public static void applyScheduleForMode(Context ctx) {
        scheduleDaily(ctx);
    }

    /**
     * 重新排下一天的闹钟。
     *
     * 必须在每次触发后调用 —— 因为 setExactAndAllowWhileIdle 不重复。
     * 这个方法在两处调用：
     *   1. UpdateReceiver 触发后（更新流程跑完，即使后面要重启也要先排好）
     *   2. BootReceiver 开机时（设备重启后 AlarmManager 的闹钟会全部清空）
     */
    public static void rearmNextDay(Context ctx) {
        try {
            scheduleDaily(ctx);
        } catch (Throwable t) {
            Log.e(TAG, "rearm failed", t);
        }
    }

    /**
     * 以 system uid 拉起免重启链的常驻服务。
     *
     * ★ 2026-12-27 实测坑（重要）：
     *   本 App 装在 /system，进程跑在 **android.uid.system（uid 1000）**。
     *   对这种 uid，Context.startForegroundService() 会抛：
     *       "Calling a method in the system process without a qualified user"
     *   ——因为 system 进程的 Context 没有 user 身份，
     *   startForegroundService 必须指明在哪个 user 下启动。
     *   结果就是服务 onCreate 根本不执行，日志只有一行警告。
     *
     *   解法：调用 Context 的 startForegroundServiceAsUser(intent, userId)
     *   （ContextImpl 里的系统内部方法），userId 取 UserHandle.USER_CURRENT。
     *   拿不到就退回普通 startForegroundService。
     */
    public static boolean startStandbyService(Context ctx) {
        return startStandbyService(ctx, null);
    }

    /**
     * 停用免重启链的常驻服务。
     *
     * ★ 2026-12-27：切回「重启模式」时必须走这个方法，不能只调 stopService()。
     *
     *   问题：开机激活器 BootActivator 会 bindService 服务来保证
     *   AMS 建出 ServiceRecord。如果不 unbind，AMS 认为还有客户端绑着，
     *   stopService() 不会销毁服务 → 悬浮层窗口继续 isOnScreen=true
     *   → 盖住方案 A 的图。
     *
     *   现象：日志打了「常驻服务已停止」，
     *   但 dumpsys 里 ServiceRecord 和 CalendarOverlay 窗口都还在。
     *
     *   解法：先发「停用」信号让服务自己撤窗口 + stopSelf，
     *   再补一次 stopService 兜底。
     */
    public static void stopStandbyService(Context ctx) {
        try {
            // ① 发停用信号：服务会撤掉悬浮层并 stopSelf
            Intent d = new Intent(ctx, StandbyCalendarService.class);
            d.setAction(StandbyCalendarService.ACTION_DISABLE);
            ctx.startService(d);
        } catch (Throwable t) {
            Log.w(TAG, "发停用信号失败: " + t);
        }
        try {
            // ② 兜底：请求 AMS 销毁服务
            ctx.stopService(new Intent(ctx, StandbyCalendarService.class));
        } catch (Throwable t) {
            Log.w(TAG, "stopService 失败: " + t);
        }
    }

    /**
     * 同上，但可以带一个 action（例如让服务重新加载图片）。
     */
    public static boolean startStandbyService(Context ctx, String action) {
        try {
            Intent svc = new Intent(ctx, StandbyCalendarService.class);
            if (action != null) svc.setAction(action);
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                // 优先用 startForegroundServiceAsUser
                try {
                    // ★ 这个 ROM 上的签名是
                    //   ContextWrapper.startForegroundServiceAsUser(Intent, UserHandle)
                    //   —— 第二个参数是 UserHandle 对象，不是 int。
                    //   传 int 会抛 IllegalArgumentException:
                    //     "argument 2 has type android.os.UserHandle, got java.lang.Integer"
                    Method m = findMethodLoose(ctx.getClass(),
                            "startForegroundServiceAsUser", 2);
                    if (m == null) {
                        Log.w(TAG, "找不到 startForegroundServiceAsUser");
                    } else {
                        m.setAccessible(true);
                        Class<?> p2 = m.getParameterTypes()[1];
                        Object arg;
                        // 直接按名字判断，避免 isAssignableFrom 在这个 ROM 上
                        // 因类加载器差异返回 false 而走错分支。
                        if ("android.os.UserHandle".equals(p2.getName())) {
                            // ★ 关键坑：不要用 UserHandle.USER_CURRENT 字段。
                            //   这个 ROM 上 USER_CURRENT 是 **int** 类型字段
                            //   （不是 UserHandle 对象），f.get(null) 拿到的是
                            //   Integer → invoke 抛
                            //     "argument 2 has type android.os.UserHandle,
                            //      got java.lang.Integer"
                            //   改用静态方法 getCurrentUserHandle() 拿真正的对象；
                            //   没有就退回 UserHandle.of(userId)。
                            Class<?> uh = Class.forName("android.os.UserHandle");
                            Object h = null;
                            try {
                                java.lang.reflect.Method gm =
                                        uh.getDeclaredMethod("getCurrentUserHandle");
                                gm.setAccessible(true);
                                h = gm.invoke(null);
                            } catch (Throwable ignore) { }
                            if (h == null) {
                                try {
                                    java.lang.reflect.Method of =
                                            uh.getDeclaredMethod("of", int.class);
                                    of.setAccessible(true);
                                    h = of.invoke(null, Integer.valueOf(0));
                                } catch (Throwable ignore) { }
                            }
                            if (h != null) {
                                arg = h;
                            } else {
                                Log.w(TAG, "拿不到 UserHandle 对象，退回 int");
                                arg = Integer.valueOf(0);
                            }
                        } else {
                            arg = Integer.valueOf(0);   // int userId
                        }
                        Log.i(TAG, "DBG arg 类型=" + arg.getClass().getName()
                                + " 期望=" + p2.getName());
                        m.invoke(ctx, svc, arg);
                        Log.i(TAG, "常驻服务已拉起（startForegroundServiceAsUser, "
                                + p2.getName() + "=" + arg + ")"
                                + (action != null ? " action=" + action : ""));
                        return true;
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "startForegroundServiceAsUser 失败，退回普通调用: " + t);
                }
                ctx.startForegroundService(svc);
            } else {
                ctx.startService(svc);
            }
            Log.i(TAG, "常驻服务已拉起（startForegroundService）");
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "拉起常驻服务失败", t);
            return false;
        }
    }

    /** 沿类链找方法（隐藏 API 常不在本类上）。 */
    private static Method findMethod(Class<?> cls, String name, Class<?>... args) {
        while (cls != null) {
            try {
                return cls.getDeclaredMethod(name, args);
            } catch (NoSuchMethodException e) {
                cls = cls.getSuperclass();
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    /**
     * 沿类链按「方法名 + 参数个数」找方法。
     *
     * ★ 为什么不用精确签名（2026-12-27 实测）：
     *   ContextImpl.startForegroundServiceAsUser 在这个 ROM 上的
     *   第二个参数类型不是 int（getDeclaredMethod(name, Intent, int) 找不到），
     *   但方法确实存在。所以改用「名字 + 参数个数」宽松匹配，
     *   再按第 2 个参数是 int 就传 userId，否则传 UserHandle 反射构造。
     */
    private static Method findMethodLoose(Class<?> cls, String name, int argCount) {
        while (cls != null) {
            try {
                for (Method mm : cls.getDeclaredMethods()) {
                    if (mm.getName().equals(name)
                            && mm.getParameterTypes().length == argCount) {
                        return mm;
                    }
                }
            } catch (Throwable ignore) { }
            cls = cls.getSuperclass();
        }
        return null;
    }

    /** 立即触发一次（用于测试 / 开机补偿） */
    public static void triggerNow(Context ctx) {
        try {
            PendingIntent pi = pendingIntent(ctx);
            pi.send();
        } catch (Throwable t) {
            Log.e(TAG, "trigger failed", t);
        }
    }

    private static PendingIntent pendingIntent(Context ctx) {
        Intent i = new Intent(ctx, UpdateReceiver.class);
        i.setAction(ACTION_UPDATE);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getBroadcast(ctx, 1001, i, flags);
    }
}
