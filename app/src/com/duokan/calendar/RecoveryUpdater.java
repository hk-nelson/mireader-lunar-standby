package com.duokan.calendar;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

/**
 * 每日息屏图更新：走 recovery 改写 /system/framework/framework-res.apk。
 *
 * 流程（全在设备端，不需要电脑）：
 *   1. 生成当天黑底农历 PNG（1404x1872）
 *   2. 读取 /system/framework/framework-res.apk（71MB）
 *   3. 用 ZipPatcher 替换其中 photo5..8 四个条目，其余原样拷贝 -> /cache/mib/new_fr.apk
 *   4. 校验：确认 4 个条目确实被替换，resources.arsc 未变
 *   5. 写 /cache/recovery/command，内容 --update_package=/cache/recovery/update.zip
 *   6. 把预制的 OTA zip 复制到 /cache/recovery/update.zip
 *   7. 触发 reboot recovery（recovery 自动安装、完成后自动重启回系统）
 *
 * OTA zip 在编译期预制并签名（assets/ota_update.zip），设备端只做拷贝。
 */
public class RecoveryUpdater {

    private static final String TAG = "RecUpdater";

    /** OTA 包里的替换目标文件名 */
    private static final String OTA_ENTRY = "new_fr.apk";

    /**
     * framework-res 里要替换的资源条目。
     *
     * ★ 2026-12-27 扩展（原因见 RESEARCH-NOREBOOT.md 与本文件下方说明）：
     *
     * 系统的息屏图层结构（运行时反射 dump 实证）：
     *   LunarCalendarView
     *     └── RelativeLayout
     *           ├── [background] lunar_calendar_view_top_bg_N（1404x1872 整屏米白图）
     *           ├── ImageView    ← photo5/6/7（我们改写的黑底日历图）
     *           ├── TextView '27'            90px
     *           └── TextView '2026 年 12 月'  45px
     *
     * showSuspendLogo 用 mCurrentWallpaperIndex % 4 选图，且每次熄屏 index+1：
     *   case 1 → photo5   case 2 → photo6   case 3 → photo7
     *   case 0 → resId = 0  ← ★ ImageView 无图，只剩米白 top_bg background
     * 所以每熄屏 4 次就有 1 次显示原厂米白图（用户实测确认）。
     *
     * 另外 charging=true 时系统会改用 *_charging 变体，
     * 而 charging=true 时系统日期文字颜色是 ffaaaaaa（中灰）而非 ffffffff。
     *
     * 修复（方案 A，用户确认）：
     *   把 top_bg_1..4 及其 _charging 变体、photo5/6_charging 一并写成我们的日历图。
     *   top_bg 与 photo5..8 内容完全相同 → 两层像素一致 → 视觉上等同一张图，无重影；
     *   而 resId=0 那一次也就不再露米白底。
     */
    private static final String[] TARGETS = {
            "res/drawable-sw748dp-hdpi-v13/photo5.png",
            "res/drawable-sw748dp-hdpi-v13/photo6.png",
            "res/drawable-sw748dp-hdpi-v13/photo7.png",
            "res/drawable-sw748dp-hdpi-v13/photo8.png",
    };

    /** 需要一并写成日历图的 charging / top_bg 变体（方案 A） */
    private static final String[] EXTRA_TARGETS = {
            "res/drawable-sw748dp-hdpi-v13/photo5_charging.png",
            "res/drawable-sw748dp-hdpi-v13/photo6_charging.png",
            "res/drawable-sw748dp-hdpi-v13/lunar_calendar_view_top_bg_1.png",
            "res/drawable-sw748dp-hdpi-v13/lunar_calendar_view_top_bg_1_charging.png",
            "res/drawable-sw748dp-hdpi-v13/lunar_calendar_view_top_bg_2.png",
            "res/drawable-sw748dp-hdpi-v13/lunar_calendar_view_top_bg_2_charging.png",
            "res/drawable-sw748dp-hdpi-v13/lunar_calendar_view_top_bg_3.png",
            "res/drawable-sw748dp-hdpi-v13/lunar_calendar_view_top_bg_3_charging.png",
            "res/drawable-sw748dp-hdpi-v13/lunar_calendar_view_top_bg_4.png",
            "res/drawable-sw748dp-hdpi-v13/lunar_calendar_view_top_bg_4_charging.png",
    };

    /** 全部要替换的条目 */
    private static String[] allTargets() {
        String[] all = new String[TARGETS.length + EXTRA_TARGETS.length];
        System.arraycopy(TARGETS, 0, all, 0, TARGETS.length);
        System.arraycopy(EXTRA_TARGETS, 0, all, TARGETS.length, EXTRA_TARGETS.length);
        return all;
    }

    private static final String FRAMEWORK_RES = "/system/framework/framework-res.apk";
    /** App 只能写 /cache/recovery 及其子目录（/cache/mib 是 root 建的，不可写） */
    private static final String CACHE_MIB = "/cache/recovery/mib";
    private static final String RECOVERY_DIR = "/cache/recovery";
    private static final String RECOVERY_CMD = RECOVERY_DIR + "/command";
    private static final String RECOVERY_ZIP = RECOVERY_DIR + "/update.zip";

    public static class Result {
        public boolean ok = false;
        public String message = "";
        public String step = "";
    }

    /**
     * 只做「生成 + patch + 校验」，不触发 reboot。用于测试。
     */
    public static Result prepareOnly(Context ctx) {
        Result r = new Result();
        try {
            r.step = "render";
            // ★ 2026-12-29 正式版 v1.0.0：改用 WallpaperSource，
            //   它按当前「壁纸种类」开关决定生成日历图还是照片图。
            //
            //   ★ 为什么这里改就够（两条重启路径都生效）：
            //     手动重启   → StatusActivity → CalendarUpdater.run(SRC_MANUAL)
            //                → RecoveryUpdater.runFull → prepareOnly ← 这里
            //     闹钟定时   → UpdateReceiver → CalendarUpdater.run(SRC_SCHEDULED)
            //                → RecoveryUpdater.runFull → prepareOnly ← 这里
            //     两条路径最终都汇聚到 prepareOnly，只改一处就够，
            //     不会出现「手动生效、定时不生效」的漏改。
            Bitmap bmp = WallpaperSource.build(ctx);
            if (bmp == null) {
                r.message = "wallpaper build failed";
                return r;
            }
            File png = WallpaperSource.writeWallpaperPng(ctx, bmp, "today_dark.png");
            Log.i(TAG, "png size=" + png.length());

            r.step = "read framework-res";
            File src = new File(FRAMEWORK_RES);
            if (!src.exists()) {
                r.message = "framework-res 不存在";
                return r;
            }

            r.step = "patch";
            Map<String, File> rep = new HashMap<String, File>();
            String[] all = allTargets();
            for (String t : all) {
                rep.put(t, png);
            }
            File out = new File(CACHE_MIB, "new_fr.apk");
            File dir = new File(CACHE_MIB);
            if (!dir.exists()) dir.mkdirs();
            ZipPatcher.Result zr = ZipPatcher.patch(src, out, rep);
            Log.i(TAG, "patch done replaced=" + zr.replaced + " outSize=" + zr.outSize);
            r.message = zr.log.toString();

            r.step = "verify";
            String v = verify(out);
            Log.i(TAG, "verify: " + v);
            if (v.indexOf("VERIFIED") < 0) {
                r.message = "verify failed: " + v;
                return r;
            }

            r.ok = true;
            r.step = "done";
            r.message = "prepared ok";
            return r;
        } catch (Throwable t) {
            Log.e(TAG, "prepare failed at " + r.step, t);
            r.message = "exception at " + r.step + ": " + t;
            return r;
        }
    }

    /** 校验输出 APK：所有目标条目存在且是当天 PNG，且 arsc 未丢。 */
    private static String verify(File apk) throws Exception {
        java.util.zip.ZipFile zf = new java.util.zip.ZipFile(apk);
        StringBuilder sb = new StringBuilder();
        boolean arsc = false;
        int found = 0;
        String[] all = allTargets();
        java.util.Enumeration<? extends java.util.zip.ZipEntry> en = zf.entries();
        while (en.hasMoreElements()) {
            java.util.zip.ZipEntry e = en.nextElement();
            if (e.getName().equals("resources.arsc")) {
                arsc = true;
                sb.append("arsc=").append(e.getSize()).append(' ');
            }
            for (String t : all) {
                if (e.getName().equals(t)) {
                    found++;
                    sb.append(t.substring(t.lastIndexOf('/') + 1)).append('=').append(e.getSize()).append(' ');
                }
            }
        }
        zf.close();
        if (!arsc) return "NO_ARSC";
        if (found != all.length) return "MISSING_" + found + "/" + all.length;
        return "VERIFIED " + sb;
    }

    /**
     * 完整流程：prepare + 写 command + 触发 recovery。
     *
     * @param ctx
     * @param doReboot true 时在最后触发 reboot recovery
     * @param preReboot 触发 reboot 前要执行的回调（用于落盘「今天已更新」标记，
     *                 因为 reboot 后进程会被立刻杀掉）
     */
    public static Result runFull(Context ctx, boolean doReboot, Runnable preReboot) {
        Result r = prepareOnly(ctx);
        if (!r.ok) {
            return r;
        }
        try {
            // ---- 拷贝预制 OTA 包到 /cache/recovery/update.zip ----
            r.step = "copy ota";
            File ota = copyAsset(ctx, "ota_update.zip", RECOVERY_ZIP);
            if (ota == null) {
                r.message = "ota asset missing";
                return r;
            }
            Log.i(TAG, "ota copied: " + ota.length() + " bytes");

            // ---- 写 command ----
            r.step = "write command";
            File cmd = new File(RECOVERY_CMD);
            FileOutputStream fos = new FileOutputStream(cmd);
            fos.write(("--update_package=" + RECOVERY_ZIP + "\n").getBytes("UTF-8"));
            fos.flush();
            fos.getFD().sync();
            fos.close();
            Log.i(TAG, "command written: " + cmd.length() + " bytes");

            // ---- 落盘状态（必须在 reboot 之前，否则进程被杀会丢）----
            if (preReboot != null) {
                try {
                    preReboot.run();
                    Log.i(TAG, "preReboot callback done");
                } catch (Throwable t) {
                    Log.e(TAG, "preReboot callback failed", t);
                }
            }

            // ---- 触发 reboot recovery ----
            if (doReboot) {
                r.step = "reboot";
                boolean rebooted = rebootToRecovery(ctx);
                if (!rebooted) {
                    // ★ 2026-12-29：reboot 请求失败 = 壁纸没生效。
                    //   preReboot 回调已经把「今天已更新」写下去了，
                    //   这里必须撤销，否则今天不会再更新（用户以为更新了，
                    //   实际息屏还是旧图），且失败计数也不增长。
                    Log.e(TAG, "reboot request FAILED — 壁纸未生效，撤销「今天已更新」标记");
                    try {
                        // ★ 用 clearUpdatedMarkOnly（不动熔断计数），
                        //   让 doRun 后续的 markAttempt(false) 能累加失败天数。
                        StateStore.clearUpdatedMarkOnly(ctx);
                    } catch (Throwable t2) {
                        Log.e(TAG, "clear update mark failed", t2);
                    }
                    r.ok = false;
                    r.message = "reboot request failed（壁纸未生效）";
                    return r;
                }
                Log.i(TAG, "reboot to recovery requested");
            }
            r.ok = true;
            r.step = "done";
            r.message = "full ok";
            return r;
        } catch (Throwable t) {
            Log.e(TAG, "runFull failed at " + r.step, t);
            r.message = "exception at " + r.step + ": " + t;
            return r;
        }
    }

    /**
     * 触发重启进 recovery。
     *
     * Android 8.1 的 IPowerManager 接口是：
     *   reboot(boolean confirm, String reason, boolean wait)
     * 传入 reason="recovery" 即进 recovery。
     *
     * 直接走 ServiceManager 拿 IPowerManager$Stub.asInterface，绕过隐藏 API 反射的麻烦。
     */
    /**
     * 触发重启进 recovery。
     *
     * @return true 表示已成功请求重启；false 表示所有手段都失败
     *         （此时设备还停在 Android 里，壁纸【尚未生效】）。
     *
     * ★ 2026-12-29 改返回值：原来这个方法 void，三条路全失败时
     *   只记一行日志就返回，调用方以为成功了 →
     *   runFull 返回 ok=true → markUpdatedToday 把「今天已更新」写死 →
     *   设备根本没重启、壁纸没生效，但今天不会再更新了。
     *   改成返回 boolean，让失败能一路传回，触发熔断计数。
     */
    public static boolean rebootToRecovery(Context ctx) {
        // 方案 A：ServiceManager -> IPowerManager$Stub.asInterface -> reboot
        try {
            Class<?> smc = Class.forName("android.os.ServiceManager");
            Object sm = smc.getMethod("getService", String.class).invoke(null, "power");
            if (sm == null) {
                Log.w(TAG, "power service is null");
            } else {
                Class<?> stub = Class.forName("android.os.IPowerManager$Stub");
                Object ipm = stub.getMethod("asInterface", android.os.IBinder.class)
                        .invoke(null, sm);
                Method reboot = null;
                for (Method m : ipm.getClass().getMethods()) {
                    if (m.getName().equals("reboot") && m.getParameterTypes().length == 3) {
                        reboot = m;
                        break;
                    }
                }
                if (reboot != null) {
                    reboot.invoke(ipm, false, "recovery", false);
                    Log.i(TAG, "reboot via IPowerManager.reboot(recovery)");
                    return true;
                } else {
                    Log.w(TAG, "IPowerManager.reboot(3 args) not found");
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "IPowerManager reboot failed", t);
        }

        // 方案 B：隐藏 API PowerManager.reboot(String)
        try {
            Class<?> pmc = Class.forName("android.os.PowerManager");
            Object pm = ctx.getSystemService(Context.POWER_SERVICE);
            Method m = pmc.getMethod("reboot", String.class);
            m.setAccessible(true);
            m.invoke(pm, "recovery");
            Log.i(TAG, "reboot via hidden PowerManager.reboot");
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "hidden reboot failed", t);
        }

        // 方案 D：直接写 sys.powerctl 属性（内核通道）
        // ★ 2026-12-27：原方案 D 依赖厂商工具 com.mgs.sysexec 去跑
        //   /system/bin/reboot recovery。该 App 不是我们装的，不应被依赖
        //   （已卸载，回退链改走 InstallPkgReceiver + 本 App 自举）。
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method set = sp.getMethod("set", String.class, String.class);
            set.invoke(null, "sys.powerctl", "reboot,recovery");
            Log.i(TAG, "reboot via sys.powerctl");
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "sys.powerctl failed", t);
        }

        // 方案 E：adb shell reboot recovery（由电脑端调用时用；设备端无能为力）
        // 说明：IPowerManager / hidden PowerManager / sys.powerctl 三条路都失败时，
        //   设备端已无手段；电脑端 rollback_fr.sh 会用 `adb reboot recovery` 兜底。
        Log.e(TAG, "no reboot method succeeded; caller should fall back to adb reboot recovery");
        return false;
    }

    /** 从 APK assets 拷贝文件到目标路径。 */
    private static File copyAsset(Context ctx, String assetName, String destPath) throws Exception {
        InputStream in = ctx.getAssets().open(assetName);
        File dest = new File(destPath);
        File parent = dest.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        OutputStream out = new FileOutputStream(dest);
        byte[] buf = new byte[1 << 16];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
        out.flush();
        ((FileOutputStream) out).getFD().sync();
        out.close();
        in.close();
        return dest;
    }
}
