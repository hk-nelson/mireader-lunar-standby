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
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 状态面板（唯一的用户界面）。
 *
 * ★ 2026-12-29 正式版 v1.0.0：UI 重做为方案 B（暗底 + 分段控件 + 列表）。
 *   设计依据：ROM 真实息屏界面是暗底浅字的黑白极简风，设置页同源；
 *   e-ink 仅 16 级灰阶，选中值用浅灰底不用纯白（纯白会高亮 + 残影）。
 *
 * 显示：
 *  - 顶部：应用名 + 壁纸预览
 *  - 分段控件：壁纸种类（日历 / 照片）
 *  - 列表：当前照片、每日闹钟、显示模式
 *  - 底部：立即更新一次 / 立即重启
 */
public class StatusActivity extends Activity {

    private static final String TAG = "StatusAct";

    private TextView info;
    private ExecutorService es = Executors.newSingleThreadExecutor();

    // —— 方案 B 的引用，切换壁纸种类后要同步刷新 ——
    private TextView segCalendar;
    private TextView segPhoto;
    private TextView valPhoto;
    private TextView valAlarm;
    private TextView valMode;
    private TextView btnReboot;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);

        LinearLayout root = UiKit.page(this);

        // ============ 顶部：标题 + 预览 ============
        root.addView(UiKit.title(this, "熄屏壁纸"));

        addPreview(root);

        // ============ 分段控件：壁纸种类 ============
        LinearLayout seg = UiKit.segmented(this,
                new String[]{"日历", "照片"},
                StateStore.isPhotoWallpaper(this) ? 1 : 0);
        segCalendar = (TextView) seg.getChildAt(0);
        segPhoto = (TextView) seg.getChildAt(1);
        segCalendar.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setWallpaperType(StateStore.WALLPAPER_CALENDAR);
            }
        });
        segPhoto.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setWallpaperType(StateStore.WALLPAPER_PHOTO);
            }
        });
        LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        segLp.topMargin = UiKit.dp(this, 12);
        segLp.bottomMargin = UiKit.dp(this, 16);
        root.addView(seg, segLp);

        // ============ 设置列表 ============
        root.addView(UiKit.section(this, "设置"));

        LinearLayout card = UiKit.card(this);

        // —— 当前照片 ——
        LinearLayout rowPhoto = UiKit.item(this, "▣", "当前照片", null, "", false);
        valPhoto = (TextView) rowPhoto.getChildAt(2);
        rowPhoto.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickNextPhoto();
            }
        });
        card.addView(rowPhoto);
        card.addView(UiKit.divider(this));

        // —— ★ 每日闹钟 ——
        LinearLayout rowAlarm = UiKit.item(this, "◷", "每日闹钟",
                "到点自动更新息屏图", "", false);
        valAlarm = (TextView) rowAlarm.getChildAt(2);
        rowAlarm.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showTimePicker();
            }
        });
        card.addView(rowAlarm);
        card.addView(UiKit.divider(this));

        // —— 显示模式 ——
        LinearLayout rowMode = UiKit.item(this, "↻", "显示模式",
                "重启改写系统资源，最稳定", "", true);
        valMode = (TextView) rowMode.getChildAt(2);
        rowMode.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleDisplayMode();
            }
        });
        card.addView(rowMode);

        root.addView(card);

        // ============ 状态区（折叠在最后）============
        info = new TextView(this);
        info.setTextSize(12);
        info.setTextColor(UiKit.INK_3);
        info.setLineSpacing(0, 1.3f);
        info.setPadding(UiKit.dp(this, 2), UiKit.dp(this, 16), UiKit.dp(this, 2), 0);
        LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        root.addView(info, infoLp);

        // ============ 底部操作 ============
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);

        TextView btnUpdate = UiKit.primaryButton(this, "立即更新一次");
        btnUpdate.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runManualUpdate(btnUpdate);
            }
        });
        LinearLayout.LayoutParams upLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        actions.addView(btnUpdate, upLp);

        btnReboot = UiKit.ghostButton(this, "立即重启");
        btnReboot.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runRebootUpdate(btnReboot);
            }
        });
        LinearLayout.LayoutParams rbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rbLp.leftMargin = UiKit.dp(this, 10);
        actions.addView(btnReboot, rbLp);

        root.addView(actions);

        root.addView(UiKit.footnote(this,
                "切换壁纸种类后需重启生效。"));

        setContentView(root);
        refresh();
        autoGenerate();
    }

    /**
     * 顶部壁纸预览。
     *
     * 直接显示当前生成的息屏图（/sdcard/mireader_standby_preview.png），
     * 读不到就显示占位方块，不阻塞界面。
     */
    private void addPreview(LinearLayout root) {
        int size = UiKit.dp(this, 150);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackground(UiKit.round(0xFF111111, UiKit.dp(this, 8)));

        android.graphics.Bitmap bmp = loadPreviewBitmap();
        if (bmp != null) {
            android.widget.ImageView iv = new android.widget.ImageView(this);
            iv.setImageBitmap(bmp);
            iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
            box.addView(iv, new LinearLayout.LayoutParams(size, size));
        } else {
            TextView ph = new TextView(this);
            ph.setText("预览");
            ph.setTextSize(13);
            ph.setTextColor(UiKit.INK_3);
            ph.setGravity(Gravity.CENTER);
            box.addView(ph, new LinearLayout.LayoutParams(size, size));
        }

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = UiKit.dp(this, 10);
        root.addView(box, lp);
    }

    private android.graphics.Bitmap loadPreviewBitmap() {
        try {
            java.io.File f = new java.io.File("/sdcard/mireader_standby_preview.png");
            if (!f.exists()) return null;
            android.graphics.BitmapFactory.Options o =
                    new android.graphics.BitmapFactory.Options();
            o.inSampleSize = 4;   // 1404×1872 → 351×468，省内存
            return android.graphics.BitmapFactory.decodeFile(f.getPath(), o);
        } catch (Throwable t) {
            return null;
        }
    }

    // ================================================================
    // 交互
    // ================================================================

    /** 切换壁纸种类（日历 / 照片）。只在重启时生效，不触发更新。 */
    private void setWallpaperType(String type) {
        StateStore.setWallpaperType(getApplicationContext(), type);
        refresh();
    }

    /** 切换到下一张照片（循环）。 */
    private void pickNextPhoto() {
        String[] names = WallpaperSource.listPhotos(getApplicationContext());
        if (names.length == 0) {
            info.setText("没有找到照片。\n\n请把图片放到：\n"
                    + WallpaperSource.PHOTO_DIR_NAME + "/\n"
                    + "（外置存储根目录）\n\n" + describe());
            return;
        }
        int cur = StateStore.photoIndex(getApplicationContext());
        if (cur < 0 || cur >= names.length) cur = 0;
        int next = (cur + 1) % names.length;
        StateStore.setPhotoIndex(getApplicationContext(), next);
        refresh();
    }

    /** 每日闹钟时刻选择器。 */
    private void showTimePicker() {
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
                        refresh();
                    }
                },
                StateStore.updateHour(StatusActivity.this),
                StateStore.updateMinute(StatusActivity.this),
                true);
        dlg.show();
    }

    /** 在重启 / 免重启之间切换。 */
    private void toggleDisplayMode() {
        String cur = StateStore.displayMode(StatusActivity.this);
        String next = StateStore.MODE_REBOOT.equals(cur)
                ? StateStore.MODE_NOREBOOT
                : StateStore.MODE_REBOOT;
        StateStore.setDisplayMode(getApplicationContext(), next);
        // 两种模式都要排每日闹钟；免重启模式的闹钟终点是「生成 PNG + 重载」
        CalendarUpdater.applyScheduleForMode(getApplicationContext());
        if (StateStore.MODE_NOREBOOT.equals(next)) {
            CalendarUpdater.startStandbyService(getApplicationContext());
        } else {
            // 切回重启模式：停掉常驻服务，免得它遮住系统的息屏图
            CalendarUpdater.stopStandbyService(getApplicationContext());
        }
        refresh();
    }

    /** 手动生成一次息屏图（不重启）。 */
    private void runManualUpdate(final TextView btn) {
        btn.setEnabled(false);
        info.setText("正在生成…\n\n" + describe());
        es.submit(new Runnable() {
            @Override
            public void run() {
                boolean success;
                try {
                    android.graphics.Bitmap bmp = WallpaperSource.build(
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

    /** 手动触发重启更新链。 */
    private void runRebootUpdate(final TextView btn) {
        btn.setEnabled(false);
        info.setText("正在准备重启更新…\n\n" + describe());
        final Context appCtx = getApplicationContext();
        es.submit(new Runnable() {
            @Override
            public void run() {
                boolean ok;
                try {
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
                        btn.setEnabled(true);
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

    @Override
    protected void onResume() {
        super.onResume();
        // ★ 补排每日闹钟。
        //   闹钟在 App 进程被 force-stop / 被系统杀时会一并被取消，
        //   且不会自动恢复 —— 结果就是「昨天还在自动更新，今天不更新了」。
        //   这里在每次打开界面时幂等补排一次（同一个 PendingIntent，重复排只是覆盖）。
        try {
            CalendarUpdater.applyScheduleForMode(this);
        } catch (Throwable t) {
            Log.w(TAG, "补排每日闹钟失败", t);
        }
        refresh();
    }

    /**
     * 自动生成并导出预览图（供顶部预览 + 真机核对画面）。
     */
    private void autoGenerate() {
        es.submit(new Runnable() {
            @Override
            public void run() {
                try {
                    android.graphics.Bitmap bmp = WallpaperSource.build(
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
        updateValues();
        info.setText(describe());
    }

    /**
     * 同步各行的右侧当前值（方案 B 的核心：值显示在行内，不另起按钮）。
     */
    private void updateValues() {
        // 分段控件选中态
        boolean photo = StateStore.isPhotoWallpaper(this);
        if (segCalendar != null) {
            segCalendar.setTextColor(photo ? UiKit.INK_2 : UiKit.INK_1);
            segCalendar.setBackground(photo ? null : UiKit.round(UiKit.CHIP, UiKit.dp(this, 6)));
            segPhoto.setTextColor(photo ? UiKit.INK_1 : UiKit.INK_2);
            segPhoto.setBackground(photo ? UiKit.round(UiKit.CHIP, UiKit.dp(this, 6)) : null);
        }

        // 当前照片
        if (valPhoto != null) {
            String[] names = WallpaperSource.listPhotos(getApplicationContext());
            if (names.length == 0) {
                valPhoto.setText("无照片");
            } else {
                int i = StateStore.photoIndex(getApplicationContext());
                if (i < 0 || i >= names.length) i = 0;
                valPhoto.setText(names[i]);
            }
        }

        // 每日闹钟
        if (valAlarm != null) {
            valAlarm.setText(String.format("%02d:%02d",
                    StateStore.updateHour(this), StateStore.updateMinute(this)));
        }

        // 显示模式
        if (valMode != null) {
            valMode.setText(StateStore.isNorebootMode(this) ? "免重启" : "重启");
        }

        // 立即重启按钮的文案随模式变
        if (btnReboot != null) {
            btnReboot.setText(StateStore.isNorebootMode(getApplicationContext())
                    ? "立即更新" : "立即重启");
        }
    }

    /**
     * 把生成的息屏图导出到 /sdcard/mireader_standby_preview.png。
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
        sb.append("显示模式：").append(noreboot ? "免重启" : "重启").append('\n');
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
        sb.append("── 重启更新链 ──\n");
        sb.append("上次更新：").append(StateStore.lastUpdateDay(this)).append('\n');
        sb.append("今日状态：").append(StateStore.isUpdatedToday(this) ? "已更新 ✓" : "未更新").append('\n');
        sb.append("连续失败：").append(StateStore.failCount(this)).append(" 天")
                .append("（熔断阈值 ").append(StateStore.MAX_FAIL_DAYS).append(" 天）\n");
        sb.append("熔断状态：").append(StateStore.isFailCircuitOpen(this) ? "已熔断 ✗" : "正常 ✓").append('\n');
        sb.append("允许自动重试：").append(StateStore.shouldAutoRun(this) ? "是" : "否").append('\n');
        sb.append("每日闹钟：")
                .append(String.format("%02d:%02d",
                        StateStore.updateHour(this), StateStore.updateMinute(this)))
                .append('\n');
        sb.append('\n');
        sb.append("更新时间：").append(new java.text.SimpleDateFormat(
                "yyyy-MM-dd HH:mm:ss").format(new java.util.Date())).append('\n');
        return sb.toString();
    }
}
