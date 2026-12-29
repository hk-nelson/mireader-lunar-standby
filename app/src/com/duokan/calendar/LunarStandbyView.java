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
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.graphics.BitmapFactory;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.List;

/**
 * 免重启息屏 —— 合成版（2026-12-27）。
 *
 * 设备取证结论：
 *
 *  1. 息屏画面由 system_server 的 PowerManagerService.showSuspendLogo() 负责：
 *
 *       showSuspendLogo()
 *         → showCustomWallPaper()   ← 2 条指令，恒 false（死代码）
 *         → if (false) → 轮换 photo5..8 → setCalendarView(resId, index)
 *         → setCalendarView()
 *             new LinearLayout
 *             new LunarCalendarView(ctx, blackText, resId, charging)   ← 日期层
 *             new ViewGroup.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
 *         → new WindowManager.LayoutParams(2006, ...)
 *           title = "SuspendLogo"
 *
 *     WindowManagerService 对 title=="SuspendLogo" && type==2006 的窗口有特殊处理：
 *         updateFocusedWindowLocked(4, false) + assignWindowLayers(false)
 *
 *  2. LunarCalendarView 的运行时结构（实机反射 dump）：
 *
 *       android.widget.LunarCalendarView (extends LinearLayout)
 *       └── RelativeLayout
 *           ├── ImageView   drawable=BitmapDrawable   ← 整屏背景图（mResId 加载）
 *           ├── TextView    text='27'             textSize=90  color=ffffffff
 *           └── TextView    text='2026 年 12 月'  textSize=45  color=ffffffff
 *
 *       背景挂在 ImageView 的 drawable 上，不是 View.background。
 *       日期文字由系统自己绘制 → 字体、灰度、抗锯齿天然与重启方案一致。
 *
 *  3. 免重启的关键就在这里：
 *       用系统原生 LunarCalendarView 生成日期层，
 *       再把它的 ImageView 背景换成我们运行期生成的 Bitmap，
 *       最后挂到 type=2006 / title="SuspendLogo" 的窗口里。
 *
 *       → 不改 framework-res.apk，不需要重启。
 *       → 日期层是系统画的，与重启方案像素级同源。
 */
public class LunarStandbyView {

    private static final String TAG = "LunarStandby";

    /** photo5 = 0x01080614：随便给一个真实 framework 资源 ID，让系统把 ImageView 建好。 */
    public static final int ANY_PHOTO_RES = 0x01080614;

    /**
     * ★ 系统 LunarCalendarView 构造器真实语义（2026-12-27 实测，LcvMatrixReceiver）。
     *
     *   签名：LunarCalendarView(Context, boolean p2, int resId, boolean p4)
     *
     *   实测矩阵（设备当时在 USB 充电，status=4）：
     *
     *     p2     p4     blackTextView  mCharging   TextView 文字色
     *     false  false  false          false       ffffffff (255)
     *     false  true   true           false       ffaaaaaa (170)  ← 系统方案 A 用这个
     *     true   false  false          true        ffffffff (255)
     *     true   true   true           true        ffaaaaaa (170)
     *
     *   结论：
     *     p2  → 内部字段 mCharging
     *     p4  → 内部字段 blackTextView，且【文字颜色只由 p4 决定】
     *
     *   ★ 系统真实息屏帧的日期区 max=173 ≈ 170（0xAA），
     *     所以系统 showSuspendLogo 传的是 p4=true。
     *     我们原来硬编码 p4=false → 文字是纯白 255 → 日期区明显偏亮。
     *
     *   注意：这个 ROM 的 p4 名字叫 blackTextView，但 true 反而更暗（170 < 255），
     *   别被名字误导，以实测为准。
     */
    public static final boolean SYSTEM_TEXT_DIM = true;

    private final Context ctx;
    private final View root;
    private final ImageView bg;
    private final List<TextView> texts = new ArrayList<>();

    /**
     * 构造息屏 View：系统日期层 + 我们的背景图。
     *
     * @param calendar  运行期生成的 1404×1872 日历图（已含农历月历版面）
     */
    public LunarStandbyView(Context ctx, Bitmap calendar, boolean blackText) {
        this.ctx = ctx;

        // ★ 充电态（2026-12-27 实测）
        //   系统的 mCharging 参数来自 BatteryManagerInternal.isPowered()，
        //   决定用 photo5 还是 photo5_charging 等资源。
        //   我们跟随系统当前状态，保证免重启与方案 A 用同一套资源。
        final boolean charging = isCharging(ctx);

        Class<?> cls;
        try {
            cls = Class.forName("android.widget.LunarCalendarView");
        } catch (Throwable t) {
            throw new RuntimeException("LunarCalendarView not found", t);
        }

        View lcv;
        try {
            // (Context, boolean p2=mCharging, int resId, boolean p4=blackTextView)
            //   ★ p4 必须传 true：系统真实息屏帧日期区 max=173 ≈ 170 (0xAA)，
            //     传 false 会得到纯白 255，日期区明显偏亮（实测差异 0.578%）。
            Constructor<?> ctor = cls.getConstructor(Context.class, boolean.class, int.class, boolean.class);
            lcv = (View) ctor.newInstance(ctx, charging, ANY_PHOTO_RES, SYSTEM_TEXT_DIM);
            Log.i(TAG, "LunarCalendarView: charging=" + charging
                    + " blackTextView=" + SYSTEM_TEXT_DIM);
        } catch (Throwable t) {
            throw new RuntimeException("construct LunarCalendarView failed", t);
        }

        // 找 ImageView（背景）与 TextView（日期文字）
        bg = findImageView(lcv);
        collectTexts(lcv);
        if (bg == null) {
            throw new RuntimeException("no ImageView in LunarCalendarView");
        }

        // 换成我们的背景
        if (calendar != null) {
            bg.setImageBitmap(calendar);
        }

        // ★ 隐藏日期文字（实验用，2026-12-27）
        //   熄屏时系统层和我们的层都会画同一份日期文字，
        //   e-ink 面板上墨迹叠加 → 我们的文字明显偏亮（129 vs 系统 87）。
        //   隐藏我们的文字层，让系统层的文字单独显示，即可验证叠加假说。
        if (StateStore.isHideText(ctx)) {
            for (TextView t : texts) {
                t.setVisibility(View.GONE);
            }
            Log.i(TAG, "日期文字层已隐藏（叠加对照实验）");
        }

        // ★ 布局必须与系统 setCalendarView 完全一致（2026-12-27 实测）：
        //
        //   系统：
        //     LinearLayout            LayoutParams(MATCH_PARENT, MATCH_PARENT)
        //       └ LunarCalendarView   LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        //
        //   我们之前把 LunarCalendarView 放进 MATCH_PARENT×WRAP_CONTENT 的
        //   FrameLayout，窗口实测 Requested w=1403 h=1710 —— 高度被裁掉 162px，
        //   底部的月相/干支行整个不见。
        //
        // 改成：外层 FrameLayout 用 MATCH_PARENT×MATCH_PARENT，
        //        内层 LunarCalendarView 用 MATCH_PARENT×WRAP_CONTENT。
        FrameLayout wrap = new FrameLayout(ctx);
        FrameLayout.LayoutParams outerLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT);
        FrameLayout.LayoutParams wlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        wrap.setLayoutParams(outerLp);
        wrap.addView(lcv, wlp);

        root = wrap;
    }

    /**
     * 当前是否处于充电/通电状态。
     *
     * 系统的判断是 BatteryManagerInternal.isPowered()（插着 USB 或 AC 即算），
     * 我们用 BatteryManager 的 EXTRA_PLUGGED 复现同一语义。
     */
    public static boolean isCharging(Context ctx) {
        try {
            Intent bi = ctx.registerReceiver(null,
                    new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (bi == null) return false;
            int status = bi.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            int plugged = bi.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
            return plugged != 0
                    || status == BatteryManager.BATTERY_STATUS_CHARGING
                    || status == BatteryManager.BATTERY_STATUS_FULL;
        } catch (Throwable t) {
            return false;
        }
    }

    private ImageView findImageView(View v) {
        if (v instanceof ImageView) return (ImageView) v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                ImageView r = findImageView(g.getChildAt(i));
                if (r != null) return r;
            }
        }
        return null;
    }

    private void collectTexts(View v) {
        if (v instanceof TextView) texts.add((TextView) v);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) collectTexts(g.getChildAt(i));
        }
    }

    /** 覆盖日期文字（仅用于对照实验，验证字形与真实息屏一致）。 */
    public void overrideTexts(String big, String small) {
        if (texts.size() >= 1 && big != null) texts.get(0).setText(big);
        if (texts.size() >= 2 && small != null) texts.get(1).setText(small);
    }

    /** 替换背景图（运行期更新用）。日期层不受影响，仍由系统绘制。 */
    public void setBackground(Bitmap bmp) {
        if (bg != null && bmp != null) {
            bg.setImageBitmap(bmp);
        }
    }

    /**
     * 用 PNG 文件解码出的 Bitmap 替换背景（与系统渲染路径一致）。
     *
     * ★ 2026-12-27 实测要点：
     *   系统渲染 framework-res 里的 photo5 时，走的是
     *   「BitmapFactory 解码 PNG 文件」路径；我们如果用 Canvas 直接画的
     *   ARGB_8888 Bitmap，走的是另一条路径。两者最终像素不同：
     *
     *     系统渲染  中间灰(32-64) 像素 = 41730
     *     Canvas 版 中间灰(32-64) 像素 = 20302
     *
     *   中间灰少一半 → 笔画边缘被压掉 → e-ink 上农历小字和日期格子
     *   看起来"淡得几乎看不见"。
     *
     *   所以背景必须走 decodeFile，让解码路径与系统一致。
     */
    public void setBackgroundFromFile(String path) {
        try {
            java.io.File f = new java.io.File(path);
            if (!f.exists()) {
                Log.e(TAG, "背景文件不存在: " + path);
                return;
            }
            android.graphics.BitmapFactory.Options opt =
                    new android.graphics.BitmapFactory.Options();
            opt.inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888;
            opt.inScaled = false;
            android.graphics.Bitmap b =
                    android.graphics.BitmapFactory.decodeFile(path, opt);
            if (b == null) {
                Log.e(TAG, "背景解码失败: " + path);
                return;
            }
            Log.i(TAG, "背景由文件解码: " + b.getWidth() + "x" + b.getHeight()
                    + " config=" + b.getConfig());
            setBackground(b);
        } catch (Throwable t) {
            Log.e(TAG, "setBackgroundFromFile 失败: " + t, t);
        }
    }

    /**
     * ★ 与系统完全同款的解码路径（2026-12-27）。
     *
     * 【系统的完整渲染链】
     *   1. res/drawable-sw748dp-hdpi-v13/photo5.png
     *      —— PNG 自身尺寸 1404×1872，资源密度 240 (hdpi)
     *   2. decodeResource：Resources 按 densityDpi(300) / 资源密度(240)
     *      = 1.25 倍放大解码 → 实际位图 1755×2340
     *      ★ 实测确认：LcvProbe dump 到 "BitmapDrawable 1755x2340"
     *   3. ImageView scaleType = FIT_XY，拉到视图尺寸 1404×1872
     *      —— 即缩回 0.8 倍
     *   4. 结果：1px 细线被重采样「渗」到相邻行、边缘发灰
     *
     * 【为什么之前对不上】
     *   我们用 decodeFile(inScaled=false) → 1404×1872，
     *   与视图同尺寸 → FIT_XY 不缩放 → 细线保持锐利。
     *   所以免重启比重启链「更清晰」，但和系统显示效果不一致。
     *
     * 【本方法】
     *   用 inDensity=240 / inTargetDensity=densityDpi / inScaled=true
     *   让 BitmapFactory 复现第 2 步的 1.25 倍放大，
     *   之后由 ImageView 的 FIT_XY 复现第 3 步的缩小。
     *   → 整条链与系统逐像素同源。
     */
    public void setBackgroundFromFileSystemPath(String path) {
        try {
            java.io.File f = new java.io.File(path);
            if (!f.exists()) {
                Log.e(TAG, "背景文件不存在: " + path);
                return;
            }
            android.util.DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
            android.graphics.BitmapFactory.Options opt =
                    new android.graphics.BitmapFactory.Options();
            opt.inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888;
            // 复现 decodeResource 的密度缩放：资源密度 240 → 设备 densityDpi
            opt.inDensity = 240;
            opt.inTargetDensity = dm.densityDpi;
            opt.inScaled = true;
            android.graphics.Bitmap b =
                    android.graphics.BitmapFactory.decodeFile(path, opt);
            if (b == null) {
                Log.e(TAG, "背景解码失败: " + path);
                return;
            }
            Log.i(TAG, "系统同款解码: " + b.getWidth() + "x" + b.getHeight()
                    + " (densityDpi=" + dm.densityDpi + ")");
            setBackground(b);
        } catch (Throwable t) {
            Log.e(TAG, "setBackgroundFromFileSystemPath 失败: " + t, t);
        }
    }

    public View getRoot() {
        return root;
    }

    /**
     * 把 RelativeLayout 自身的 background 也换成我们的图。
     *
     * ★ 用途：验证「方案 A」（top_bg 也写成我们的日历图）在真实渲染下
     *   会不会出现两层错位重影。
     *
     *   系统结构：
     *     RelativeLayout
     *       ├── background = top_bg_N（1755×2340 解码尺寸，1.25× 放大）
     *       └── ImageView  = photo5（FIT_XY 拉伸到窗口）
     *
     *   若两层内容相同但缩放倍率不同 → 文字会重影加粗。
     *   这里在设备上真实合成一次，用像素差判断。
     */
    public void setContainerBackground(Bitmap bmp) {
        try {
            View rel = findRelativeLayout(root);
            if (rel == null) {
                Log.w(TAG, "setContainerBackground: RelativeLayout not found");
                return;
            }
            rel.setBackground(new android.graphics.drawable.BitmapDrawable(
                    ctx.getResources(), bmp));
            Log.i(TAG, "container background 已替换: " + bmp.getWidth() + "x" + bmp.getHeight());
        } catch (Throwable t) {
            Log.e(TAG, "setContainerBackground 失败", t);
        }
    }

    private View findRelativeLayout(View v) {
        if (v instanceof android.widget.RelativeLayout) return v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View r = findRelativeLayout(g.getChildAt(i));
                if (r != null) return r;
            }
        }
        return null;
    }

    /** 测量并布局（脱离真实窗口时用）。 */
    public void measureAndLayout(int width, int height) {
        root.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, width, height);
    }

    /**
     * 导出合成结果 PNG（用于程序化像素验证）。
     * 背景 = 我们的图；日期层 = 系统 TextView 绘制。
     */
    public Bitmap renderToBitmap(int width, int height) {
        measureAndLayout(width, height);
        Bitmap out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        c.drawColor(Color.BLACK);
        root.draw(c);
        return out;
    }

    public void dumpInfo() {
        try {
            Log.i(TAG, "root=" + root);
            Log.i(TAG, "bg drawable=" + (bg == null ? "null" : bg.getDrawable().toString()));
            for (TextView t : texts) {
                Log.i(TAG, "text='" + t.getText() + "' size=" + t.getTextSize()
                        + " color=" + Integer.toHexString(t.getCurrentTextColor()));
            }
            dumpTree(root, 0);
        } catch (Throwable t) {
            Log.e(TAG, "dump failed: " + t, t);
        }
    }

    private void dumpTree(View v, int depth) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < depth; i++) sb.append("  ");
        sb.append(v.getClass().getSimpleName());
        sb.append(" ").append(v.getWidth()).append("x").append(v.getHeight());
        sb.append(" pos=").append(v.getLeft()).append(",").append(v.getTop());
        if (v instanceof TextView) {
            TextView tv = (TextView) v;
            sb.append(" text='").append(tv.getText()).append("'");
            sb.append(" size=").append(tv.getTextSize());
            sb.append(" color=").append(Integer.toHexString(tv.getCurrentTextColor()));
        }
        if (v instanceof ImageView) {
            ImageView iv = (ImageView) v;
            sb.append(" drawable=").append(iv.getDrawable());
            sb.append(" scale=").append(iv.getScaleType());
        }
        Log.i(TAG, sb.toString());
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) dumpTree(g.getChildAt(i), depth + 1);
        }
    }

    /** 导出到文件。 */
    public static boolean export(Bitmap bmp, String path) {
        try {
            File f = new File(path);
            FileOutputStream fos = new FileOutputStream(f);
            bmp.compress(Bitmap.CompressFormat.PNG, 100, fos);
            fos.close();
            Log.i(TAG, "exported → " + path + " (" + f.length() + " bytes)");
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "export failed: " + t, t);
            return false;
        }
    }

    /** 读 PNG 文件（对照实验用）。 */
    public static Bitmap loadPng(Context ctx, String path) {
        try {
            FileInputStream fis = new FileInputStream(path);
            Bitmap b = BitmapFactory.decodeStream(fis);
            fis.close();
            return b;
        } catch (Throwable t) {
            Log.e(TAG, "load failed: " + t);
            return null;
        }
    }
}
