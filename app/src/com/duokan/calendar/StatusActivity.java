package com.duokan.calendar;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 状态面板（唯一的用户界面）。
 *
 * 显示：
 *  - 今天日期与农历
 *  - 上次生成日期（自然日比对）
 *  - 常驻服务状态
 *  - 「立即生成一次」按钮（手动预生成，不重启设备）
 */
public class StatusActivity extends Activity {

    private static final String TAG = "StatusAct";

    private TextView info;
    private ExecutorService es = Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(40, 50, 40, 40);

        TextView title = new TextView(this);
        title.setText("日历息屏");
        title.setTextSize(22);
        title.setGravity(Gravity.CENTER);
        root.addView(title);

        info = new TextView(this);
        info.setTextSize(15);
        info.setPadding(0, 40, 0, 40);
        root.addView(info);

        Button btn = new Button(this);
        btn.setText("立即生成一次息屏图（不重启）");
        btn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                btn.setEnabled(false);
                info.setText("正在生成…\n\n" + describe());
                es.submit(new Runnable() {
                    @Override
                    public void run() {
                        boolean success;
                        try {
                            android.graphics.Bitmap bmp = DarkCalendarBuilder.build(
                                    getApplicationContext());
                            success = bmp != null;
                            if (success) {
                                StateStore.markStandbyContentDay(getApplicationContext());
                                exportPng(bmp);
                            }
                        } catch (Throwable t) {
                            Log.e(TAG, "manual generate failed", t);
                            success = false;
                        }
                        final boolean result = success;
                        new Handler(Looper.getMainLooper()).post(new Runnable() {
                            @Override
                            public void run() {
                                btn.setEnabled(true);
                                info.setText("生成结果：" + (result ? "成功" : "失败")
                                        + "\n\n" + describe());
                            }
                        });
                    }
                });
            }
        });
        root.addView(btn);

        // 重启更新链的手动入口：明天的闭环验证用。
        // 注意：会触发 reboot recovery，设备会重启。
        final Button btnReboot = new Button(this);
        btnReboot.setText(StateStore.isNorebootMode(this)
                ? "立即执行免重启更新（不重启设备）"
                : "立即执行重启更新（会重启设备）");
        btnReboot.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                btnReboot.setEnabled(false);
                info.setText((StateStore.isNorebootMode(getApplicationContext())
                        ? "正在准备免重启更新…"
                        : "正在准备重启更新…")
                        + "\n\n" + describe());
                final Context appCtx = getApplicationContext();
                es.submit(new Runnable() {
                    @Override
                    public void run() {
                        boolean ok;
                        try {
                            // ★ 按显示模式分派：
                            //   重启模式 → recovery 重启更新
                            //   免重启模式 → 只生成 PNG + 刷新悬浮层，不重启
                            ok = StateStore.isNorebootMode(getApplicationContext())
                                    ? NorebootUpdater.run(getApplicationContext(), true)
                                    // ★ 手动触发用 SRC_MANUAL：
                                    //   手动更新不应该把当天的定时任务也标记掉
                                    //   （否则定时任务到点会 skip，表现为「到点不重启」）
                                    : CalendarUpdater.run(getApplicationContext(), true,
                                            CalendarUpdater.SRC_MANUAL);
                        } catch (Throwable t) {
                            Log.e(TAG, "manual reboot update failed", t);
                            ok = false;
                        }
                        final boolean result = ok;
                        new Handler(Looper.getMainLooper()).post(new Runnable() {
                            @Override
                            public void run() {
                                btnReboot.setEnabled(true);
                                boolean nr = StateStore.isNorebootMode(getApplicationContext());
                                info.setText((nr ? "免重启更新：" : "重启更新：")
                                        + (result ? (nr ? "已完成" : "已触发（设备即将重启）")
                                                  : "失败")
                                        + "\n\n" + describe());
                            }
                        });
                    }
                });
            }
        });
        root.addView(btnReboot);

        // ---------- 显示模式开关（重启 / 免重启）----------
        TextView lblMode = new TextView(this);
        lblMode.setText("显示模式");
        lblMode.setTextSize(15);
        lblMode.setPadding(0, 30, 0, 8);
        root.addView(lblMode);

        final Button btnMode = new Button(this);
        btnMode.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // 在两种模式之间切换
                String cur = StateStore.displayMode(StatusActivity.this);
                String next = StateStore.MODE_REBOOT.equals(cur)
                        ? StateStore.MODE_NOREBOOT
                        : StateStore.MODE_REBOOT;
                StateStore.setDisplayMode(getApplicationContext(), next);
                // 切换后立刻生效：
                //   两种模式都要排每日闹钟（2026-12-27 改）
                //   免重启模式的闹钟终点是「生成 PNG + 重载」，不重启
                CalendarUpdater.applyScheduleForMode(getApplicationContext());
                if (StateStore.MODE_NOREBOOT.equals(next)) {
                    CalendarUpdater.startStandbyService(getApplicationContext());
                } else {
                    // 切回重启模式：停掉常驻服务，免得它遮住系统的方案 A 图。
                    // ★ 走统一入口（发「停用」信号 + stopService 兜底）——
                    //   只调 stopService() 的话，AMS 可能因为还有绑定关系
                    //   而不销毁服务，悬浮层窗口会一直 isOnScreen=true。
                    CalendarUpdater.stopStandbyService(getApplicationContext());
                }
                updateModeButton(btnMode);
                // 手动更新按钮的文案也跟着模式变（否则切换后还写着旧模式的说法）
                btnReboot.setText(StateStore.isNorebootMode(getApplicationContext())
                        ? "立即执行免重启更新（不重启设备）"
                        : "立即执行重启更新（会重启设备）");
                refresh();
            }
        });
        root.addView(btnMode);
        updateModeButton(btnMode);

        // ---------- 息屏壁纸种类开关（日历 / 照片）----------
        // ★ 2026-12-29 正式版 v1.0.0。
        //   用户要求：开关在【重启时】生效，不是点一下就变。
        //   所以这里只写状态，不触发任何更新；下次重启时统一生效。
        TextView lblWall = new TextView(this);
        lblWall.setText("息屏壁纸种类");
        lblWall.setTextSize(15);
        lblWall.setPadding(0, 30, 0, 8);
        root.addView(lblWall);

        final Button btnWall = new Button(this);
        btnWall.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // 在「日历」与「照片」之间切换
                String cur = StateStore.wallpaperType(StatusActivity.this);
                String next = StateStore.WALLPAPER_PHOTO.equals(cur)
                        ? StateStore.WALLPAPER_CALENDAR
                        : StateStore.WALLPAPER_PHOTO;
                StateStore.setWallpaperType(getApplicationContext(), next);
                updateWallpaperButton(btnWall);
                refresh();
            }
        });
        root.addView(btnWall);
        updateWallpaperButton(btnWall);

        // ---------- 照片选择（仅照片模式下可用）----------
        final Button btnPhoto = new Button(this);
        btnPhoto.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String[] names = WallpaperSource.listPhotos(getApplicationContext());
                if (names.length == 0) {
                    info.setText("没有找到照片。\n\n请把图片放到：\n"
                            + WallpaperSource.PHOTO_DIR_NAME + "/\n"
                            + "（外置存储根目录）\n\n" + describe());
                    return;
                }
                int cur = StateStore.photoIndex(getApplicationContext());
                if (cur < 0 || cur >= names.length) cur = 0;
                // 循环：点到末尾回到第一张
                int next = (cur + 1) % names.length;
                StateStore.setPhotoIndex(getApplicationContext(), next);
                updateWallpaperButton(btnWall);
                refresh();
            }
        });
        root.addView(btnPhoto);
        updatePhotoButton(btnPhoto);

        // ---------- 修改每日自动更新时刻 ----------
        // 实际使用中这个时刻经常要调（比如「睡前 5 分钟」换「早起后」），
        // 所以在面板上直接改，不用每次走 adb。
        TextView lblTime = new TextView(this);
        lblTime.setText("每日自动更新时刻");
        lblTime.setTextSize(15);
        lblTime.setPadding(0, 30, 0, 8);
        root.addView(lblTime);

        final int curHour = StateStore.updateHour(this);
        final int curMin = StateStore.updateMinute(this);
        final android.app.TimePickerDialog[] pickerHolder = new android.app.TimePickerDialog[1];
        final Button btnTime = new Button(this);
        btnTime.setText(String.format("当前：%02d:%02d　（点击修改）", curHour, curMin));
        btnTime.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (pickerHolder[0] != null && pickerHolder[0].isShowing()) return;
                android.app.TimePickerDialog dlg = new android.app.TimePickerDialog(
                        StatusActivity.this,
                        new android.app.TimePickerDialog.OnTimeSetListener() {
                            @Override
                            public void onTimeSet(android.widget.TimePicker view,
                                                  int hourOfDay, int minute) {
                                StateStore.setUpdateTime(
                                        getApplicationContext(), hourOfDay, minute);
                                // 立刻重排闹钟，让改动马上生效
                                CalendarUpdater.scheduleDaily(getApplicationContext());
                                btnTime.setText(String.format("当前：%02d:%02d　（点击修改）",
                                        hourOfDay, minute));
                                refresh();
                            }
                        },
                        StateStore.updateHour(StatusActivity.this),
                        StateStore.updateMinute(StatusActivity.this),
                        true);
                pickerHolder[0] = dlg;
                dlg.show();
            }
        });
        root.addView(btnTime);

        setContentView(root);
        refresh();
        autoGenerate();
    }
    @Override
    protected void onResume() {
        super.onResume();
        // ★ 补排每日闹钟（2026-12-27）。
        //   闹钟在 App 进程被 force-stop / 被系统杀时会一并被取消，
        //   且不会自动恢复 —— 结果就是「昨天还在自动更新，今天不更新了」。
        //   这里在每次打开界面时幂等补排一次（同一个 PendingIntent，重复排只是覆盖）。
        //   免重启模式用不到闹钟，改由 applyScheduleForMode 取消。
        try {
            CalendarUpdater.applyScheduleForMode(this);
        } catch (Throwable t) {
            android.util.Log.w("StatusActivity", "补排每日闹钟失败", t);
        }
        refresh();
    }

    /**
     * 自动生成并导出预览图（供真机核对画面）。
     *
     * e-ink 设备上用 adb input tap 触发按钮不可靠（点击事件经常不达），
     * 所以改成进入页面即自动生成一次，既保证有可核对的产物，
     * 也省掉手动点击这一步。
     */
    private void autoGenerate() {
        es.submit(new Runnable() {
            @Override
            public void run() {
                try {
                    android.graphics.Bitmap bmp = DarkCalendarBuilder.build(
                            getApplicationContext());
                    if (bmp != null) {
                        exportPng(bmp);
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "auto generate failed: " + t);
                }
            }
        });
    }

    @Override
    protected void onDestroy() {
        es.shutdown();
        super.onDestroy();
    }

    private void refresh() {
        if (info == null) return;
        info.setText(describe());
    }

    /**
     * 刷新模式按钮的文案。
     * 文案直接说明「当前是什么 / 点一下会变成什么」，避免老大点错。
     */
    private void updateModeButton(Button btnMode) {
        boolean noreboot = StateStore.isNorebootMode(this);
        btnMode.setText(noreboot
                ? "当前：免重启（点击切换为「重启」）\n"
                  + "免重启：每天定时更新，不重启设备。\n"
                  + "需 App 常驻；被系统清掉后靠闹钟恢复。"
                : "当前：重启（点击切换为「免重启」）\n"
                  + "重启：每天定时更新，改写系统资源后重启生效。\n"
                  + "最稳，App 不常驻也无所谓。");
    }

    /**
     * 刷新「息屏壁纸种类」按钮文案（2026-12-29 正式版 v1.0.0）。
     *
     * 文案要点：
     *   1. 当前是哪种；
     *   2. 点一下会变成哪种；
     *   3. 明确写「重启时生效」，免得老大以为点一下画面就变了。
     */
    private void updateWallpaperButton(Button btnWall) {
        if (btnWall == null) return;
        boolean photo = StateStore.isPhotoWallpaper(this);
        btnWall.setText(photo
                ? "当前：照片（点击切换为「日历」）\n"
                  + "重启时生效：下次重启后，息屏显示预先导入的照片。"
                : "当前：日历（点击切换为「照片」）\n"
                  + "重启时生效：下次重启后，息屏显示预先导入的照片。");
    }

    /**
     * 刷新「照片选择」按钮文案（2026-12-29 正式版 v1.0.0）。
     *
     * 照片模式下才显示「选下一张」；日历模式下提示照片目录在哪。
     */
    private void updatePhotoButton(Button btnPhoto) {
        if (btnPhoto == null) return;
        String[] names = WallpaperSource.listPhotos(getApplicationContext());
        if (!StateStore.isPhotoWallpaper(this)) {
            btnPhoto.setText("照片目录：" + WallpaperSource.PHOTO_DIR_NAME
                    + "/\n"
                    + "当前有 " + names.length + " 张照片（切换到照片模式后可选）");
            return;
        }
        if (names.length == 0) {
            btnPhoto.setText("未找到照片（将回落到日历壁纸）\n"
                    + "请把图片放到 /sdcard/" + WallpaperSource.PHOTO_DIR_NAME + "/");
            return;
        }
        int i = StateStore.photoIndex(getApplicationContext());
        if (i < 0 || i >= names.length) i = 0;
        btnPhoto.setText("当前照片：" + names[i]
                + "（点击切换下一张，共 " + names.length + " 张）");
    }

    /**
     * 把生成的息屏图导出到 /sdcard/mireader_standby_preview.png。
     *
     * 用途：真机核对画面（息屏帧无法用 screencap 抓到），
     * 也方便老大自己随时看当前渲染结果。
     */
    private void exportPng(android.graphics.Bitmap bmp) {
        try {
            java.io.FileOutputStream fo = new java.io.FileOutputStream(
                    "/sdcard/mireader_standby_preview.png");
            bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, fo);
            fo.close();
            Log.i(TAG, "preview written: /sdcard/mireader_standby_preview.png");
        } catch (Throwable t) {
            Log.w(TAG, "preview export failed: " + t);
        }
    }

    private String describe() {
        StringBuilder sb = new StringBuilder();
        boolean noreboot = StateStore.isNorebootMode(this);
        sb.append("显示模式：")
                .append(noreboot ? "免重启" : "重启（方案 A）")
                .append('\n');
        sb.append("壁纸种类：").append(WallpaperSource.typeLabel(this)).append('\n');
        sb.append("今天：").append(StateStore.today()).append('\n');
        try {
            java.util.Calendar c = java.util.Calendar.getInstance();
            LunarCalendar.Lunar l = LunarCalendar.fromSolar(
                    c.get(java.util.Calendar.YEAR),
                    c.get(java.util.Calendar.MONTH) + 1,
                    c.get(java.util.Calendar.DAY_OF_MONTH));
            sb.append("农历：").append(l.monthName()).append(l.dayName())
                    .append("　").append(l.ganZhi()).append("年（")
                    .append(l.animal()).append("年）\n");
        } catch (Throwable ignore) {
        }
        sb.append('\n');
        sb.append("── 免重启链 ──\n");
        sb.append("上次生成：").append(StateStore.standbyContentDay(this)).append('\n');
        sb.append("今日状态：").append(StateStore.isStandbyContentToday(this) ? "已生成 ✓" : "未生成").append('\n');
        sb.append('\n');
        sb.append("── 重启更新链（方案 A）──\n");
        sb.append("上次更新：").append(StateStore.lastUpdateDay(this)).append('\n');
        sb.append("今日状态：").append(StateStore.isUpdatedToday(this) ? "已更新 ✓" : "未更新").append('\n');
        sb.append("连续失败：").append(StateStore.failCount(this)).append(" 天")
                .append("（熔断阈值 ").append(StateStore.MAX_FAIL_DAYS).append(" 天）\n");
        sb.append("熔断状态：").append(StateStore.isFailCircuitOpen(this) ? "已熔断 ✗" : "正常 ✓").append('\n');
        sb.append("允许自动重试：").append(StateStore.shouldAutoRun(this) ? "是" : "否").append('\n');
        sb.append("每日自动更新时刻：")
                .append(String.format("%02d:%02d",
                        StateStore.updateHour(this), StateStore.updateMinute(this)))
                .append('\n');
        sb.append('\n');
        sb.append("更新时间：").append(new java.text.SimpleDateFormat(
                "yyyy-MM-dd HH:mm:ss").format(new java.util.Date())).append('\n');
        return sb.toString();
    }
}
