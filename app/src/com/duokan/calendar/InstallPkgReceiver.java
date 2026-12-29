package com.duokan.calendar;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * 外部安装包入口：让电脑端把一个 recovery 安装包交给 App 去装。
 *
 * ★ 为什么需要（2026-12-27）：
 *   原来的回退链（电脑端 rollback_fr.sh → recovery_run.sh）依赖
 *   设备上的 com.mgs.sysexec 这个厂商工具 App 来写 /cache/recovery/command。
 *   sysexec 是设备自带工具，不是我们装的，不该被这条链依赖；
 *   而且一旦它被卸载/升级/行为变化，整条回退链就断了。
 *
 *   本 App 同为 android.uid.system(uid 1000)，同样持有
 *   android.permission.RECOVERY，能自己写 /cache/recovery/command
 *   并自己 reboot recovery —— 所以不需要 sysexec。
 *
 * 用法（电脑端）：
 *   adb push <包.zip> /sdcard/_recovery_pkg.zip
 *   adb shell am broadcast -a com.duokan.calendar.action.INSTALL_PKG \
 *       --es path /sdcard/_recovery_pkg.zip \
 *       -n com.duokan.calendar/.InstallPkgReceiver
 *
 * 流程：
 *   1. 把指定 zip 拷到 /cache/recovery/update.zip
 *   2. 写 /cache/recovery/command = --update_package=/cache/recovery/update.zip
 *   3. reboot recovery → recovery 自动安装 → 完成后自动重启回 Android
 *
 * 与每日自动更新链完全独立：不动 last_update_day 状态，
 * 不会干扰每日自动更新（回退是人工操作，不算「今天已更新」）。
 */
public class InstallPkgReceiver extends BroadcastReceiver {

    private static final String TAG = "InstallPkg";

    public static final String ACTION = "com.duokan.calendar.action.INSTALL_PKG";
    /** extra: 要安装的 zip 在设备上的绝对路径 */
    public static final String EXTRA_PATH = "path";
    /** extra: 是否由本 App 触发 reboot recovery（默认 true；false = 只备好 command，让电脑端 adb reboot recovery） */
    public static final String EXTRA_REBOOT = "reboot";

    private static final String RECOVERY_DIR = "/cache/recovery";
    private static final String RECOVERY_ZIP = RECOVERY_DIR + "/update.zip";
    private static final String RECOVERY_CMD = RECOVERY_DIR + "/command";

    @Override
    public void onReceive(Context ctx, Intent intent) {
        Log.i(TAG, "install pkg triggered: " + intent);

        final Context appCtx = ctx.getApplicationContext();
        final String src = intent != null ? intent.getStringExtra(EXTRA_PATH) : null;
        final boolean doReboot = intent == null
                || intent.getBooleanExtra(EXTRA_REBOOT, true);

        // 整个流程要拷贝几十 MB + reboot，放独立线程，避免 ANR
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (src == null || src.length() == 0) {
                        Log.e(TAG, "no path extra, abort");
                        return;
                    }
                    File s = new File(src);
                    if (!s.exists()) {
                        Log.e(TAG, "source not found: " + src);
                        return;
                    }
                    Log.i(TAG, "src=" + src + " size=" + s.length());

                    // ---- 1. 拷到 /cache/recovery/update.zip ----
                    File dst = new File(RECOVERY_ZIP);
                    File parent = dst.getParentFile();
                    if (parent != null && !parent.exists()) {
                        parent.mkdirs();
                    }
                    copyFile(s, dst);
                    Log.i(TAG, "copied to " + RECOVERY_ZIP + " size=" + dst.length());

                    // ---- 2. 写 command ----
                    File cmd = new File(RECOVERY_CMD);
                    FileOutputStream fos = new FileOutputStream(cmd);
                    fos.write(("--update_package=" + RECOVERY_ZIP + "\n").getBytes("UTF-8"));
                    fos.flush();
                    fos.getFD().sync();
                    fos.close();
                    Log.i(TAG, "command written: " + cmd.length() + " bytes");

                    // ---- 2b. 写一个「已备好」标记到 App 私有目录，
                    //      电脑端用它确认 App 确实完成了拷贝+写 command。
                    //      （shell 读不到 /cache/recovery，但读得到 /sdcard）
                    try {
                        File ok = new File("/sdcard/_recovery_ready.txt");
                        FileOutputStream of = new FileOutputStream(ok);
                        of.write(("ready " + dst.length() + " " + cmd.length() + "\n")
                                .getBytes("UTF-8"));
                        of.flush();
                        ((FileOutputStream) of).getFD().sync();
                        of.close();
                        Log.i(TAG, "ready marker written");
                    } catch (Throwable t) {
                        Log.w(TAG, "ready marker failed", t);
                    }

                    // ---- 3. reboot recovery ----
                    if (doReboot) {
                        // ★ 2026-12-29：rebootToRecovery 现在返回 boolean。
                        //   失败时必须让调用方知道 —— 否则日志说「requested」
                        //   但设备根本没重启，排查方向会被带偏。
                        boolean rebooted = RecoveryUpdater.rebootToRecovery(appCtx);
                        if (rebooted) {
                            Log.i(TAG, "reboot to recovery requested");
                        } else {
                            Log.e(TAG, "reboot to recovery FAILED"
                                    + "（设备仍停在 Android，需电脑端 adb reboot recovery 兜底）");
                        }
                    } else {
                        Log.i(TAG, "command ready; caller will do 'adb reboot recovery'");
                    }
                } catch (Throwable t) {
                    Log.e(TAG, "install pkg failed", t);
                }
            }
        }).start();
    }

    private static void copyFile(File s, File d) throws Exception {
        InputStream in = new FileInputStream(s);
        OutputStream out = new FileOutputStream(d);
        byte[] buf = new byte[1 << 16];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
        out.flush();
        ((FileOutputStream) out).getFD().sync();
        out.close();
        in.close();
    }
}
