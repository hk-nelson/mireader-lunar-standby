package com.duokan.calendar;

import android.util.Log;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * 纯 Java 的 ZIP/APK 条目替换器（流式，不把整个文件读进内存）。
 *
 * 用途：把 /system/framework/framework-res.apk 里指定的若干 PNG 条目
 *      替换成新内容，输出一个新的 APK，其余条目原样拷贝。
 *
 * 关键点：
 *  - framework-res.apk 里绝大多数条目是 STORED（method=0），直接原样拷贝字节，
 *    不需要重新压缩，避免 CPU/内存开销。
 *  - 替换的条目用 STORED 写入（PNG 本身已压缩），并同步更新 CRC32 与 size。
 *  - resources.arsc 完全不碰，资源 ID 保持不变。
 */
public class ZipPatcher {

    private static final String TAG = "ZipPatcher";

    public static class Result {
        public int replaced = 0;
        public long outSize = 0;
        public StringBuilder log = new StringBuilder();
    }

    /**
     * @param src       源 APK
     * @param dst       输出 APK
     * @param replaceTo 需要替换的条目名 -> 新内容文件
     * @return 统计信息
     */
    public static Result patch(File src, File dst, java.util.Map<String, File> replaceTo) throws Exception {
        Result r = new Result();
        ZipFile zf = new ZipFile(src);
        OutputStream rawOut = new FileOutputStream(dst);
        // 保留 1MB 缓冲，71MB 文件不会占满堆
        BufferedOutputStream bos = new BufferedOutputStream(rawOut, 1 << 20);
        ZipOutputStream zos = new ZipOutputStream(bos);

        java.util.Enumeration<? extends ZipEntry> en = zf.entries();
        while (en.hasMoreElements()) {
            ZipEntry e = en.nextElement();
            String name = e.getName();

            File rep = replaceTo.get(name);
            if (rep != null) {
                // ---- 替换条目 ----
                byte[] data = readAll(rep);
                ZipEntry ne = new ZipEntry(name);
                ne.setMethod(ZipEntry.STORED);
                ne.setSize(data.length);
                ne.setCompressedSize(data.length);
                CRC32 crc = new CRC32();
                crc.update(data, 0, data.length);
                ne.setCrc(crc.getValue());
                ne.setTime(e.getTime());
                zos.putNextEntry(ne);
                zos.write(data);
                zos.closeEntry();
                r.replaced++;
                r.log.append("REPLACED ").append(name)
                        .append(" old=").append(e.getSize())
                        .append(" new=").append(data.length).append('\n');
                Log.i(TAG, "replaced " + name + " -> " + data.length + " bytes");
            } else if (!e.isDirectory()) {
                // ---- 原样拷贝：流式，不把大条目读进堆 ----
                ZipEntry ne = new ZipEntry(name);
                int method = e.getMethod();
                ne.setMethod(method);
                ne.setTime(e.getTime());
                if (method == ZipEntry.STORED) {
                    // STORED 必须预先知道 size / crc，否则 ZipOutputStream 报错
                    ne.setSize(e.getSize());
                    ne.setCompressedSize(e.getSize());
                    ne.setCrc(e.getCrc());
                }
                zos.putNextEntry(ne);
                copyStream(zf.getInputStream(e), zos);
                zos.closeEntry();
            } else {
                ZipEntry ne = new ZipEntry(name);
                ne.setMethod(e.getMethod());
                ne.setTime(e.getTime());
                zos.putNextEntry(ne);
                zos.closeEntry();
            }
        }
        zos.finish();
        zos.close();
        zf.close();
        r.outSize = dst.length();
        return r;
    }

    /** 流式拷贝，同时计算 CRC32（供 ZipOutputStream 使用）。 */
    private static void copyStream(InputStream in, OutputStream out) throws Exception {
        byte[] buf = new byte[1 << 16];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
        in.close();
    }

    private static byte[] readAll(File f) throws Exception {
        InputStream in = new FileInputStream(f);
        try {
            return readAll(in);
        } finally {
            in.close();
        }
    }

    private static byte[] readAll(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(1 << 16);
        byte[] buf = new byte[1 << 16];
        int n;
        while ((n = in.read(buf)) > 0) {
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }
}
