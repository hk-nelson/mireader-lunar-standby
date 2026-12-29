package com.duokan.calendar;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 记录「今天是否已更新」，用于开机补更与幂等判断。
 *
 * 另外记录「上次尝试的时间」和「连续失败次数」，
 * 防止 recovery 安装失败导致的开机无限重启循环。
 */
public class StateStore {

    private static final String PREF = "calendar_state";

    private static final String TAG = "StateStore";
    private static final String KEY_LAST_UPDATE_DAY = "last_update_day";
    /**
     * 「定时任务专用」的完成日标记（2026-12-27）。
     *
     * ★ 为什么必须和 KEY_LAST_UPDATE_DAY 分开：
     *   之前只有一个 last_update_day，手动点「立即执行重启更新」也会写它，
     *   于是当天的定时任务到点时命中「already updated today, skip」，
     *   表现为「设了预定时间，到点没动静、不重启」。
     *   两个语义必须分开记：
     *     last_update_day    = 设备上的壁纸数据是不是已经是今天的（真实状态，
     *                          开机补更靠它判断要不要再跑一次）
     *     scheduled_run_day  = 今天的「定时任务」自己有没有已经跑过
     *                          （定时任务的去重只看这个）
     */
    private static final String KEY_SCHEDULED_RUN_DAY = "scheduled_run_day";
    /** 免重启架构专用：记录「悬浮层内容对应的自然日」 */
    private static final String KEY_STANDBY_DAY = "standby_content_day";
    private static final String KEY_LAST_ATTEMPT_TS = "last_attempt_ts";
    private static final String KEY_FAIL_COUNT = "fail_count";
    /**
     * 失败计数所属的自然日（2026-12-28 新增）。
     *
     * ★ 为什么需要：
     *   定时任务的失败熔断依赖 failCount，但 failCount 原本
     *   只在【成功】时才清零。若今天失败 3 次触发熔断，
     *   明天 failCount 仍是 3 → 熔断永久生效 → 闹钟再也不重启。
     *   加日期戳后，跨天读到不同日期即视为 0 次失败，
     *   熔断自动恢复。
     *
     * ★ 2026-12-28 再次修正（熔断阈值语义）：
     *   本键现在表示【连续失败的天数】，不是「同一天内失败了几次」。
     *   原因：定时任务一天只触发一次，「当天失败 3 次」永远达不到，
     *   熔断形同虚设；一旦 recovery 装不上，设备会每天定时重启
     *   失败且永远修不好。
     */
    private static final String KEY_FAIL_DAY = "fail_day";
    /**
     * 上一次【失败】发生在哪一天（2026-12-28 新增）。
     *
     * ★ 连续失败天数的判定依据：
     *   连续 = 上一次失败那天就是「昨天」或「今天」。
     *   如果上次失败是 3 天前，说明中间有成功的日子，streak 断开。
     */
    private static final String KEY_FAIL_LAST_DAY = "fail_last_day";
    /** 每日自动更新时刻（时），可运行时改，不用重建 APK */
    private static final String KEY_UPDATE_HOUR = "update_hour";
    /** 每日自动更新时刻（分），可运行时改，不用重建 APK */
    private static final String KEY_UPDATE_MINUTE = "update_minute";
    /**
     * 启用模式开关（2026-12-27 建立，2026-12-29 语义更新）。
     *
     *   "reboot"  = 重启模式：生成 PNG → 改写 framework-res 14 项资源
     *               → recovery 安装 → 重启生效。默认，正式生产路线。
     *   "noreboot"= 免重启模式：生成 PNG → root 写入运行时目录
     *               → LSPosed hook 系统原生 LunarCalendarView 显示，不重启。
     *
     * ★ 2026-12-29 语义变更（路线决策）：
     *   免重启模式**不再**用 App 自建悬浮层（原 StandbyCalendarService），
     *   那条路线已作废并删除。免重启模式现在对接**路线丙**：
     *   LSPosed hook 系统原生 LunarCalendarView，
     *   接管系统自己那条显示链。详见 docs/ROUTE-DECISION-2026-12-29.md
     */
    private static final String KEY_DISPLAY_MODE = "display_mode";

    /**
     * 息屏壁纸种类（2026-12-29，正式版 v1.0.0 新增）。
     *   "calendar" = 日历壁纸（黑底农历图，由 App 每日生成）—— 默认
     *   "photo"    = 照片壁纸（用户预先导入 /sdcard/MireaderWallpaper/ 里的图）
     *
     * ★ 生效时机：重启时。
     *   开关本身只写状态；真正读取是在「生成壁纸」那一刻
     *   （WallpaperSource.build），而生成发生在 recovery 重启链里，
     *   所以手动重启和闹钟定时重启都会带上最新的选择。
     */
    private static final String KEY_WALLPAPER_TYPE = "wallpaper_type";
    /**
     * 照片壁纸当前选中的照片序号（2026-12-29）。
     * 对应 WallpaperSource.listPhotos() 返回数组的下标。
     */
    private static final String KEY_PHOTO_INDEX = "photo_index";

    /** 显示模式取值 */
    public static final String MODE_REBOOT = "reboot";
    public static final String MODE_NOREBOOT = "noreboot";

    /** 壁纸种类取值 */
    public static final String WALLPAPER_CALENDAR = "calendar";
    public static final String WALLPAPER_PHOTO = "photo";

    /**
     * 连续失败达到这个天数后触发熔断（防重启循环）。
     *
     * ★ 2026-12-28 语义修正：
     *   原来是「当天失败 3 次」，但定时任务一天只触发一次，
     *   这个阈值永远达不到 → 熔断形同虚设 →
     *   recovery 装不上时设备会每天定时重启失败、永远修不好。
     *   现在改为「连续失败 3 天」，可实际触发。
     */
    public static final int MAX_FAIL_DAYS = 3;
    /**
     * 熔断后的冷却天数（2026-12-28）。
     *
     * ★ 为什么需要冷却而不是永久停用：
     *   熔断的目的是「别再天天重启失败了」，不是「永远不更新」。
     *   冷却结束后允许一次试探性尝试：
     *     成功 → 计数清零、熔断解除，完全恢复正常；
     *     失败 → 重新熔断，再冷却。
     *   这样既避免长期空转耗电，又保留了自愈能力。
     */
    public static final int COOLDOWN_DAYS = 1;

    public static String today() {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(new Date());
    }

    public static void markUpdatedToday(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        // ★ 用 commit()：这个标记写在 reboot recovery 之前，
        //   进程随后即被杀，apply() 的异步落盘可能来不及完成。
        // ★ 2026-12-28：成功时一并清掉连续失败计数与失败日期戳，
        //   让熔断完全解除（成功即恢复正常）。
        sp.edit()
                .putString(KEY_LAST_UPDATE_DAY, today())
                .putInt(KEY_FAIL_COUNT, 0)
                .putString(KEY_FAIL_DAY, today())
                .putString(KEY_FAIL_LAST_DAY, "")
                .commit();
    }

    public static boolean isUpdatedToday(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        return today().equals(sp.getString(KEY_LAST_UPDATE_DAY, ""));
    }

    public static String lastUpdateDay(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        return sp.getString(KEY_LAST_UPDATE_DAY, "(none)");
    }

    // ---------------- 定时任务专用记账（2026-12-27）----------------

    /**
     * 标记「今天的定时任务已经跑过」。
     * 只由定时任务（闹钟触发）路径调用。
     */
    public static void markScheduledRunToday(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        // ★ 用 commit() 而不是 apply()：
        //   这个标记是在 reboot recovery 之前写的，进程会在几秒内被杀，
        //   apply() 是异步落盘，有可能来不及写完就被打断，标记丢失，
        //   结果就是「同一天的定时任务被触发两次」。
        sp.edit().putString(KEY_SCHEDULED_RUN_DAY, today()).commit();
    }

    /** 今天的定时任务是否已经跑过（定时任务去重只看这个） */
    public static boolean isScheduledRunToday(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        return today().equals(sp.getString(KEY_SCHEDULED_RUN_DAY, ""));
    }

    /** 定时任务上次跑过的日期（显示用） */
    public static String scheduledRunDay(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        return sp.getString(KEY_SCHEDULED_RUN_DAY, "(none)");
    }

    /** 写入指定的「定时任务完成日」（测试用） */
    public static void setScheduledRunDay(Context ctx, String day) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        sp.edit().putString(KEY_SCHEDULED_RUN_DAY, day).commit();
    }

    /** 清空「定时任务完成日」（测试用） */
    public static void clearScheduledRunMark(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        sp.edit().remove(KEY_SCHEDULED_RUN_DAY).commit();
    }

    /**
     * 清掉「今天已更新」标记与失败计数。
     * 用途：验证定时器到点是否真的触发了更新流程 ——
     *       若不先清，到点会走 skip 分支，日志上看不出真实执行。
     */
    public static void clearUpdateMark(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        sp.edit()
                .remove(KEY_LAST_UPDATE_DAY)
                .remove(KEY_FAIL_COUNT)
                .remove(KEY_FAIL_DAY)
                .remove(KEY_FAIL_LAST_DAY)
                .apply();
    }

    /**
     * 只撤销「今天已更新」标记，【不动】熔断计数。
     *
     * ★ 2026-12-29 新增：用于「reboot 请求失败」的场景。
     *   clearUpdateMark() 会把失败计数也清掉，那样这次失败就
     *   不会被计入熔断 —— 设备会天天失败天天重试，正是熔断要防的。
     *   这里只摘掉 last_update_day，让 doRun 后续的 markAttempt(false)
     *   能正常累加连续失败天数。
     */
    public static void clearUpdatedMarkOnly(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        sp.edit().remove(KEY_LAST_UPDATE_DAY).commit();
    }

    // ---------------- 免重启架构：悬浮层内容自然日 ----------------

    /**
     * 记录「悬浮层当前显示的内容对应哪个自然日」。
     * 与旧的 last_update_day 分开，避免与旧 recovery 链的状态混淆。
     */
    public static void markStandbyContentDay(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        // ★ 2026-12-29 改 apply() → commit()：
        //   免重启链写完 PNG 后立刻标记「今天已生成」。
        //   apply() 是异步落盘，而息屏后进程随时可能被回收，
        //   标记丢失 → 第二天重复生成（浪费一次算力）。
        sp.edit().putString(KEY_STANDBY_DAY, today()).commit();
    }

    /** 悬浮层内容是否已是今天（自然日比较，不是精确到时分秒） */
    public static boolean isStandbyContentToday(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        return today().equals(sp.getString(KEY_STANDBY_DAY, ""));
    }

    public static String standbyContentDay(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        return sp.getString(KEY_STANDBY_DAY, "(none)");
    }

    /** 清除「悬浮层内容对应自然日」标记（强制下次重新生成） */
    public static void clearStandbyContentDay(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        sp.edit().remove(KEY_STANDBY_DAY).apply();
    }

    /** A/B 实验开关：不替换背景，用系统 photo5 资源原样显示 */
    public static void setAbNoBg(Context ctx, boolean on) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        sp.edit().putBoolean("ab_no_bg", on).apply();
    }

    public static boolean isAbNoBg(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        return sp.getBoolean("ab_no_bg", false);
    }

    /**
     * 是否走「系统同款解码路径」。
     *
     * ★ 2026-12-27：免重启要做到与重启链显示效果一致，必须复现系统的
     *   完整渲染链：
     *     decodeResource 按密度放大 1.25×（1404×1872 → 1755×2340）
     *       → ImageView FIT_XY 缩回 1404×1872
     *   这一来一回会让 1px 细线被重采样「渗」到相邻行、边缘发灰，
     *   而重启链显示的正是这个结果。
     *
     *   之前我们用 decodeFile(inScaled=false) 直接得 1404×1872，
     *   与视图同尺寸不缩放 → 线更锐利 → 与重启链不一致。
     *
     *   默认 true（与重启链一致）。
     */
    public static void setSystemDecodePath(Context ctx, boolean on) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        sp.edit().putBoolean("system_decode_path", on).apply();
    }

    public static boolean isSystemDecodePath(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        return sp.getBoolean("system_decode_path", true);
    }

    /**
     * 免重启悬浮层的窗口 type（实验用）。
     *
     * ★ 2026-12-27 实测更正：
     *   之前注释写「系统 2006 → baseLayer 221000，我们 2010 → 261000（更高）」，
     *   实测反了：
     *     系统 SuspendLogo#0  z=261000  visibleRegion=[0,0,1404,1872]  ← 在上面，真正显示
     *     我们的 SuspendLogo#1 z=221000  visibleRegion=[0,0,0,0]      ← 在下面，被完全遮住
     *   → 免重启其实从未真正显示在屏幕上；看到的画面一直是系统的方案 A 图。
     *
     *   要让免重启生效，必须让我们的窗口层级高于系统那个。
     */
    public static void setOverlayType(Context ctx, int type) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        sp.edit().putInt("overlay_type", type).apply();
    }

    public static int getOverlayType(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        return sp.getInt("overlay_type", 2010);
    }

    /**
     * 免重启悬浮层的测试色（0 = 正常；否则整层刷成纯色）。
     * 用于验证「我们的层到底有没有参与显示」。
     */
    public static void setTestColor(Context ctx, int color) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        sp.edit().putInt("test_color", color).apply();
    }

    public static int getTestColor(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        return sp.getInt("test_color", 0);
    }

    /**
     * 标记条开关：在我们的层顶部压一条红色横条，
     * 用于区分「我们的层」和「系统层」（2026-12-27）。
     */
    public static void setMarker(Context ctx, boolean on) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        sp.edit().putBoolean("marker", on).apply();
    }

    public static boolean isMarker(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        return sp.getBoolean("marker", false);
    }

    /**
     * 空内容模式：窗口存在但完全不画内容（2026-12-27）。
     * 用于判定熄屏帧里到底是系统层还是我们的层在显示。
     */
    public static void setNoContent(Context ctx, boolean on) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        sp.edit().putBoolean("nocontent", on).apply();
    }

    public static boolean isNoContent(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        return sp.getBoolean("nocontent", false);
    }

    /**
     * 隐藏日期文字（叠加对照实验，2026-12-27）。
     * 熄屏时系统层与我们的层都会画日期，e-ink 墨迹叠加使我们的偏亮。
     */
    public static void setHideText(Context ctx, boolean on) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        sp.edit().putBoolean("hidetext", on).apply();
    }

    public static boolean isHideText(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        return sp.getBoolean("hidetext", false);
    }

    /**
     * 悬浮层窗口 title（实验用）。
     *
     * ★ 2026-12-27 实测：
     *   title="SuspendLogo" 会触发 WMS 的特殊处理，把我们的窗口
     *   强行压到 baseLayer 221000，而系统那个息屏窗口在 261000。
     *   → 我们的层永远在下面，纯红测试色证明完全不参与显示。
     *   改 title 可以拿到普通层级，看是否就能显示在系统层之上。
     */
    public static void setOverlayTitle(Context ctx, String title) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        sp.edit().putString("overlay_title", title).apply();
    }

    public static String getOverlayTitle(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        return sp.getString("overlay_title", "SuspendLogo");
    }

    /**
     * 悬浮层的 refreshMode（实验用）。
     *
     * ★ 2026-12-27 实测对比（dumpsys window windows）：
     *   我们的: ty=2010 fl=#1000318 refreshMode=84  mBaseLayer=261000 isVisible=true
     *   系统的: ty=2006 fl=#1010518 refreshMode=4   mBaseLayer=221000
     *   → 我们在顶层且 visible，但 e-ink 面板上抓不到红色；
     *     refreshMode 决定面板是否刷新该层，系统用 4，我们用 84（默认）。
     */
    public static void setRefreshMode(Context ctx, int mode) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        sp.edit().putInt("refresh_mode", mode).apply();
    }

    public static int getRefreshMode(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        return sp.getInt("refresh_mode", 4);
    }

    // ---------------- 失败计数 / 熔断 ----------------
    //
    // ★ 2026-12-28 语义定稿：连续失败【天数】streak
    //
    //   原实现是「当天失败了几次」（fail_count + fail_day），
    //   但定时任务一天只触发一次 → 阈值 3 永远达不到 → 熔断形同虚设。
    //
    //   现在的语义：
    //     成功           → streak = 0（完全清零，恢复正常）
    //     失败           → streak = 上次 streak + 1（若上次失败不是昨天/今天则从 1 开始）
    //     streak >= 3    → 熔断，暂停自动重试
    //     熔断后进入冷却 → 冷却结束允许一次试探
    //
    //   关键：跨天时【不】直接清零。跨天归零会让「天天失败」
    //   永远达不到阈值，等于没有熔断。连续性由 fail_last_day 判定。

    /** 计算两个日期字符串相差的天数（b - a），日期格式 yyyy-MM-dd */
    private static int daysBetween(String a, String b) {
        try {
            SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA);
            long t1 = f.parse(a).getTime();
            long t2 = f.parse(b).getTime();
            return (int) ((t2 - t1) / (24L * 60L * 60L * 1000L));
        } catch (Throwable t) {
            return Integer.MAX_VALUE;   // 解析失败：视为相隔很远（streak 断开）
        }
    }

    /**
     * 记录一次尝试（无论成败），返回当前连续失败天数。
     */
    public static int markAttempt(Context ctx, boolean success) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        String today = today();
        int streak;
        if (success) {
            // 成功 → 连续失败计数完全清零
            streak = 0;
        } else {
            int prev = sp.getInt(KEY_FAIL_COUNT, 0);
            String lastDay = sp.getString(KEY_FAIL_LAST_DAY, "");
            // 连续性判定：上次失败发生在今天或昨天 → streak 累加；
            // 否则（更早 / 从未失败）→ 重新从 1 开始。
            if (!lastDay.isEmpty()
                    && (today.equals(lastDay) || daysBetween(lastDay, today) == 1)) {
                streak = prev + 1;
            } else {
                streak = 1;
            }
        }
        SharedPreferences.Editor ed = sp.edit()
                .putLong(KEY_LAST_ATTEMPT_TS, System.currentTimeMillis())
                .putInt(KEY_FAIL_COUNT, streak)
                .putString(KEY_FAIL_DAY, today);
        if (success) {
            ed.putString(KEY_FAIL_LAST_DAY, "");
        } else {
            ed.putString(KEY_FAIL_LAST_DAY, today);
        }
        ed.apply();
        return streak;
    }

    /**
     * 当前连续失败天数。
     *
     * ★ 与 markAttempt 的语义保持一致：跨天【不】清零。
     *   连续性由 fail_last_day 判定 —— 如果上次失败早于昨天，
     *   说明中间断过，streak 应视为 0。
     */
    public static int failCount(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        int streak = sp.getInt(KEY_FAIL_COUNT, 0);
        if (streak <= 0) {
            return 0;
        }
        String lastDay = sp.getString(KEY_FAIL_LAST_DAY, "");
        if (lastDay.isEmpty()) {
            return 0;
        }
        String today = today();
        // 上次失败是今天或昨天 → 连续，保留 streak
        if (today.equals(lastDay) || daysBetween(lastDay, today) == 1) {
            return streak;
        }
        // 上次失败早于昨天 → 中间断过，streak 失效
        return 0;
    }

    /**
     * 熔断是否打开。
     *
     * 条件：连续失败天数已达上限，且还在冷却期之内。
     * 冷却期结束后自动放行一次试探性尝试（成功即完全恢复）。
     */
    public static boolean isFailCircuitOpen(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        int streak = sp.getInt(KEY_FAIL_COUNT, 0);
        if (streak < MAX_FAIL_DAYS) {
            return false;
        }
        String lastDay = sp.getString(KEY_FAIL_LAST_DAY, "");
        if (lastDay.isEmpty()) {
            return false;
        }
        int gap = daysBetween(lastDay, today());
        // gap >= 1 表示距上次失败已过 COOLDOWN_DAYS 天 → 冷却结束，放行试探
        return gap < COOLDOWN_DAYS;
    }

    /**
     * 是否允许自动重试。
     *
     * 条件：今天还没更新成功，且熔断未打开。
     */
    public static boolean shouldAutoRun(Context ctx) {
        if (isUpdatedToday(ctx)) return false;
        return !isFailCircuitOpen(ctx);
    }

    // ---------------- 熔断自测钩子（2026-12-28）----------------
    //
    // ★ 为什么需要：
    //   熔断逻辑的连续性判定跨多天，靠自然等待没法验证。
    //   设备无 root，读不到 SharedPreferences 文件，
    //   所以提供一组「注入指定日期的失败/成功」的调试入口，
    //   用真实 Java 代码跑完整个状态机，结果打到 logcat。

    /** 注入一次失败（指定日期），返回当前 streak */
    public static int debugMarkFailOn(Context ctx, String day) {
        return debugMark(ctx, false, day);
    }

    /** 注入一次成功（指定日期），返回当前 streak */
    public static int debugMarkSuccessOn(Context ctx, String day) {
        return debugMark(ctx, true, day);
    }

    private static int debugMark(Context ctx, boolean success, String day) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        int streak;
        if (success) {
            streak = 0;
        } else {
            int prev = sp.getInt(KEY_FAIL_COUNT, 0);
            String lastDay = sp.getString(KEY_FAIL_LAST_DAY, "");
            if (!lastDay.isEmpty()
                    && (day.equals(lastDay) || daysBetween(lastDay, day) == 1)) {
                streak = prev + 1;
            } else {
                streak = 1;
            }
        }
        SharedPreferences.Editor ed = sp.edit()
                .putInt(KEY_FAIL_COUNT, streak)
                .putString(KEY_FAIL_DAY, day)
                .putString(KEY_FAIL_LAST_DAY, success ? "" : day);
        ed.apply();
        return streak;
    }

    /** 读取 streak 原始值与失败日期戳（调试用） */
    public static String debugFailRaw(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        return "streak=" + sp.getInt(KEY_FAIL_COUNT, 0)
                + " fail_last_day=" + sp.getString(KEY_FAIL_LAST_DAY, "(none)")
                + " fail_day=" + sp.getString(KEY_FAIL_DAY, "(none)")
                + " read=" + failCount(ctx)
                + " circuit=" + isFailCircuitOpen(ctx);
    }

    /** 以指定日期为「今天」判断熔断是否打开（调试用） */
    public static boolean debugCircuitOpenOn(Context ctx, String day) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        int streak = sp.getInt(KEY_FAIL_COUNT, 0);
        if (streak < MAX_FAIL_DAYS) {
            return false;
        }
        String lastDay = sp.getString(KEY_FAIL_LAST_DAY, "");
        if (lastDay.isEmpty()) {
            return false;
        }
        return daysBetween(lastDay, day) < COOLDOWN_DAYS;
    }

    /** 清空失败计数（调试用） */
    public static void debugClearFail(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        sp.edit().remove(KEY_FAIL_COUNT).remove(KEY_FAIL_DAY)
                .remove(KEY_FAIL_LAST_DAY).apply();
    }

    // ---------------- 每日更新时刻（可运行时配置）----------------

    /** 读每日更新时刻（时）。未设置时回落到 CalendarUpdater 的默认值。 */
    public static int updateHour(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        return sp.getInt(KEY_UPDATE_HOUR, CalendarUpdater.UPDATE_HOUR);
    }

    /** 读每日更新时刻（分）。未设置时回落到 CalendarUpdater 的默认值。 */
    public static int updateMinute(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        return sp.getInt(KEY_UPDATE_MINUTE, CalendarUpdater.UPDATE_MINUTE);
    }

    /**
     * 设置每日更新时刻并立即重排闹钟。
     *
     * 用途：不用重建 APK 就能调整每天几点自动更新
     * （例如把触发时刻推到「修好后 5 分钟」，方便当场验证）。
     */
    public static void setUpdateTime(Context ctx, int hour, int minute) {
        if (hour < 0 || hour > 23 || minute < 0 || minute > 59) {
            throw new IllegalArgumentException("bad time " + hour + ":" + minute);
        }
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        // ★ 2026-12-29 改 apply() → commit()：
        //   闹钟时刻必须【立即落盘】。原来用 apply()（异步），
        //   而下面 scheduleDaily(ctx) 会重读这里的 hour/minute ——
        //   apply 还没落盘就读到旧值，闹钟被排到错误的时间。
        //   commit() 是同步的，这里多花几毫秒换确定性。
        sp.edit()
                .putInt(KEY_UPDATE_HOUR, hour)
                .putInt(KEY_UPDATE_MINUTE, minute)
                .commit();
        // ★ 2026-12-29 路线决策修正（老大明确要求）：
        //   「免重启模式跟闹钟无关」→ 免重启模式下改了更新时刻
        //   也不该排闹钟（排了也没人用，因为免重启不靠闹钟更新）。
        //   → 只在重启模式下排。
        if (isNorebootMode(ctx)) {
            Log.i(TAG, "免重启模式：不排每日闹钟（更新时刻已保存但不生效）");
        } else {
            CalendarUpdater.scheduleDaily(ctx, hour, minute);
        }
    }

    // ---------------- 显示模式开关（重启 / 免重启）----------------

    /**
     * 读当前显示模式。
     *
     * ★ 默认是 "reboot"（方案 A，正式生产路线）。
     *   未写过这个键、或者值非法，都回落到 reboot —— 保证
     *   「开关还没设置」和「设置坏了」两种情况下都不会静默退到
     *   尚未完成验证的免重启链上。
     */
    public static String displayMode(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        String m = sp.getString(KEY_DISPLAY_MODE, MODE_REBOOT);
        if (MODE_NOREBOOT.equals(m)) return MODE_NOREBOOT;
        return MODE_REBOOT;
    }

    /** 是否为免重启模式 */
    public static boolean isNorebootMode(Context ctx) {
        return MODE_NOREBOOT.equals(displayMode(ctx));
    }

    /** 是否为重启模式（方案 A） */
    public static boolean isRebootMode(Context ctx) {
        return MODE_REBOOT.equals(displayMode(ctx));
    }

    /**
     * 切换显示模式。
     *
     * @param mode "reboot" 或 "noreboot"
     */
    public static void setDisplayMode(Context ctx, String mode) {
        if (!MODE_REBOOT.equals(mode) && !MODE_NOREBOOT.equals(mode)) {
            throw new IllegalArgumentException("bad display mode: " + mode);
        }
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        // ★ 2026-12-29 改 apply() → commit()：切换显示模式后用户可能
        //   立刻点「立即重启」，而重启链几秒后才读这个值。
        //   apply() 异步落盘 → 极端情况下读到旧模式，走错链。
        sp.edit().putString(KEY_DISPLAY_MODE, mode).commit();
    }

    /**
     * 重置全部设置为出厂默认。
     *
     * ★ 2026-12-29 新增 —— 实机发现的问题：
     *   rollback.sh state 分支用 `pm clear` 清状态，对本 App **无效**。
     *   原因：App 跑在 android.uid.system，
     *   pm clear 对 system uid 的应用只返回 "Success" 但什么都没清，
     *   shell（uid 2000）也没权限直接删 shared_prefs。
     *   结果是回退脚本「报告成功、实际没清」—— 最坏的一种失败。
     *
     *   修法：提供 App 侧的重置入口，由脚本通过广播调用。
     *   App 自己有权限改自己的 shared_prefs。
     *
     * 重置内容（全部回到 v1.0.0 出厂值）：
     *   - 壁纸种类 → 日历
     *   - 显示模式 → 重启
     *   - 照片索引 → 0
     *   - 更新时刻 → 保持（这是用户设置，不该被回退掉）
     *   - 更新记账 / 失败计数 / 熔断 → 清空
     */
    public static void resetAllSettings(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        sp.edit()
                .putString(KEY_WALLPAPER_TYPE, WALLPAPER_CALENDAR)
                .putString(KEY_DISPLAY_MODE, MODE_REBOOT)
                .putInt(KEY_PHOTO_INDEX, 0)
                .remove(KEY_LAST_UPDATE_DAY)
                .remove(KEY_SCHEDULED_RUN_DAY)
                .remove(KEY_STANDBY_DAY)
                .remove(KEY_LAST_ATTEMPT_TS)
                .remove(KEY_FAIL_COUNT)
                .remove(KEY_FAIL_DAY)
                .remove(KEY_FAIL_LAST_DAY)
                .commit();
    }

    // ---------------- 息屏壁纸种类开关（日历 / 照片）----------------
    //
    // ★ 2026-12-29 正式版 v1.0.0 新增。
    //   用户要求：「增加开关，选择壁纸的种类，一类是预先导入的照片，
    //              一类是目前的日历壁纸。这个开关应该在重启时生效。」

    /**
     * 读当前息屏壁纸种类。
     *
     * ★ 默认 "calendar"（日历壁纸）—— 保持与 v1.0.0 之前的行为完全一致，
     *   升级到正式版不会改变任何人的现有显示效果。
     *   非法值也回落到 calendar（宁可显示日历，也不要白屏）。
     */
    public static String wallpaperType(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        String t = sp.getString(KEY_WALLPAPER_TYPE, WALLPAPER_CALENDAR);
        if (WALLPAPER_PHOTO.equals(t)) return WALLPAPER_PHOTO;
        return WALLPAPER_CALENDAR;
    }

    /** 是否为照片壁纸 */
    public static boolean isPhotoWallpaper(Context ctx) {
        return WALLPAPER_PHOTO.equals(wallpaperType(ctx));
    }

    /** 是否为日历壁纸（默认） */
    public static boolean isCalendarWallpaper(Context ctx) {
        return WALLPAPER_CALENDAR.equals(wallpaperType(ctx));
    }

    /**
     * 切换息屏壁纸种类。
     *
     * ★ 只写状态，不立刻生效 —— 用户要求「重启时生效」。
     *   真正的读取点在 WallpaperSource.build()，
     *   而它位于 recovery 重启链里，所以手动重启与闹钟定时重启
     *   两条路径都会带上最新选择。
     *
     * @param type "calendar" 或 "photo"
     */
    public static void setWallpaperType(Context ctx, String type) {
        if (!WALLPAPER_CALENDAR.equals(type) && !WALLPAPER_PHOTO.equals(type)) {
            throw new IllegalArgumentException("bad wallpaper type: " + type);
        }
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        // ★ 2026-12-29 改 apply() → commit()：
        //   用户切了壁纸种类后可能【立刻】点「立即重启」，
        //   而重启链要几秒后才读这个值。apply() 是异步落盘，
        //   极端情况下会读到旧的「日历」，导致切了不生效。
        sp.edit().putString(KEY_WALLPAPER_TYPE, type).commit();
    }

    /** 读照片壁纸当前选中的照片序号 */
    public static int photoIndex(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        int i = sp.getInt(KEY_PHOTO_INDEX, 0);
        return i < 0 ? 0 : i;
    }

    /** 设置照片壁纸当前选中的照片序号 */
    public static void setPhotoIndex(Context ctx, int index) {
        if (index < 0) index = 0;
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        sp.edit().putInt(KEY_PHOTO_INDEX, index).commit();
    }
}
