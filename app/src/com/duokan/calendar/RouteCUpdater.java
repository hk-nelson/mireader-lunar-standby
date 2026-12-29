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
     * ★ 路径必须与模块里的读取路径完全一致，否则 hook 读不到。
     *   先例：Rin010/epd-wallpaper-hook 用的是同一个目录。
     */
    public static final String RUNTIME_DIR = "/data/system/epd-wallpaper/images/";

    /** 运行时图片文件名 */
    public static final String FILE_NAME = "standby.png";

    /** 完整目标路径 */
    public static final String TARGET_PATH = RUNTIME_DIR + FILE_NAME;

    /**
     * 通知 system_server 走一次「唤醒 → 息屏」循环的广播。
     *
     * ★ 这个广播由路线丙的 LSPosed 模块注册（不在本 App 的 Manifest 里）。
     *   未装模块时发送会失败，但不影响 PNG 已写好这件事。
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
            // ------------------------------------------------------------
            try {
                ctx.sendBroadcast(new Intent(ACTION_REFRESH));
                Log.i(TAG, "refresh broadcast sent");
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
     *   ① su -c cp        （Magisk 标准）
     *   ② su 0 cp        （部分 ROM 的 su 语法）
     *   ③ 直接 cp         （设备若已给 App 足够权限）
     *
     * 全部失败才返回 false。
     */
    private static boolean rootCopy(String src, String dst) {
        String[] cmds = new String[]{
                "su -c 'mkdir -p " + RUNTIME_DIR + " && chown system:system "
                        + RUNTIME_DIR + " && chmod 750 " + RUNTIME_DIR
                        + " && cp -f " + src + " " + dst
                        + " && chown system:system " + dst
                        + " && chmod 640 " + dst + "'",
                "su 0 sh -c 'mkdir -p " + RUNTIME_DIR
                        + " && cp -f " + src + " " + dst + "'",
                "cp -f " + src + " " + dst
        };
        for (String c : cmds) {
            try {
                Process p = Runtime.getRuntime().exec(new String[]{"sh", "-c", c});
                readAll(p.getInputStream());
                readAll(p.getErrorStream());
                int code = p.waitFor();
                if (code == 0) {
                    Log.i(TAG, "root copy ok: " + c);
                    return true;
                }
                Log.w(TAG, "root copy attempt failed (exit=" + code + "): " + c);
            } catch (Throwable t) {
                Log.w(TAG, "root copy attempt error: " + c + " -> " + t);
            }
        }
        Log.e(TAG, "all root copy attempts failed: " + src + " -> " + dst);
        return false;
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
