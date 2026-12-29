package com.duokan.calendar;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * 路线丙（免重启模式）的每日更新。
 *
 * ============================================================
 * ★ 路线说明（2026-12-29 老大决策）
 * ============================================================
 *
 * 免重启模式**不再**使用 App 自建悬浮层（原 StandbyCalendarService）。
 * 那条路线已于 2026-12-29 作废并删除，原因：
 *   App 自建 Surface（type=2010）与系统 SuspendLogo（type=2006）
 *   是两条平行链，互不参与对方的合成与 e-ink 提交流程，
 *   显示不等价，且叠加层随熄屏次数增加会彻底消失。
 *
 * 本类对接的是**路线丙**：LSPosed hook 系统原生 LunarCalendarView。
 *
 * ```text
 * App（本类）
 *   → 生成 1404×1872 PNG
 *   → root 写入 /data/system/epd-wallpaper/images/
 *   → 通知 system_server 走一次「唤醒 → 息屏」循环
 *            ↓
 * LSPosed 模块（system_server 内）
 *   hook LunarCalendarView.<init>
 *     after: ImageView.setImageBitmap(运行时 PNG)
 *            系统日期 TextView → GONE（日期已在 PNG 内）
 *            ↓
 * 系统原链（不变）
 *   SuspendLogo 窗口 → LunarCalendarView → E Ink 提交
 * ```
 *
 * ★ 与重启模式的根本差别：
 *   重启模式改写 framework-res.apk（要改系统分区 + recovery + 重启）；
 *   路线丙只往运行时目录写一张 PNG，**不碰系统分区、不重启**。
 *
 * ★ 前提条件：设备须已 Root（Magisk），并已装好路线丙的 LSPosed 模块。
 *   未装模块时，本类仍会把 PNG 写好（文件就绪），
 *   但息屏时系统显示的仍是原厂壁纸 —— 不会崩，只是没效果。
 *   这与「已装模块」的差别对用户是可见的，所以 UI 上会提示。
 *
 * 详见 docs/route-c/ROUTE-C-LSPOSED-HOOK.md
 * 路线决策见 docs/ROUTE-DECISION-2026-12-29.md
 */
public class RouteCUpdater {

    private static final String TAG = "RouteCUpdater";

    /**
     * 运行时图片目录（与路线丙的 LSPosed 模块约定一致）。
     *
     * ★★ 待定 ★★（2026-12-29，老大决定「免重启等模块写完再定」）
     *   这个路径目前是【占位值】，不是最终协议。
     *   路线丙模块尚未实现，读取路径要等模块定稿后才能确定，
     *   在那之前 App 侧写到这个目录不保证模块能读到。
     *
     *   已知先例（2026-12-29 查证 Rin010/epd-wallpaper-hook）：
     *     - 用户导入图放在 /sdcard/Wallpaper/
     *     - 模块自己同步到系统目录，路径由模块侧决定
     *     - 刷新广播是 root shell 发「am broadcast -a <action> -p android」
     *   所以本常量大概率要按模块定稿结果调整。
     *   → 改路径时【只改这一处】，不要散落在别处。
     */
    public static final String RUNTIME_DIR = "/data/system/epd-wallpaper/images/";

    /** 运行时图片文件名 */
    public static final String FILE_NAME = "standby.png";

    /** 完整目标路径 */
    public static final String TARGET_PATH = RUNTIME_DIR + FILE_NAME;

    /**
     * 通知 system_server 走一次「唤醒 → 息屏」循环的广播。
     *
     * ★★ 待定 ★★（同上，等模块定稿）
     *   这个 action 由路线丙的 LSPosed 模块注册（不在本 App 的 Manifest 里）。
     *   未装模块时发送无接收者，属正常情况 ——
     *   PNG 已经写好，下次息屏时 hook 会去读。
     *
     *   先例做法是用 root shell 发「am broadcast -a <action> -p android」，
     *   显式带 -p android 保护。本 App 走 sendBroadcast 时
     *   必须 setPackage("android")，否则 Android 8.1 上
     *   隐式广播会被静默丢弃（动作收不到）。
     */
    public static final String ACTION_REFRESH =
            "com.duokan.calendar.action.REFRESH_STANDBY";

    /**
     * 执行一次免重启（路线丙）更新。
     *
     * @param force true 时忽略「今天已更新」判断
     */
    public static boolean run(Context ctx, boolean force) {
        return run(ctx, force, 0, 0, 0);
    }

    /**
     * 执行一次免重启（路线丙）更新，可指定日期（0/0/0 = 用当天）。
     *
     * @param y 年，0 表示当天
     * @param m 月，0 表示当天
     * @param d 日，0 表示当天
     */
    public static boolean run(Context ctx, boolean force, int y, int m, int d) {
        // ★ 2026-12-29 修 BUG：免重启模式缺失败熔断。
        //   重启模式有 failCircuitOpen 保护 —— recovery 装不上时
        //   不会每天定时重启失败。而免重启模式原来完全没有熔断：
        //   若设备未 Root、或 LSPosed 模块没装、或写入路径不对，
        //   每天闹钟都会执行一次 root 拷贝并全部失败 ——
        //   耗电、刷日志，且永远修不好。
        //   → 现在与重启模式对齐：连续失败达阈值就停下，等人工介入。
        if (!force && StateStore.isFailCircuitOpen(ctx)) {
            Log.w(TAG, "失败熔断（连续失败 " + StateStore.failCount(ctx)
                    + " 天 >= " + StateStore.MAX_FAIL_DAYS + "），本次不执行"
                    + "（冷却期结束后会放行一次试探）");
            return true;
        }

        // ★ 2026-12-27 起沿用的记账分离：
        //   last_update_day 是【重启链】的记账（recovery 更新状态）；
        //   standby_content_day 是【免重启链】自己的记账。
        //   两条链共用一个键会互相污染 ——
        //     先在重启模式更新过 → last_update_day = 今天
        //     → 切到免重启模式，闹钟触发时被判「今天已更新」→ skip，图不生成
        if (!force && StateStore.isStandbyContentToday(ctx)) {
            Log.i(TAG, "already updated today, skip");
            return true;
        }
        try {
            Log.i(TAG, "=== route-c update start " + StateStore.today()
                    + (y > 0 ? (" 目标日期=" + y + "-" + m + "-" + d) : "") + " ===");

            Bitmap bmp;
            if (y > 0) {
                // 指定日期：只对日历壁纸有意义（照片与日期无关）
                bmp = StateStore.isPhotoWallpaper(ctx)
                        ? WallpaperSource.build(ctx)
                        : DarkCalendarBuilder.build(ctx, y, m, d);
            } else {
                // ★ 统一走 WallpaperSource，按壁纸种类开关分派
                bmp = WallpaperSource.build(ctx);
            }
            if (bmp == null) {
                Log.e(TAG, "build returned null");
                StateStore.markAttempt(ctx, false);
                return false;
            }

            // ------------------------------------------------------------
            // 写 PNG
            //
            // ★ 分两步：先写到 App 自己的目录，再用 root 原子同步到运行时目录。
            //   原因：/data/system/... 需要 root 权限，
            //   而 App 本身（虽是 system uid）没有 root。
            //   先在 App 侧写好再 root cp，避免 root 进程里做位图运算。
            // ------------------------------------------------------------
            File tmpDir = ctx.getExternalFilesDir(null);
            if (tmpDir == null) tmpDir = ctx.getFilesDir();
            if (!tmpDir.exists() && !tmpDir.mkdirs()) {
                Log.e(TAG, "mkdir failed: " + tmpDir);
                StateStore.markAttempt(ctx, false);
                return false;
            }
            File tmp = new File(tmpDir, FILE_NAME);
            FileOutputStream fos = new FileOutputStream(tmp);
            bmp.compress(Bitmap.CompressFormat.PNG, 100, fos);
            fos.flush();
            fos.getFD().sync();
            fos.close();
            Log.i(TAG, "png staged: " + tmp.getAbsolutePath()
                    + " " + tmp.length() + " bytes");

            // ------------------------------------------------------------
            // root 同步到运行时目录
            //
            // ★ 用 cp 而不是 mv：cp 保留源文件，便于失败重试。
            //   目录属主与权限：system:system 0640（与模块读取要求一致）。
            // ------------------------------------------------------------
            boolean copied = rootCopy(tmp.getAbsolutePath(), TARGET_PATH);
            if (!copied) {
                Log.e(TAG, "root copy failed");
                StateStore.markAttempt(ctx, false);
                return false;
            }

            StateStore.markStandbyContentDay(ctx);
            // ★ 不写 last_update_day —— 那是重启链的记账，
            //   免重启链从不改 framework-res，写它会造成假记账：
            //   切回重启模式后，定时任务会误判「今天已更新」→ 不再刷方案 A。
            StateStore.markAttempt(ctx, true);

            // ------------------------------------------------------------
            // 通知 system_server 走一次「唤醒 → 息屏」循环
            //
            // ★ 这个通知是**尽力而为**：模块没装时广播发不出去，
            //   但 PNG 已经写好了 —— 下次正常息屏时，
            //   hook 会在构造 LunarCalendarView 时读到它。
            //   所以失败不算整条链失败。
            //
            // ★ 2026-12-29 修 BUG：原来用隐式广播
            //   ctx.sendBroadcast(new Intent(ACTION_REFRESH))。
            //   在 Android 8.1 上隐式广播受后台限制，
            //   未显式指定目标包的广播会被静默丢弃 ——
            //   日志却打「sent」，看起来发出去了，实际没有接收者。
            //   → 现在显式 setPackage("android")，
            //     路线丙模块注册在系统框架（system_server）里，
            //     定向发到系统包才能被收到。
            //     这与先例的「am broadcast -a <action> -p android」等价。
            // ------------------------------------------------------------
            try {
                Intent ri = new Intent(ACTION_REFRESH);
                ri.setPackage("android");
                ctx.sendBroadcast(ri);
                Log.i(TAG, "refresh broadcast sent to package=android");
            } catch (Throwable t) {
                Log.w(TAG, "refresh broadcast failed (file is ready anyway): " + t);
            }

            Log.i(TAG, "=== route-c update done, ok=true ===");
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "route-c update failed", t);
            StateStore.markAttempt(ctx, false);
            return false;
        }
    }

    /**
     * 用 root 把源文件复制到目标路径。
     *
     * 依次尝试：
     *   ① su -c <整条命令>          （Magisk 标准）
     *   ② su 0 sh -c <整条命令>     （部分 ROM 的 su 语法）
     *
     * ★ 2026-12-29 修 BUG：
     *   1. 原实现有第三条 fallback「裸 cp -f」（不带 su）。
     *      那条路一旦能跑通就会成功 —— 但写入的文件属主是 App、
     *      权限是默认 644，而不是约定的 system:system 0640。
     *      结果是【静默的权限错误】：写成功、记账成功，
     *      但 LSPosed 模块（以 system 身份读）可能读不到，
     *      用户看到「更新成功」而息屏仍是原图。
     *      → 已删除该 fallback。写不进去就如实报失败。
     *
     *   2. 命令必须用 argv 方式传，不能拼成 shell 字符串。
     *      原实现把整条命令塞进 exec(new String[]{"sh","-c", ...})，
     *      再用单引号包裹 —— 但路径里若含单引号或 shell 元字符，
     *      命令会被拆开执行，在 root 权限下这是命令注入。
     *      → 现在改用 exec(new String[]{"su","-c", cmd})：
     *      argv 直接进 su，不经外层 shell 解释；
     *      cmd 内部路径用 shellQuote() 转义，只被 su 内部的 sh 解析一次。
     *
     * @param src 源文件绝对路径
     * @param dst 目标文件绝对路径
     * @return 是否成功写入【且属主/权限已修正】
     */
    private static boolean rootCopy(String src, String dst) {
        String qSrc = shellQuote(src);
        String qDst = shellQuote(dst);
        String qDir = shellQuote(RUNTIME_DIR);

        // ① Magisk 标准：su -c '<命令>'
        //    mkdir + chown + chmod + cp + chown + chmod
        String cmd1 = "mkdir -p " + qDir
                + " && chown system:system " + qDir
                + " && chmod 750 " + qDir
                + " && cp -f " + qSrc + " " + qDst
                + " && chown system:system " + qDst
                + " && chmod 640 " + qDst;

        // ② 部分 ROM 的 su 语法：su 0 sh -c '<命令>'
        String cmd2 = "mkdir -p " + qDir
                + " && chmod 750 " + qDir
                + " && cp -f " + qSrc + " " + qDst
                + " && chown system:system " + qDst
                + " && chmod 640 " + qDst;

        // argv 形式：不经外层 shell，避免命令注入
        String[][] attempts = new String[][]{
                {"su", "-c", cmd1},
                {"su", "0", "sh", "-c", cmd2},
        };
        for (String[] argv : attempts) {
            try {
                Process p = Runtime.getRuntime().exec(argv);
                readAll(p.getInputStream());
                readAll(p.getErrorStream());
                int code = p.waitFor();
                if (code == 0) {
                    Log.i(TAG, "root copy ok: " + argv[0] + " ...");
                    return true;
                }
                Log.w(TAG, "root copy attempt failed (exit=" + code + "): "
                        + argv[0] + " " + argv[1]);
            } catch (Throwable t) {
                Log.w(TAG, "root copy attempt error: " + argv[0] + " -> " + t);
            }
        }
        Log.e(TAG, "all root copy attempts failed: " + src + " -> " + dst
                + "（设备可能未 Root；免重启模式需要 Magisk）");
        return false;
    }

    /**
     * shell 单引号转义。
     *
     * POSIX 里单引号内不能出现单引号，只能用 '\'' 的形式闭合再转义。
     * 例：/a/b'c → '/a/b'\''c'
     *
     * ★ 2026-12-29 新增：root 命令里的路径必须过这个函数，
     *   否则路径含空格/引号/分号时命令会被拆解执行。
     */
    private static String shellQuote(String s) {
        if (s == null) return "''";
        return "'" + s.replace("'", "'\\''") + "'";
    }

    /** 读完一个流，避免子进程阻塞在写管道上。 */
    private static void readAll(InputStream is) {
        if (is == null) return;
        try {
            byte[] buf = new byte[4096];
            while (is.read(buf) > 0) {
                // 丢弃，只为不阻塞
            }
        } catch (Throwable ignored) {
        } finally {
            try {
                is.close();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 检查运行时目录里是否已有一张我们的 PNG。
     *
     * 用于 UI 展示「路线丙是否已就绪」。
     */
    public static boolean hasRuntimeImage(Context ctx) {
        try {
            File f = new File(TARGET_PATH);
            return f.exists() && f.length() > 0;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 复制 App 暂存目录里的 PNG 到一个用户可读的位置（调试用）。
     *
     * @param dst 目标路径
     * @return 是否成功
     */
    public static boolean exportStaged(Context ctx, String dst) {
        try {
            File tmpDir = ctx.getExternalFilesDir(null);
            if (tmpDir == null) tmpDir = ctx.getFilesDir();
            File src = new File(tmpDir, FILE_NAME);
            if (!src.exists()) return false;
            copyFile(src, new File(dst));
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "export staged failed", t);
            return false;
        }
    }

    /** 文件复制。 */
    private static void copyFile(File src, File dst) throws Exception {
        InputStream in = new java.io.FileInputStream(src);
        try {
            File parent = dst.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            OutputStream out = new FileOutputStream(dst);
            try {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                out.flush();
            } finally {
                out.close();
            }
        } finally {
            in.close();
        }
    }
}
