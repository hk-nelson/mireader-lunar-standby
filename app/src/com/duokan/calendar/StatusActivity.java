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
 * ★ 2026-12-29 正式版 v1.0.0：UI 重做为方案 B（白底 + 分段控件 + 列表）。
 *   设计依据：Android 官方 Settings 规范（category 分区 + 细分隔线 +
 *   主文案/supporting text 分层 + 右侧当前值）；
 *   e-ink 仅 16 级灰阶，白底黑字是最省电也最清晰的形态，
 *   反相（黑底白字）只留给真正的主操作按钮。
 *
 * 显示：
 *  - 顶部：应用名 + 壁纸预览
 *  - 分段控件：壁纸种类（日历 / 照片）
 *  - 列表：当前壁纸、重启闹钟、启用模式
 *  - 底部：立即更新一次 / 立即重启
 */
public class StatusActivity extends Activity {

    private static final String TAG = "StatusAct";

    private TextView info;
    private ExecutorService es = Executors.newSingleThreadExecutor();

    /** 状态区是否展开（默认折叠，只显示一行摘要）。 */
    private boolean detailExpanded = false;

    // —— 方案 B 的引用，切换壁纸种类后要同步刷新 ——
    private TextView segCalendar;
    private TextView segPhoto;
    private TextView valPhoto;
    private TextView valAlarm;
    private TextView valMode;
    /** 「启用模式」行的副标题（随模式变：重启模式 / 免重启模式说明） */
    private TextView subMode;
    private TextView btnReboot;
    private TextView footnote;

    /** 预览容器 —— 展开状态详情时自动隐藏，把空间让给文字。 */
    private LinearLayout previewBox;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);

        // ★ 2026-12-29：清掉 ActionBar 标题。
        //   系统栏和页面大标题都是「熄屏壁纸」，
        //   白底浅色 ActionBar 上重复两遍同一个名字，浪费一屏高度，
        //   在 e-ink 上尤其金贵（每行都占像素）。
        //   做法：ActionBar 留空（只留返回箭头），
        //   页面内的大标题作为唯一标题 —— 这是 Android 大屏的通行做法。
        //
        //   注意：本 Activity 继承 android.app.Activity（没有 appcompat 依赖），
        //   所以只能用 framework 的 getActionBar()，不能用 getSupportActionBar()。
        android.app.ActionBar ab = getActionBar();
        if (ab != null) {
            ab.setTitle("");
        }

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

        // —— 当前壁纸 ——
        // ★ 2026-12-29：日历模式下这一行只作状态展示（值固定「日历」），
        //   点它去选照片没有意义，所以日历模式下不响应点击、图标置灰。
        LinearLayout rowPhoto = UiKit.item(this, "▣", "当前壁纸", null, "", false);
        valPhoto = (TextView) rowPhoto.getChildAt(2);
        rowPhoto.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // 只有照片模式才切换照片
                if (!StateStore.isPhotoWallpaper(StatusActivity.this)) {
                    return;
                }
                pickNextPhoto();
            }
        });
        card.addView(rowPhoto);
        card.addView(UiKit.divider(this));

        // —— ★ 重启闹钟 ——
        // ★ 2026-12-29：标题由「每日闹钟」改为「重启闹钟」——
        //   只有重启模式才排这个闹钟，名字说清楚它属于哪条链。
        final LinearLayout rowAlarm = UiKit.item(this, "◷", "重启闹钟",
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

        // —— 启用模式 ——
        // ★ 2026-12-29：原「显示模式」改名为「启用模式」——
        //   「显示模式」跟上面的「壁纸种类」都叫"模式"，容易混。
        //   这里说的是"用哪条链来生效"，不是"显示什么"。
        LinearLayout rowMode = UiKit.item(this, "↻", "启用模式",
                "重启模式 · 改写系统资源后重启", "", true);
        valMode = (TextView) rowMode.getChildAt(2);
        subMode = (TextView) ((LinearLayout) rowMode.getChildAt(1)).getChildAt(1);
        rowMode.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleDisplayMode();
            }
        });
        card.addView(rowMode);

        root.addView(card);

        // ============ 状态区（默认折叠，点开看详情）============
        // ★ 2026-12-29：原先 20 行状态全文直接铺开，占掉 323dp（整屏 1/3），
        //   是「不简洁」的根源之一。改成默认只显示一行摘要，
        //   点一下展开完整详情（再点收起）。
        // ★ 展开时预览自动隐藏（见 updateValues），避免两个 weight=1 抢空间。
        android.widget.ScrollView infoScroll = new android.widget.ScrollView(this);
        infoScroll.setFillViewport(true);
        infoScroll.setVerticalScrollBarEnabled(false);

        info = new TextView(this);
        info.setTextSize(12);
        info.setTextColor(UiKit.INK_3);
        info.setLineSpacing(0, 1.3f);
        info.setPadding(UiKit.dp(this, 2), UiKit.dp(this, 14), UiKit.dp(this, 2), 0);
        info.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                detailExpanded = !detailExpanded;
                refresh();
            }
        });
        infoScroll.addView(info);
        // 高度 WRAP_CONTENT：状态区只占它自己需要的高度，
        // 剩余空间全部给预览（weight=1）。
        LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        infoLp.bottomMargin = UiKit.dp(this, 8);
        root.addView(infoScroll, infoLp);

        // ============ 底部操作 ============
        // ★ 2026-12-29：两个按钮的职责原来只体现在「按钮名」上，
        //   用户搞不清区别。现在：
        //     「生成预览」 = 只出图 + 写预览文件，不碰系统、不重启
        //     「立即重启」 = 出图 + 改写 framework-res + 真重启（画面才生效）
        //   按钮名改成动作导向，脚注说明两者的因果关系。
        //
        // ★ 2026-12-29 白底优化：调整主次层级。
        //   原来「生成预览」是主按钮（黑底），「立即重启」是次按钮（描边）——
        //   但真正让用户达成目标的是「立即重启」（只有它能让息屏画面生效），
        //   「生成预览」只是个查看手段。主次颠倒会让用户误点。
        //   现在：立即重启 = 主按钮（黑底白字），生成预览 = 次按钮（浅灰底黑字）。
        //   按钮顺序也跟着调：主操作在右，符合 Android 惯例。
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);

        TextView btnUpdate = UiKit.ghostButton(this, "生成预览");
        btnUpdate.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runManualUpdate(btnUpdate);
            }
        });
        LinearLayout.LayoutParams upLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        actions.addView(btnUpdate, upLp);

        btnReboot = UiKit.primaryButton(this, "立即重启");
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

        // 脚注随显示模式变化（重启 / 免重启两条链的语义不同）
        footnote = UiKit.footnote(this, "");
        root.addView(footnote);

        setContentView(root);
        refresh();
        autoGenerate();
    }

    /**
     * 顶部壁纸预览。
     *
     * 直接显示当前生成的息屏图（/sdcard/mireader_standby_preview.png），
     * 读不到就显示占位方块，不阻塞界面。
     *
     * ★ 2026-12-29：预览从 150dp 固定高改为 weight=1 自适应，
     *   且容器宽度收窄到 280dp 居中 —— 息屏壁纸是竖版（1404×1872），
     *   容器铺满整行时 FIT_CENTER 会让两侧留出大片黑边，视觉重心不稳。
     *   收窄后画面比例接近壁纸本身。
     */
    private void addPreview(LinearLayout root) {
        // ★ 2026-12-29 修 BUG：预览区从来没显示过（实机发现）。
        //   原因：holder 是**水平** LinearLayout，
        //   而 box 的 LayoutParams 是 (宽=280dp, 高=0, weight=1) ——
        //   在水平容器里 weight 分配的是**宽度**，高度 0 就成了 0 高度，
        //   结果 box 根本没被画出来（uiautomator dump 里 holder 下无任何子节点，
        //   像素全白，深色底也没有）。
        //   修法：holder 改成**竖直**容器，
        //   这样 weight=1 才是「占满剩余高度」，宽度固定 280dp。
        LinearLayout holder = new LinearLayout(this);
        holder.setOrientation(LinearLayout.VERTICAL);
        holder.setGravity(Gravity.CENTER_HORIZONTAL);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackground(UiKit.round(UiKit.PREVIEW_BOX, UiKit.dp(this, 8)));

        android.graphics.Bitmap bmp = loadPreviewBitmap();
        android.widget.ImageView iv = new android.widget.ImageView(this);
        iv.setImageBitmap(bmp);
        iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        if (bmp == null) {
            iv.setImageDrawable(null);
            iv.setBackgroundColor(UiKit.PREVIEW_BOX);
        }
        box.addView(iv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT));

        previewBox = box;

        // 宽 280dp（接近壁纸 3:4 比例），高 weight=1 吃满剩余空间
        LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(
                UiKit.dp(this, 280), 0, 1f);
        holder.addView(box, boxLp);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        lp.topMargin = UiKit.dp(this, 10);
        lp.bottomMargin = UiKit.dp(this, 12);
        root.addView(holder, lp);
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
        // ★ 2026-12-29：切换壁纸种类后立刻重新出预览图。
        //   否则标题写「照片」、预览框还是旧的日历图 —— 图文不符。
        //   autoGenerate() 只写 /sdcard 的预览文件，
        //   不碰系统资源、不重启，安全。
        autoGenerate();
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
        // ★ 2026-12-29：换照片后立刻重新出预览图，
        //   否则「当前壁纸」显示照片B、预览框还是照片A。
        autoGenerate();
    }

    /** 重启闹钟时刻选择器。 */
    private void showTimePicker() {
        android.app.TimePickerDialog dlg = new android.app.TimePickerDialog(
                StatusActivity.this,
                new android.app.TimePickerDialog.OnTimeSetListener() {
                    @Override
                    public void onTimeSet(android.widget.TimePicker view,
                                          int hourOfDay, int minute) {
                        StateStore.setUpdateTime(
                                getApplicationContext(), hourOfDay, minute);
                        // ★ 2026-12-29：这里原来还有一次
                        //   CalendarUpdater.scheduleDaily(...)。
                        //   setUpdateTime() 内部已经排过闹钟了，
                        //   重复排一次没有意义（而且无参版会重读
                        //   StateStore，多一次读盘）。已去掉。
                        refresh();
                    }
                },
                StateStore.updateHour(StatusActivity.this),
                StateStore.updateMinute(StatusActivity.this),
                true);
        dlg.show();
    }

    /**
     * 在【重启模式】/【免重启模式】之间切换。
     *
     * ★ 2026-12-29 路线决策：免重启模式改走路线丙
     *   （LSPosed hook 系统原生 LunarCalendarView），
     *   不再有常驻悬浮层要启停 —— 切模式不需要启停任何服务。
     */
    private void toggleDisplayMode() {
        String cur = StateStore.displayMode(StatusActivity.this);
        String next = StateStore.MODE_REBOOT.equals(cur)
                ? StateStore.MODE_NOREBOOT
                : StateStore.MODE_REBOOT;
        StateStore.setDisplayMode(getApplicationContext(), next);
        // ★ 2026-12-29 路线决策修正：只有重启模式才排每日闹钟。
        //   切到免重启模式时 applyScheduleForMode 会【取消】已排的闹钟；
        //   切回重启模式则重新排上。
        CalendarUpdater.applyScheduleForMode(getApplicationContext());
        refresh();
    }

    /**
     * 手动生成一次息屏图（只出预览，不重启、不改系统）。
     *
     * ★ 2026-12-29 修 BUG：原先这里调了 StateStore.markStandbyContentDay()，
     *   而 standby_content_day 是【免重启链】的记账
     *   （NorebootUpdater / StandbyCalendarService 用它判断「今天图是否已生成」）。
     *   手动生成只写 /sdcard/mireader_standby_preview.png 这张预览图，
     *   根本没有写真正的息屏文件，凭什么标记免重启链「今天已生成」？
     *
     *   实际后果（用户可复现）：
     *     重启模式 → 点「生成预览」→ 切到免重启模式
     *     → 免重启链认为今天已生成 → 直接 skip → 息屏图当天不更新
     *
     *   正确做法：手动生成只写预览文件，不动任何链的记账。
     *   真正的记账由各自链自己负责：
     *     免重启链 → NorebootUpdater.markStandbyContentDay
     *     重启链   → CalendarUpdater.doRun 的 preReboot 回调 markUpdatedToday
     */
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
                        // ★ 只写预览文件，不 markStandbyContentDay（见上方注释）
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
                        // ★ 预览框重新加载新图（否则用户看到的是旧图）
                        reloadPreview();
                        info.setText("生成结果：" + (result ? "成功" : "失败")
                                + "\n\n" + describe());
                    }
                });
            }
        });
    }

    /** 手动触发更新链（按启用模式分流）。 */
    private void runRebootUpdate(final TextView btn) {
        // ★ 2026-12-29 修 BUG：文案随模式变。
        //   免重启模式下按钮是「立即更新」，提示语却写「正在准备重启更新…」——
        //   用户看到会以为设备要重启，而免重启模式的定义就是【不重启】。
        final boolean nr = StateStore.isNorebootMode(getApplicationContext());
        btn.setEnabled(false);
        info.setText((nr ? "正在写入运行时目录…" : "正在准备重启更新…")
                + "\n\n" + describe());
        final Context appCtx = getApplicationContext();
        es.submit(new Runnable() {
            @Override
            public void run() {
                boolean ok;
                try {
                    ok = StateStore.isNorebootMode(getApplicationContext())
                            ? RouteCUpdater.run(getApplicationContext(), true)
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
                        boolean nr2 = StateStore.isNorebootMode(getApplicationContext());
                        info.setText((nr2 ? "免重启更新：" : "重启更新：")
                                + (result ? (nr2 ? "已完成" : "已触发（设备即将重启）")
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
     * 重新加载顶部预览图。
     *
     * ★ 2026-12-29 修 BUG：原先预览只在 onCreate 的 addPreview() 里加载一次，
     *   之后 autoGenerate() / runManualUpdate() 虽然把新图写进了
     *   /sdcard/mireader_standby_preview.png，但没人去重新 decode 给 ImageView。
     *   表现：点「生成预览」后图确实生成了，预览框却还是旧图 —— 必现。
     */
    private void reloadPreview() {
        if (previewBox == null) return;
        android.graphics.Bitmap bmp = loadPreviewBitmap();
        android.widget.ImageView iv = (android.widget.ImageView) previewBox.getChildAt(0);
        if (iv == null) return;
        iv.setImageBitmap(bmp);
        if (bmp == null) {
            iv.setImageDrawable(null);
            iv.setBackgroundColor(UiKit.PREVIEW_BOX);
        }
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
                        // ★ 生成完让预览框重新加载（见 reloadPreview 注释）
                        new Handler(Looper.getMainLooper()).post(new Runnable() {
                            @Override
                            public void run() {
                                reloadPreview();
                            }
                        });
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
        // ★ 展开状态详情时隐藏预览 —— 否则预览（weight=1）和状态区会同时
        //   抢剩余空间，20 行状态文字会把「立即重启」按钮顶出屏幕。
        if (previewBox != null) {
            previewBox.setVisibility(detailExpanded ? View.GONE : View.VISIBLE);
        }

        // 分段控件选中态
        // ★ 2026-12-29 白底优化：改用 UiKit.applySegmentState，
        //   与首次构建走同一套规则（选中=白底+描边，未选中=透明），
        //   避免两处规则不一致导致刷新后样式漂移。
        boolean photo = StateStore.isPhotoWallpaper(this);
        if (segCalendar != null && segPhoto != null) {
            UiKit.applySegmentState(this,
                    new android.widget.TextView[]{segCalendar, segPhoto},
                    photo ? 1 : 0);
        }

        // 当前壁纸
        // ★ 2026-12-29：文案从「当前照片」改成「当前壁纸」——
        //   日历模式下这一行显示的是「日历」而不是照片名，
        //   原来显示照片名会跟标题对不上。
        if (valPhoto != null) {
            if (photo) {
                String[] names = WallpaperSource.listPhotos(getApplicationContext());
                if (names.length == 0) {
                    valPhoto.setText("无照片");
                } else {
                    int i = StateStore.photoIndex(getApplicationContext());
                    if (i < 0 || i >= names.length) i = 0;
                    valPhoto.setText(names[i]);
                }
            } else {
                valPhoto.setText("日历");
            }
        }

        // 重启闹钟
        if (valAlarm != null) {
            valAlarm.setText(String.format("%02d:%02d",
                    StateStore.updateHour(this), StateStore.updateMinute(this)));
        }

        // 启用模式
        // ★ 2026-12-29：值改成完整模式名（原来只写「重启」/「免重启」），
        //   跟标题「启用模式」对齐。
        boolean noreboot = StateStore.isNorebootMode(this);
        if (valMode != null) {
            valMode.setText(noreboot ? "免重启模式" : "重启模式");
        }
        // 副标题随模式变 —— 说清这条链到底怎么生效
        if (subMode != null) {
            subMode.setText(noreboot
                    ? "免重启模式 · 写入运行时目录，不重启"
                    : "重启模式 · 改写系统资源后重启");
        }

        // 立即重启按钮的文案随模式变
        if (btnReboot != null) {
            btnReboot.setText(noreboot ? "立即更新" : "立即重启");
        }

        // 脚注：说清两个按钮在当前模式下各干什么
        if (footnote != null) {
            if (noreboot) {
                footnote.setText("「生成预览」只出图不改系统；「立即更新」写入运行时目录，息屏即生效，无需重启。");
            } else {
                footnote.setText("「生成预览」只出图不改系统；「立即重启」改写系统资源并重启，息屏画面才生效。");
            }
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

        // ★ 默认只显示一行摘要；点状态区才展开完整详情。
        if (!detailExpanded) {
            sb.append("今天：").append(StateStore.today());
            try {
                java.util.Calendar c = java.util.Calendar.getInstance();
                LunarCalendar.Lunar l = LunarCalendar.fromSolar(
                        c.get(java.util.Calendar.YEAR),
                        c.get(java.util.Calendar.MONTH) + 1,
                        c.get(java.util.Calendar.DAY_OF_MONTH));
                sb.append("　").append(l.monthName()).append(l.dayName());
            } catch (Throwable ignore) {
            }
            sb.append("　·　");
            sb.append(StateStore.isUpdatedToday(this) ? "已更新 ✓" : "未更新");
            sb.append("　·　点此看详情");
            return sb.toString();
        }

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
        sb.append("重启闹钟：")
                .append(String.format("%02d:%02d",
                        StateStore.updateHour(this), StateStore.updateMinute(this)))
                .append('\n');
        sb.append('\n');
        sb.append("更新时间：").append(new java.text.SimpleDateFormat(
                "yyyy-MM-dd HH:mm:ss").format(new java.util.Date())).append('\n');
        return sb.toString();
    }
}
