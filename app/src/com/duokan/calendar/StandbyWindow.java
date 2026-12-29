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
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;

import java.lang.reflect.Field;

/**
 * 免重启息屏壁纸 —— 窗口层（2026-12-27）。
 *
 * 原理：
 *   息屏时 system_server 的 PowerManagerService.showSuspendLogo() 会加一个
 *   title="SuspendLogo"、type=2006 的全屏窗口，内容是 LunarCalendarView
 *   （背景图 + 系统绘制的日期层）。
 *
 *   我们用同样的 title（"SuspendLogo"）+ 更高的 type（2010 → baseLayer 更高），
 *   挂一个自己的全屏窗口盖在系统窗口之上，内容是：
 *     · 背景 = 我们运行期生成的 1404×1872 日历图
 *     · 日期层 = 系统原生 LunarCalendarView 绘制（字体/灰度/位置与重启方案同源）
 *
 *   → 不改 framework-res.apk，不需要重启。
 *
 * 已知坑：
 *   1. e-ink 息屏时 screencap 只能拿到全黑 framebuffer，
 *      真实画面只能靠实机目视 + App 导出 PNG 做像素分析。
 *   2. type=2006 + title="SuspendLogo" 会触发 WMS 的特殊路径
 *      （updateFocusedWindowLocked(4,false) + assignWindowLayers），
 *      用 2010 可以拿到更高图层且不与系统窗口抢焦点。
 *   3. 窗口必须在息屏前就存在并可见，SCREEN_ON 时要隐藏，否则会挡住锁屏。
 */
public class StandbyWindow {

    private static final String TAG = "StandbyWindow";

    private final Context ctx;
    private final WindowManager wm;
    private View window;
    private boolean visible;

    public StandbyWindow(Context ctx) {
        this.ctx = ctx;
        this.wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
    }

    /**
     * 建立窗口：内容 = 我们的背景 + 系统原生日期层。
     *
     * @param calendar 运行期生成的日历图；传 null 表示用系统默认背景
     */
    public void build(Bitmap calendar) {
        if (window != null) {
            remove();
        }
        try {
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    2010,                                 // TYPE_SYSTEM_ERROR，baseLayer 高于系统的 2006
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                            | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                    PixelFormat.RGBX_8888);
            lp.dimAmount = 0f;
            lp.systemUiVisibility = 0x706;

            // title 必须是 "SuspendLogo"，与系统息屏窗口同名，
            // 这样 WMS 才会把它纳入息屏那条图层路径。
            setTitle(lp, "SuspendLogo");

            LunarStandbyView lsv = new LunarStandbyView(ctx, calendar, true);
            View root = lsv.getRoot();

            FrameLayout fr = new FrameLayout(ctx);
            fr.addView(root, new FrameLayout.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT));
            fr.setSystemUiVisibility(0x706);

            wm.addView(fr, lp);
            window = fr;
            visible = true;
            Log.i(TAG, "窗口已建立 type=2010 title=SuspendLogo");
        } catch (Throwable t) {
            Log.e(TAG, "建窗失败: " + t, t);
        }
    }

    private void setTitle(WindowManager.LayoutParams lp, String title) {
        try {
            Field tf = lp.getClass().getDeclaredField("mTitle");
            tf.setAccessible(true);
            tf.set(lp, title);
        } catch (Throwable t) {
            try {
                Field tf = WindowManager.LayoutParams.class.getSuperclass()
                        .getDeclaredField("mTitle");
                tf.setAccessible(true);
                tf.set(lp, title);
            } catch (Throwable t2) {
                Log.e(TAG, "setTitle 失败: " + t2);
            }
        }
    }

    public void setVisible(boolean v) {
        if (window == null || visible == v) return;
        try {
            window.setVisibility(v ? View.VISIBLE : View.GONE);
            visible = v;
            Log.i(TAG, "可见性 → " + (v ? "VISIBLE" : "GONE"));
        } catch (Throwable t) {
            Log.e(TAG, "切换可见性失败: " + t);
        }
    }

    public void remove() {
        if (window == null) return;
        try {
            wm.removeView(window);
            Log.i(TAG, "窗口已移除");
        } catch (Throwable t) {
            Log.e(TAG, "移除失败: " + t);
        }
        window = null;
        visible = false;
    }

    public boolean isVisible() {
        return visible;
    }
}
