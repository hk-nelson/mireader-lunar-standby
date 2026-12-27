package com.duokan.calendar;

import android.content.Context;
import android.content.SharedPreferences;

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
    private static final String KEY_LAST_UPDATE_DAY = "last_update_day";
    /** 免重启架构专用：记录「悬浮层内容对应的自然日」 */
    private static final String KEY_STANDBY_DAY = "standby_content_day";
    private static final String KEY_LAST_ATTEMPT_TS = "last_attempt_ts";
    private static final String KEY_FAIL_COUNT = "fail_count";
    /** 每日自动更新时刻（时），可运行时改，不用重建 APK */
    private static final String KEY_UPDATE_HOUR = "update_hour";
    /** 每日自动更新时刻（分），可运行时改，不用重建 APK */
    private static final String KEY_UPDATE_MINUTE = "update_minute";

    /** 连续失败达到这个次数，当天就不再自动重试（防重启循环） */
    public static final int MAX_FAIL = 3;

    public static String today() {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(new Date());
    }

    public static void markUpdatedToday(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        sp.edit()
                .putString(KEY_LAST_UPDATE_DAY, today())
                .putInt(KEY_FAIL_COUNT, 0)
                .apply();
    }

    public static boolean isUpdatedToday(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        return today().equals(sp.getString(KEY_LAST_UPDATE_DAY, ""));
    }

    public static String lastUpdateDay(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        return sp.getString(KEY_LAST_UPDATE_DAY, "(none)");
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
                .apply();
    }

    // ---------------- 免重启架构：悬浮层内容自然日 ----------------

    /**
     * 记录「悬浮层当前显示的内容对应哪个自然日」。
     * 与旧的 last_update_day 分开，避免与旧 recovery 链的状态混淆。
     */
    public static void markStandbyContentDay(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        sp.edit().putString(KEY_STANDBY_DAY, today()).apply();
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

    // ---------------- 失败计数 / 冷却 ----------------

    /** 记录一次尝试（无论成败），返回失败次数。 */
    public static int markAttempt(Context ctx, boolean success) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        int fail = sp.getInt(KEY_FAIL_COUNT, 0);
        if (success) {
            fail = 0;
        } else {
            fail = fail + 1;
        }
        sp.edit()
                .putLong(KEY_LAST_ATTEMPT_TS, System.currentTimeMillis())
                .putInt(KEY_FAIL_COUNT, fail)
                .apply();
        return fail;
    }

    public static int failCount(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        return sp.getInt(KEY_FAIL_COUNT, 0);
    }

    /**
     * 是否允许自动重试。
     * 条件：今天还没更新成功，且连续失败次数未超上限。
     */
    public static boolean shouldAutoRun(Context ctx) {
        if (isUpdatedToday(ctx)) return false;
        return failCount(ctx) < MAX_FAIL;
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
        sp.edit()
                .putInt(KEY_UPDATE_HOUR, hour)
                .putInt(KEY_UPDATE_MINUTE, minute)
                .apply();
        CalendarUpdater.scheduleDaily(ctx, hour, minute);
    }
}
