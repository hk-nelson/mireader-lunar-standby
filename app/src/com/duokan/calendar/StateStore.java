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
    private static final String KEY_LAST_ATTEMPT_TS = "last_attempt_ts";
    private static final String KEY_FAIL_COUNT = "fail_count";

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
}
