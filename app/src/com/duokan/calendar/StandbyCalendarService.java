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
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;

import java.lang.reflect.Field;

/**
 * 熄屏壁纸常驻服务 —— 「免重启自动更新」正式实现。
 *
 * 一、原理
 * =========
 * 小米多看（Android 8.1 / API 27）的息屏画面是系统创建的悬浮窗：
 *   PowerManagerService.showSuspendLogo()
 *     → showCustomWallPaper() 返回 0（厂商自己留的洞）
 *     → setCalendarView(index, mode)
 *     → new LunarCalendarView(ctx, blackText, resId, charging)
 *     → WindowManager.LayoutParams(type = 2006, title = "SuspendLogo")
 *
 * WindowManagerService 对 title=="SuspendLogo" && type==2006 的窗口有特殊处理，
 * 会 assignWindowLayers 到固定的息屏层级。
 *
 * 实测层级（Android 8.1 真机）：
 *   系统 SuspendLogo   type=2006  baseLayer=221000
 *   本服务 SuspendLogo type=2010  baseLayer=261000   ← 更高
 *
 * 所以本服务建一个 type=2010 + title="SuspendLogo" 的整屏悬浮层，
 * 内容提前备好，熄屏合成时自然盖在系统息屏图之上。
 *
 * 二、时序
 * =========
 *   1) 常驻 SCREEN_BRIGHT_WAKE_LOCK → 按电源键时系统无法立即熄屏
 *   2) PowerManager.isInteractive() 变 false（实测按键后 +33ms）
 *      比系统 showSuspendLogo（+377ms）早约 340ms
 *   3) 生成当天图 → 悬浮层切为可见 → 释放 WakeLock
 *   4) 系统随后创建自己的 SuspendLogo 并合成
 *      e-ink flush 时我们的层 z=261000 在系统 z=221000 之上
 *
 * 三、遮挡控制
 * =========
 *   平时悬浮层 GONE —— 不参与合成（mHasSurface=false），零开销零遮挡
 *   熄屏前切 VISIBLE
 *   唤醒（ACTION_SCREEN_ON）立刻切回 GONE
 *
 * 四、需求对照
 * =========
 *   A1 完全不重启        ✅ 无 reboot、无 recovery、不改 /system
 *   B2 先更新再熄屏      ✅ WakeLock 阻塞 + 高 layer 提前合成
 *   C  按自然日比较      ✅ StateStore.last_update_day
 *   D  允许短暂停顿      ✅ 实测约 200ms
 */
public class StandbyCalendarService extends Service {

    private static final String TAG = "StandbyCalendar";
    private static final String WAKE_LOCK_TAG = "calendar:standby-holdoff";

    /**
     * 「停用」信号：切回重启模式时发，让服务主动撤掉悬浮层。
     *
     * 2026-12-27 新增。之前只调 stopService()，但 AMS 可能因为
     * 还有绑定关系而不销毁服务，窗口继续 isOnScreen=true，
     * 会盖住方案 A 的图。
     */
    public static final String ACTION_DISABLE =
            "com.duokan.calendar.action.DISABLE_STANDBY";

    /** 轮询间隔（ms）。isInteractive 是轻量 binder 调用，30ms 足够且不耗电。 */
    private static final long POLL_INTERVAL = 30;

    /**
     * WakeLock 最长持有时间（ms）。
     *
     * WakeLock 会阻止屏幕自动熄灭。如果一直持有，用户不按电源键时
     * 屏幕就再也不会自动暗了 —— 这是不可接受的副作用。
     *
     * 处理：超时后自动释放 WakeLock，系统恢复正常自动熄屏。
     * 若用户在此期间按了电源键，走完整更新流程（提前释放，不受影响）。
     */
    private static final long HOLD_MAX_MS = 30000;

    private final Handler h = new Handler(Looper.getMainLooper());

    private PowerManager pm;
    private WindowManager wm;
    private PowerManager.WakeLock holdLock;

    private FrameLayout overlay;
    private ImageView image;
    /** 承载系统原生日期层的 View（背景可运行期替换） */
    private LunarStandbyView lcvHolder;

    /** 悬浮层当前是否可见 */
    private boolean overlayVisible = false;
    /** 本轮熄屏流程是否已经处理过 */
    private boolean preparing = false;
    /** 屏幕当前是否熄灭 */
    private boolean screenOff = false;
    /** 服务启动时的屏幕状态基线，避免启动瞬间误判为「用户按了电源键」 */
    private boolean baselineInteractive = true;
    /** 是否已经历过一次完整的「熄屏→唤醒」循环 */
    private boolean sawSleep = false;
    /** 今日内容是否已预生成完毕 */
    private boolean primed = false;

    private long t0;
    /** WakeLock 持有起始时间 */
    private long holdSince = 0;

    /**
     * 前台服务通知 ID。
     *
     * ★ 为什么必须 startForeground（2026-12-27 实测）：
     *   本服务在「开机时由 BootReceiver 拉起」的场景下，
     *   AMS 会把 com.duokan.calendar 进程判为 cached=true / empty=true
     *   （广播执行完进程空闲可回收），此时 AMS 拒绝为它创建 Service，
     *   表现为 `am startservice` 报 "Error: Not found; no service started"，
     *   且 Service.onCreate 从不执行。
     *   实测：先把进程拉到前台（am start Activity）后，立刻启动 Service 就正常。
     *   → 说明组件没坏，是进程太冷被 AMS 跳过。
     *
     *   解法：onCreate 里立刻 startForeground，把进程优先级提上去，
     *        既能避免被回收，也能让 Service 稳定常驻。
     */
    private static final int NOTIFICATION_ID = 0x0CA1;
    /** Android 8.0+ 前台服务通知渠道 ID */
    private static final String CHANNEL_ID = "calendar_standby";

    private void goForeground() {
        try {
            NotificationManager nm =
                    (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;

            // ★ Android 8.0+ 前台服务通知必须挂在 NotificationChannel 上，
            //   否则 startForeground 直接抛
            //   "Bad notification for startForeground: invalid channel for service
            //    notification: Notification(channel=null ...)"
            //   → 服务崩溃 → 进程被杀 → 后续广播报 "process is bad"。
            NotificationChannel channel = null;
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                channel = new NotificationChannel(
                        CHANNEL_ID, "熄屏壁纸常驻", NotificationManager.IMPORTANCE_MIN);
                channel.setDescription("熄屏壁纸常驻服务运行状态");
                channel.setShowBadge(false);
                nm.createNotificationChannel(channel);
            }

            Notification.Builder b;
            if (channel != null) {
                b = new Notification.Builder(this, CHANNEL_ID);
            } else {
                b = new Notification.Builder(this);
            }
            b.setContentTitle("息屏日历");
            b.setContentText("常驻服务运行中");
            b.setSmallIcon(android.R.drawable.ic_menu_my_calendar);
            b.setOngoing(true);
            if (channel != null) {
                b.setPriority(Notification.PRIORITY_MIN);
            }
            Notification n = b.build();
            nm.notify(NOTIFICATION_ID, n);
            startForeground(NOTIFICATION_ID, n);
            log("已切换为前台服务（防止进程被回收）");
        } catch (Throwable t) {
            // 前台化失败不影响主功能（悬浮层仍可用），只记录
            log("前台化失败（不影响悬浮层功能）: " + t);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        t0 = SystemClock.uptimeMillis();
        pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        log("Service 启动");

        // ★ 第一时间前台化，避免进程被 AMS 判为 cached 后拒绝创建 Service
        goForeground();

        // 记录启动瞬间的屏幕状态作为基线。
        // 若服务是在熄屏状态下被拉起的，isInteractive() 立即为 false，
        // 不能把它误判成「用户刚按了电源键」。
        try {
            baselineInteractive = pm.isInteractive();
            screenOff = !baselineInteractive;
            log("屏幕基线 interactive=" + baselineInteractive);
        } catch (Throwable t) {
            log("读取屏幕状态失败: " + t);
        }

        buildOverlay();
        acquireHoldLock();
        registerScreenReceivers();
        h.postDelayed(poll, POLL_INTERVAL);

        // 预生成今天的图：让熄屏时的切换只花 1ms，不依赖 WakeLock 阻塞时长
        new Thread(new Runnable() {
            @Override
            public void run() {
                primeContent();
            }
        }).start();
    }

    /**
     * 预生成今日内容。
     *
     * 生成 1404×1872 位图约需 200ms。若等到熄屏时再生成，
     * 需要 WakeLock 阻塞住系统；预生成则把这一步挪到空闲时刻，
     * 熄屏时只需切可见性（实测 1ms）。
     */
    /**
     * 预生成 + 加载今日内容。
     *
     * ★ 2026-12-27 修正：reload 信号路径不应该重新生成图。
     *   NorebootUpdater 已经把新图写到 standby_bg.png 并发出 reload，
     *   服务如果再生成一遍，会用「当天」的图覆盖掉刚写好的新图，
     *   导致「App 换图 → 息屏显示跟着变」这条链失效。
     *   所以这里拆成两步：
     *     primeContent() = 生成（可能覆盖）+ 加载
     *     loadContent()  = 只加载已有文件
     */
    private void primeContent() {
        try {
            // ★ 总是重建 Bitmap：
            //   SharedPreferences 里的「今日已生成」标记只说明当天生成过，
            //   但 Bitmap 是内存态 —— 进程重启后就没了，背景会退回系统默认 photo5。
            final java.io.File png = buildPngFile();
            if (!png.exists()) {
                log("PNG 生成失败");
                return;
            }
            if (!StateStore.isStandbyContentToday(this)) {
                StateStore.markStandbyContentDay(this);
            }
            log("今日内容已生成 " + png.getAbsolutePath()
                    + " " + png.length() + " bytes");
            loadContent(png.getAbsolutePath());
            primed = true;
        } catch (Throwable t) {
            log("预生成失败: " + t);
        }
    }

    /**
     * 只加载已有的 PNG 文件（不重新生成）。
     *
     * 用于 reload 信号：图已经由 NorebootUpdater 写好了，
     * 这里只负责把它解码并贴到 View 上。
     */
    private void loadContent(final String path) {
        h.post(new Runnable() {
            @Override
            public void run() {
                // ★ A/B 实验开关：不替换背景，用系统 photo5 资源原样显示，
                //   用于隔离「drawable 差异」与「窗口/合成层差异」。
                if (StateStore.isAbNoBg(StandbyCalendarService.this)) {
                    Log.i(TAG, "AB 模式：保留系统 photo5 背景");
                    return;
                }
                // ★ 走 decodeFile 路径，与系统渲染 framework 资源一致。
                //   实测：Canvas 直画的 Bitmap 少一半中间灰，e-ink 上偏淡。
                if (StateStore.isSystemDecodePath(StandbyCalendarService.this)) {
                    // ★ 复现系统的完整链：decodeResource 的 1.25×密度放大
                    //   → ImageView FIT_XY 缩回 → 与重启链像素级同源。
                    setBackgroundFromFileSystemPath(path);
                } else {
                    setBackgroundFromFile(path);
                }
            }
        });
    }

    /** 生成当天的日历 PNG 文件（供 decodeFile 加载） */
    private java.io.File buildPngFile() throws Exception {
        Bitmap bmp = DarkCalendarBuilder.build(this);
        java.io.File dir = getExternalFilesDir(null);
        if (dir == null) dir = getFilesDir();
        if (!dir.exists()) dir.mkdirs();
        java.io.File f = new java.io.File(dir, "standby_bg.png");
        java.io.FileOutputStream fos = new java.io.FileOutputStream(f);
        bmp.compress(Bitmap.CompressFormat.PNG, 100, fos);
        fos.close();
        return f;
    }

    /** 把运行期生成的日历图设为息屏背景（日期层由系统画） */
    private void setBackground(Bitmap bmp) {
        if (lcvHolder != null) {
            lcvHolder.setBackground(bmp);
        } else if (image != null) {
            image.setImageBitmap(bmp);
        }
    }

    /** 同上，但走 PNG 文件解码路径（与系统渲染 framework 资源一致） */
    private void setBackgroundFromFile(String path) {
        if (lcvHolder != null) {
            lcvHolder.setBackgroundFromFile(path);
        }
    }

    /** 同上，但复现系统完整的「密度放大 → FIT_XY 缩回」链 */
    private void setBackgroundFromFileSystemPath(String path) {
        if (lcvHolder != null) {
            lcvHolder.setBackgroundFromFileSystemPath(path);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // ★ 2026-12-27：收到「停用」信号时【立刻撤掉悬浮层】。
        //
        //   场景：从免重启模式切回重启模式。
        //   此时方案 A 的图由系统自己画，我们的悬浮层必须让位，
        //   否则它会盖住系统的方案 A 图。
        //
        //   为什么不只靠 stopService()：
        //   stopService 只是请求 AMS 销毁服务，AMS 可能因为还有绑定关系
        //   而不立刻销毁（开机激活器 bindService 造成的），
        //   于是窗口继续 isOnScreen=true。
        //   所以这里显式撤窗口，不等 onDestroy。
        if (intent != null
                && ACTION_DISABLE.equals(intent.getAction())) {
            log("收到停用信号 → 撤掉悬浮层");
            setOverlayVisible(false);
            try {
                if (overlay != null) {
                    wm.removeViewImmediate(overlay);
                    overlay = null;
                    lcvHolder = null;
                    log("悬浮层窗口已移除");
                }
            } catch (Throwable t) {
                log("移除悬浮层失败: " + t);
            }
            try {
                stopForeground(true);
            } catch (Throwable ignored) {
            }
            try {
                stopSelf();
            } catch (Throwable ignored) {
            }
            return START_NOT_STICKY;
        }

        // ★ 2026-12-27：收到重载信号时【只重新加载】，不重新生成。
        //   图已经由 NorebootUpdater 写进 standby_bg.png 了，
        //   这里再生成一遍会用「当天」的图把它覆盖掉，
        //   免重启链的换图能力就没了。
        if (intent != null
                && NorebootUpdater.ACTION_RELOAD.equals(intent.getAction())) {
            log("收到重载信号");
            primed = false;
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        java.io.File dir = getExternalFilesDir(null);
                        if (dir == null) dir = getFilesDir();
                        java.io.File png = new java.io.File(dir, NorebootUpdater.FILE_NAME);
                        if (!png.exists()) {
                            log("重载失败：文件不存在 " + png.getAbsolutePath());
                            return;
                        }
                        log("重载已有图 " + png.getAbsolutePath()
                                + " " + png.length() + " bytes");
                        loadContent(png.getAbsolutePath());
                        primed = true;
                    } catch (Throwable t) {
                        log("重载失败: " + t);
                    }
                }
            }).start();
        }
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void log(String s) {
        Log.i(TAG, s + "  [+" + (SystemClock.uptimeMillis() - t0) + "ms]");
    }

    // ------------------------------------------------------------------
    // 悬浮层
    // ------------------------------------------------------------------

    private void buildOverlay() {
        try {
            // ★ 窗口 flags 必须与系统 SuspendLogo 窗口一致（实测 0x1010518）：
            //   FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCHABLE | FLAG_LAYOUT_NO_LIMITS
            //   **不要加 FLAG_HARDWARE_ACCELERATED**
            //
            //   原因（2026-12-27 实测，同一张源图）：
            //     系统渲染（软件路径）  中间灰(32-64) 像素 = 41730
            //     我们的渲染（GPU 路径）中间灰(32-64) 像素 = 20302
            //   GPU 纹理上传路径少了色彩空间转换，笔画边缘的中间灰被压掉，
            //   农历小字和日期格子在 e-ink 上就"淡"得几乎看不见。
            int overlayType = StateStore.getOverlayType(StandbyCalendarService.this);
            // ★ flags 必须逐位等于系统 SuspendLogo 窗口（实测 fl=#1010518）
            //
            //   系统位分解：
            //     0x1000000  厂商位（FLAG_LAYOUT_IS_SCREEN? 厂商自定义）
            //     0x0010000  FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS
            //     0x0000400  FLAG_FULLSCREEN
            //     0x0000100  FLAG_LAYOUT_IN_SCREEN
            //     0x0000018  FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCHABLE
            //   注意：系统**没有** FLAG_LAYOUT_NO_LIMITS(0x200)，
            //   也**没有** 0x80000000(FLAG_LAYOUT_IN_SCREEN 的另一枚)。
            //   之前用常量拼装会多出 0x80000000 且漏掉 0x10000，
            //   导致息屏时的窗口合成路径与系统不同。
            int flags = 0x1010518;
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    overlayType,
                    flags,
                    PixelFormat.RGBX_8888);
            lp.dimAmount = 0f;
            lp.systemUiVisibility = 0x706;
            int rm = StateStore.getRefreshMode(StandbyCalendarService.this);
            if (!setRefreshMode(lp, rm)) {
                Log.w(TAG, "设置 refreshMode 失败");
            }
            Log.i(TAG, "悬浮层 window type = " + overlayType + " refreshMode = " + rm);

            // title 必须是 "SuspendLogo"，WMS 才会走系统息屏那条特殊路径
            String title = StateStore.getOverlayTitle(StandbyCalendarService.this);
            setWindowTitle(lp, title);
            Log.i(TAG, "悬浮层 title = " + title);

            // ★ 内容改用系统原生 LunarCalendarView（2026-12-27）：
            //   背景 = 我们运行期生成的图
            //   日期层 = 系统 TextView 绘制（字体/灰度/位置与重启方案同源）
            //   旧实现只放一张 ImageView，导致：
            //     · 整体半透明透出原厂底图
            //     · 左上角系统日期被盖掉
            LunarStandbyView lsv = new LunarStandbyView(this, null, true);
            View lcvRoot = lsv.getRoot();

            FrameLayout fr = new FrameLayout(this);

            // ★ 测试色：整层刷纯色，用来验证「我们的层是否真的参与显示」
            //
            // ★★ 2026-12-27 重要更正：
            //   之前的实现是 fr.addView(lcvRoot) 之后再 fr.setBackgroundColor(tc)。
            //   背景画在子 View 之下，而 lcvRoot 是满屏的，
            //   → 纯色被完全盖住，息屏帧里当然看不到红色。
            //   → 之前据此得出的「我们的层没有参与显示」结论是无效的，必须重做。
            //
            //   正确做法：测试色模式下完全不挂日历子 View，
            //   让纯色成为唯一可见内容。
            int tc = StateStore.getTestColor(StandbyCalendarService.this);
            boolean marker = StateStore.isMarker(StandbyCalendarService.this);
            boolean nocontent = StateStore.isNoContent(StandbyCalendarService.this);
            if (tc != 0 && !marker) {
                View solid = new View(this);
                solid.setBackgroundColor(tc);
                fr.addView(solid, new FrameLayout.LayoutParams(
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.MATCH_PARENT));
                Log.i(TAG, "★ 测试色模式：整层纯色 " + Integer.toHexString(tc)
                        + "（不挂日历子 View）");
            } else if (nocontent) {
                // ★ 空内容模式：我们的窗口存在但完全不画内容。
                //   用途：验证「熄屏帧里到底是谁在显示」——
                //   若息屏帧仍是系统日历图 → 系统层独立显示；
                //   若息屏帧变空 → 我们才是显示者，系统层被我们遮住。
                fr.setBackgroundColor(0x00000000);
                Log.i(TAG, "★ 空内容模式：窗口存在但无任何可见内容");
            } else {
                fr.addView(lcvRoot, new FrameLayout.LayoutParams(
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.MATCH_PARENT));
                if (marker) {
                    // ★ 标记条：区分「我们的层」和「系统层」的唯一手段。
                    //   方案A 的日历图本身是暗色(mean≈26.8)，和系统层几乎一样，
                    //   纯靠整帧像素无法判断是谁在显示。
                    //   在我们的层顶部压一条醒目的红色横条：
                    //     - 帧里出现红条 → 我们的层在最上面且真的显示了
                    //     - 帧里没有红条 → 我们的层被系统层盖住
                    View bar = new View(this);
                    bar.setBackgroundColor(0xFFFF0000);
                    FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                            WindowManager.LayoutParams.MATCH_PARENT, 200);
                    blp.gravity = android.view.Gravity.TOP;
                    fr.addView(bar, blp);
                    Log.i(TAG, "★ 标记模式：我们的层顶部加红色横条（200px）");
                }
            }
            fr.setSystemUiVisibility(0x706);

            wm.addView(fr, lp);
            overlay = fr;
            lcvHolder = lsv;
            setOverlayVisible(false);
            log("悬浮层已建立（type=2010, title=SuspendLogo, 系统原生日期层）");
        } catch (Throwable t) {
            log("建层失败: " + t);
        }
    }

    /**
     * 设置窗口 title（厂商私有字段 mTitle）。
     *
     * ★ 2026-12-27 实测坑：
     *   mTitle 不在 WindowManager.LayoutParams 本类上，
     *   getDeclaredField 会抛 NoSuchFieldException，必须沿类链逐层找。
     */
    private void setWindowTitle(WindowManager.LayoutParams lp, String title) {
        Class<?> c = lp.getClass();
        while (c != null) {
            try {
                Field f = c.getDeclaredField("mTitle");
                f.setAccessible(true);
                f.set(lp, title);
                return;
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            } catch (Throwable t) {
                Log.w(TAG, "设置 title 异常: " + t);
                return;
            }
        }
        Log.w(TAG, "未找到 mTitle 字段");
    }

    /**
     * 设置厂商私有字段 mRefreshMode（e-ink 面板刷新波形模式）。
     *
     * ★ 2026-12-27 实测坑（重要）：
     *   1) 字段真名是 mRefreshMode，不是 refreshMode。
     *      getField("refreshMode") / getDeclaredField("refreshMode") 都抛
     *      NoSuchFieldException —— 因为该字段带 m 前缀。
     *   2) 该字段声明在 android.view.WindowManager$LayoutParams 本类上，
     *      但仍需沿类链查找（用 getDeclaredField 逐层向上）以兼容其他 ROM。
     *   3) 新建 LayoutParams 时默认值 = 132，等于系统属性
     *      persist.sys.mRefreshMode 的值；dumpsys 里显示 84 的是 WMS 侧的默认值。
     *
     *   系统息屏窗口实测 refreshMode=4。
     */
    private boolean setRefreshMode(WindowManager.LayoutParams lp, int value) {
        Class<?> c = lp.getClass();
        while (c != null) {
            try {
                Field f = c.getDeclaredField("mRefreshMode");
                f.setAccessible(true);
                f.setInt(lp, value);
                Log.i(TAG, "mRefreshMode 已设置为 " + value
                        + " (声明于 " + c.getName() + ")");
                return true;
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            } catch (Throwable t) {
                Log.w(TAG, "设置 mRefreshMode 异常: " + t);
                return false;
            }
        }
        Log.w(TAG, "未找到 mRefreshMode 字段");
        return false;
    }

    private void setOverlayVisible(boolean visible) {
        if (overlay == null) return;
        if (overlayVisible == visible) return;
        try {
            overlay.setVisibility(visible ? View.VISIBLE : View.GONE);
            overlayVisible = visible;
            log("悬浮层可见性 → " + (visible ? "VISIBLE" : "GONE"));
        } catch (Throwable t) {
            log("切换可见性失败: " + t);
        }
    }

    // ------------------------------------------------------------------
    // WakeLock
    // ------------------------------------------------------------------

    private void acquireHoldLock() {
        try {
            if (holdLock == null) {
                holdLock = pm.newWakeLock(
                        PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ON_AFTER_RELEASE,
                        WAKE_LOCK_TAG);
                holdLock.setReferenceCounted(false);
            }
            if (!holdLock.isHeld()) {
                holdLock.acquire();
                holdSince = SystemClock.uptimeMillis();
                log("WakeLock 已持有（阻塞熄屏），最长 " + HOLD_MAX_MS + "ms");
            }
        } catch (Throwable t) {
            log("WakeLock 失败: " + t);
        }
    }

    private void releaseHoldLock() {
        try {
            if (holdLock != null && holdLock.isHeld()) {
                holdLock.release();
                log("WakeLock 已释放，系统可以熄屏");
            }
        } catch (Throwable ignored) { }
    }

    // ------------------------------------------------------------------
    // 广播
    // ------------------------------------------------------------------

    private void registerScreenReceivers() {
        BroadcastReceiver r = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                String a = i.getAction();
                if (Intent.ACTION_SCREEN_ON.equals(a)) {
                    log("收到 SCREEN_ON → 隐藏悬浮层");
                    screenOff = false;
                    preparing = false;
                    baselineInteractive = true;
                    setOverlayVisible(false);
                    acquireHoldLock();
                } else if (Intent.ACTION_SCREEN_OFF.equals(a)) {
                    log("收到 SCREEN_OFF");
                    screenOff = true;
                }
            }
        };
        registerReceiver(r, new IntentFilter(Intent.ACTION_SCREEN_ON));
        registerReceiver(r, new IntentFilter(Intent.ACTION_SCREEN_OFF));
        log("SCREEN_ON / SCREEN_OFF 监听已注册");
    }

    // ------------------------------------------------------------------
    // 熄屏检测
    //
    // 实测（Android 8.1 真机）：
    //   按下电源键 → isInteractive() 变 false  （+33ms）
    //              → showSuspendLogo()          （+377ms）
    // 也就是说 isInteractive 给我们的窗口比系统早约 340ms，
    // 足够生成整屏图。
    //
    // 为什么不用 SCREEN_OFF 广播：它比 e-ink 最终 flush 还晚约 0.95s，面板已休眠。
    // ------------------------------------------------------------------

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            try {
                // WakeLock 超时保护：不按电源键时也要让屏幕能自动熄灭
                if (holdLock != null && holdLock.isHeld()
                        && SystemClock.uptimeMillis() - holdSince > HOLD_MAX_MS) {
                    releaseHoldLock();
                    log("WakeLock 超时，自动释放（屏幕恢复正常自动熄灭）");
                }

                boolean interactive = pm.isInteractive();
                if (interactive) {
                    // 屏幕亮着：重置状态
                    if (!baselineInteractive) {
                        baselineInteractive = true;
                        log("屏幕已亮");
                    }
                    preparing = false;

                    // 跨自然日检查：亮屏期间日期翻篇了就重新预生成
                    if (primed && !StateStore.isStandbyContentToday(
                            StandbyCalendarService.this)) {
                        log("跨自然日 → 重新预生成");
                        primed = false;
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                primeContent();
                            }
                        }).start();
                    }
                } else {
                    // 屏幕灭了：只有在「从亮变灭」的那一刻才是用户按了电源键
                    if (baselineInteractive) {
                        baselineInteractive = false;
                        log("检测到熄屏意图（isInteractive=true→false）");
                        preparing = true;
                        onPrepareSleep();
                    }
                }
            } catch (Throwable ignored) { }
            h.postDelayed(this, POLL_INTERVAL);
        }
    };

    /** 熄屏前的全部工作 */
    private void onPrepareSleep() {
        long t1 = SystemClock.uptimeMillis();

        // ★ 2026-12-27：显示模式门控。
        //   重启模式（方案 A，正式路线）下，
        //   息屏壁纸由系统自己的 SuspendLogo 窗口从 framework-res 读取，
        //   我们的悬浮层不能插手 —— 一旦显示就会遮住系统的方案 A 图。
        //   所以重启模式下整个悬浮层完全不参与。
        if (!StateStore.isNorebootMode(this)) {
            log("重启模式：悬浮层不介入，由系统显示 framework-res 息屏图");
            releaseHoldLock();
            return;
        }

        // 1) 自然日比对 —— 跨自然日才重新生成
        if (StateStore.isStandbyContentToday(this)) {
            log("今日已生成，直接复用缓存");
        } else {
            log("跨自然日，需要重新生成");
            primeContent();
            log("内容已生成 " + (SystemClock.uptimeMillis() - t1) + "ms");
        }

        // 2) 显示悬浮层
        long t2 = SystemClock.uptimeMillis();
        setOverlayVisible(true);
        log("悬浮层已显示 " + (SystemClock.uptimeMillis() - t2) + "ms");

        // 3) 释放 WakeLock，让系统真正熄屏
        releaseHoldLock();
    }

    @Override
    public void onDestroy() {
        try {
            releaseHoldLock();
            if (overlay != null) wm.removeViewImmediate(overlay);
        } catch (Throwable ignored) { }
        super.onDestroy();
    }
}
