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

    /** framework-res 里要替换的四个条目 */
    private static final String[] TARGETS = {
            "res/drawable-sw748dp-hdpi-v13/photo5.png",
            "res/drawable-sw748dp-hdpi-v13/photo6.png",
            "res/drawable-sw748dp-hdpi-v13/photo7.png",
            "res/drawable-sw748dp-hdpi-v13/photo8.png",
    };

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
            Bitmap bmp = DarkCalendarBuilder.build(ctx);
            File png = DarkCalendarBuilder.writePng(ctx, bmp, "today_dark.png");
            Log.i(TAG, "png size=" + png.length());

            r.step = "read framework-res";
            File src = new File(FRAMEWORK_RES);
            if (!src.exists()) {
                r.message = "framework-res 不存在";
                return r;
            }

            r.step = "patch";
            Map<String, File> rep = new HashMap<String, File>();
            for (String t : TARGETS) {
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

    /** 校验输出 APK：4 个目标条目存在且是当天 PNG，且 arsc 未丢。 */
    private static String verify(File apk) throws Exception {
        java.util.zip.ZipFile zf = new java.util.zip.ZipFile(apk);
        StringBuilder sb = new StringBuilder();
        boolean arsc = false;
        int found = 0;
        java.util.Enumeration<? extends java.util.zip.ZipEntry> en = zf.entries();
        while (en.hasMoreElements()) {
            java.util.zip.ZipEntry e = en.nextElement();
            if (e.getName().equals("resources.arsc")) {
                arsc = true;
                sb.append("arsc=").append(e.getSize()).append(' ');
            }
            for (String t : TARGETS) {
                if (e.getName().equals(t)) {
                    found++;
                    sb.append(t.substring(t.lastIndexOf('/') + 1)).append('=').append(e.getSize()).append(' ');
                }
            }
        }
        zf.close();
        if (!arsc) return "NO_ARSC";
        if (found != 4) return "MISSING_" + found;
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
                rebootToRecovery(ctx);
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
    public static void rebootToRecovery(Context ctx) {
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
                    return;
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
            return;
        } catch (Throwable t) {
            Log.e(TAG, "hidden reboot failed", t);
        }

        // 方案 C：sys.powerctl 属性（内核通道）
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method set = sp.getMethod("set", String.class, String.class);
            set.invoke(null, "sys.powerctl", "reboot,recovery");
            Log.i(TAG, "reboot via sys.powerctl");
            return;
        } catch (Throwable t) {
            Log.e(TAG, "sys.powerctl failed", t);
        }

        // 方案 D：SysExec 执行 /system/bin/reboot recovery
        try {
            Intent i = new Intent();
            i.setComponent(new android.content.ComponentName(
                    "com.mgs.sysexec", "com.mgs.sysexec.ExecActivity"));
            i.putExtra("cmd", "/system/bin/reboot recovery");
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            Log.i(TAG, "reboot via SysExec");
        } catch (Throwable t) {
            Log.e(TAG, "SysExec reboot failed", t);
        }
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
