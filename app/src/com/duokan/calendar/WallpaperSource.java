package com.duokan.calendar;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.media.ExifInterface;
import android.os.Environment;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 息屏壁纸来源解析（2026-12-29 新增，正式版 v1.0.0）。
 *
 * 支持两类壁纸：
 *   1. "calendar" 日历壁纸 —— 由 DarkCalendarBuilder 生成的黑底农历图（原有行为）
 *   2. "photo"   照片壁纸 —— 用户预先导入的图片，处理成 e-ink 友好的整屏图
 *
 * ★ 设计要点：开关在【生成壁纸的那一刻】读取状态
 *   （而不是在用户点开关的那一刻）。
 *
 *   这样「切换壁纸种类」天然是【重启时生效】的：
 *     手动重启路径  → StatusActivity → CalendarUpdater.run(SRC_MANUAL)
 *                   → RecoveryUpdater.prepareOnly → WallpaperSource.build()
 *     闹钟定时路径  → UpdateReceiver → CalendarUpdater.run(SRC_SCHEDULED)
 *                   → RecoveryUpdater.prepareOnly → WallpaperSource.build()
 *
 *   两条路径最终都汇聚到同一个 prepareOnly，所以只改一处就够，
 *   不会出现「手动生效、定时不生效」这种漏改。
 *
 * ★ 照片路径约定：
 *   /sdcard/MireaderWallpaper/     （目录下所有 .png/.jpg/.jpeg 视为可用壁纸）
 *   目录不存在 = 没有照片 → 回落到日历壁纸，不让设备变砖。
 */
public class WallpaperSource {

    private static final String TAG = "WallpaperSource";

    /** 照片目录名（放在外置存储根下） */
    public static final String PHOTO_DIR_NAME = "MireaderWallpaper";

    /** 支持的图片扩展名 */
    private static final String[] EXT = {".png", ".jpg", ".jpeg"};

    /**
     * e-ink 灰阶量化级数。
     *
     * ★ 为什么必须量化：屏幕只有 16 级灰，
     *   照片里连续的中间调（如 128、130、133）在 e-ink 上会显示成
     *   「色阶断层」（banding），看起来像一片片脏斑。
     *   主动量化到 16 级可以让显示效果接近原生照片壁纸。
     */
    public static final int GRAY_LEVELS = 16;

    /**
     * 按当前开关生成壁纸位图。
     *
     * @param ctx
     * @return 1404x1872 的整屏位图；失败返回 null
     */
    public static Bitmap build(Context ctx) {
        if (StateStore.isPhotoWallpaper(ctx)) {
            Bitmap b = buildPhoto(ctx);
            if (b != null) {
                Log.i(TAG, "build: photo mode, "
                        + StateStore.photoIndex(ctx) + " of "
                        + listPhotos(ctx).length);
                return b;
            }
            // 照片不可用时回落到日历 —— 保证不会因为开关指错而白屏/变砖
            Log.w(TAG, "photo mode but no usable photo, fallback to calendar");
        }
        // 日历壁纸同样要量化到 16 级灰。
        //
        // ★ 2026-12-29 实测发现并修复：
        //   原来日历路径直接返回 DarkCalendarBuilder.build(ctx)，
        //   **没有做 16 级量化** → 生成的 PNG 有 234 级灰，
        //   在只有 16 级灰阶的 e-ink 上会出现色阶断层（一片片脏斑）。
        //   照片路径有量化（buildPhoto 里调 quantizeGray），
        //   日历路径漏了 —— 而日历是正式版的默认路径。
        //   修复：两条路径统一走 quantizeGray。
        Bitmap cal = DarkCalendarBuilder.build(ctx);
        if (cal == null) return null;
        return quantizeGray(cal);
    }

    // -----------------------------------------------------------------
    // ★ 设计决策：不做壁纸轮播（2026-12-29 老大确认）
    //
    //   照片模式下，选定哪张，息屏就一直显示哪张，**不轮流**。
    //   与日历模式语义一致（当天内容固定，跨天才变）。
    //
    //   photoIndex 全仓库只有一个写入点：StatusActivity.pickNextPhoto()，
    //   即用户手动点「换一张」。更新链（CalendarUpdater / UpdateReceiver /
    //   StandbyCalendarService / NorebootUpdater）一律只读不写。
    //
    //   **不要**在更新链里给 photoIndex 自增 —— 那会让「手动选定」失效，
    //   两个语义互相冲突。
    //
    //   至于「每次熄屏都换一张」：分两种情况。
    //     · 重启链（正式版默认）：做不到。息屏图是编译进 framework-res
    //       的静态资源，换图必须改资源 + 重启。
    //     · 免重启链：理论上做得到（App 自建悬浮层，换 Bitmap 即可，
    //       不碰系统分区）。但该路线已于 2026-12-29 作废 ——
    //       两条平行 Surface 不参与系统合成，显示不等价。
    //       主线改走路线丙（LSPosed hook 系统原生 LunarCalendarView），
    //       接管系统自己那条链。轮播与否到那时再定。
    //       详见 docs/ROUTE-DECISION-2026-12-29.md
    // -----------------------------------------------------------------

    // -----------------------------------------------------------------
    // 照片壁纸
    // -----------------------------------------------------------------

    /** 照片目录 */
    public static File photoDir() {
        File sd = Environment.getExternalStorageDirectory();
        if (sd == null) return null;
        return new File(sd, PHOTO_DIR_NAME);
    }

    /**
     * 列出可用照片（已按文件名排序），返回文件名数组。
     *
     * 目录不存在或为空 → 返回长度 0 的数组（调用方要能容错）。
     */
    public static String[] listPhotos(Context ctx) {
        File dir = photoDir();
        if (dir == null || !dir.isDirectory()) {
            return new String[0];
        }
        File[] fs = dir.listFiles();
        if (fs == null) {
            return new String[0];
        }
        List<File> ok = new ArrayList<File>();
        for (File f : fs) {
            if (!f.isFile()) continue;
            String n = f.getName().toLowerCase();
            for (String e : EXT) {
                if (n.endsWith(e)) {
                    ok.add(f);
                    break;
                }
            }
        }
        Collections.sort(ok, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return a.getName().compareTo(b.getName());
            }
        });
        String[] out = new String[ok.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = ok.get(i).getName();
        }
        return out;
    }

    /** 当前选中的照片绝对路径；没有则 null */
    public static File currentPhotoFile(Context ctx) {
        String[] names = listPhotos(ctx);
        if (names.length == 0) return null;
        File dir = photoDir();
        int idx = StateStore.photoIndex(ctx);
        if (idx < 0) idx = 0;
        if (idx >= names.length) {
            // 索引越界（照片被删了）→ 取第一张，不要崩
            idx = 0;
        }
        return new File(dir, names[idx]);
    }

    /**
     * 读取照片并处理成整屏 e-ink 图。
     *
     * 处理链：
     *   decodeFile（按需降采样，避免 OOM）
     *     → 读 EXIF 方向并旋转（手机拍的竖图靠这个才正）
     *     → center-crop 铺满 1404x1872（保持比例，不拉伸变形）
     *     → 量化到 16 级灰
     */
    public static Bitmap buildPhoto(Context ctx) {
        File f = currentPhotoFile(ctx);
        if (f == null || !f.exists()) {
            Log.e(TAG, "current photo missing");
            return null;
        }
        try {
            // --- 1. 先算尺寸，必要时降采样 ---
            BitmapFactory.Options opt = new BitmapFactory.Options();
            opt.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), opt);
            int w = opt.outWidth;
            int h = opt.outHeight;
            if (w <= 0 || h <= 0) {
                Log.e(TAG, "decode bounds failed: " + f.getAbsolutePath());
                return null;
            }
            int sample = 1;
            while (w / sample > DarkCalendarBuilder.WIDTH * 2
                    || h / sample > DarkCalendarBuilder.HEIGHT * 2) {
                sample *= 2;
            }
            BitmapFactory.Options opt2 = new BitmapFactory.Options();
            opt2.inSampleSize = sample;
            opt2.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap src = BitmapFactory.decodeFile(f.getAbsolutePath(), opt2);
            if (src == null) {
                Log.e(TAG, "decode failed: " + f.getAbsolutePath());
                return null;
            }

            // --- 2. EXIF 方向 ---
            Bitmap rot = applyExifRotation(f, src);

            // --- 3. center-crop 铺满 ---
            Bitmap scaled = centerCrop(rot, DarkCalendarBuilder.WIDTH,
                    DarkCalendarBuilder.HEIGHT);

            // --- 4. 量化到 16 级灰 ---
            Bitmap q = quantizeGray(scaled);

            // 回收中间位图（q 是最终产物，不能回收）
            if (scaled != src && scaled != rot) {
                scaled.recycle();
            }
            if (rot != src) {
                rot.recycle();
            }
            src.recycle();
            return q;
        } catch (Throwable t) {
            Log.e(TAG, "buildPhoto failed", t);
            return null;
        }
    }

    /**
     * 按 EXIF 旋转照片；没有方向信息时原样返回。
     *
     * ★ 2026-12-29 补：原先只处理 ROTATE_90/180/270，
     *   漏了 TRANSPOSE(5) 和 TRANSVERSE(7) —— 这两个是「旋转 + 翻转」，
     *   某些相机和图片编辑工具会写。漏掉的话这类照片会上下颠倒。
     *   另外 FLIP_HORIZONTAL(2) / FLIP_VERTICAL(4) 也一并处理。
     */
    private static Bitmap applyExifRotation(File f, Bitmap src) {
        try {
            ExifInterface exif = new ExifInterface(f.getAbsolutePath());
            int orientation = exif.getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            float deg = 0f;
            boolean flipH = false;
            boolean flipV = false;
            switch (orientation) {
                case ExifInterface.ORIENTATION_ROTATE_90:
                    deg = 90f;
                    break;
                case ExifInterface.ORIENTATION_ROTATE_180:
                    deg = 180f;
                    break;
                case ExifInterface.ORIENTATION_ROTATE_270:
                    deg = 270f;
                    break;
                case ExifInterface.ORIENTATION_FLIP_HORIZONTAL:
                    flipH = true;
                    break;
                case ExifInterface.ORIENTATION_FLIP_VERTICAL:
                    flipV = true;
                    break;
                case ExifInterface.ORIENTATION_TRANSPOSE:
                    deg = 90f;
                    flipH = true;
                    break;
                case ExifInterface.ORIENTATION_TRANSVERSE:
                    deg = 270f;
                    flipH = true;
                    break;
                default:
                    return src;
            }
            Matrix m = new Matrix();
            if (flipH) {
                m.postScale(-1f, 1f);
                // 以位图中心做镜像，否则会翻转出界
                m.postTranslate(src.getWidth(), 0f);
            }
            if (flipV) {
                m.postScale(1f, -1f);
                m.postTranslate(0f, src.getHeight());
            }
            if (deg != 0f) {
                m.postRotate(deg);
            }
            Bitmap out = Bitmap.createBitmap(src, 0, 0,
                    src.getWidth(), src.getHeight(), m, true);
            return out;
        } catch (Throwable t) {
            // 读不了 EXIF 就按原图处理，不影响主流程
            Log.w(TAG, "exif read failed, use as-is: " + t);
            return src;
        }
    }

    /**
     * 等比缩放 + 居中裁切，铺满目标尺寸（cover 行为，不变形）。
     */
    static Bitmap centerCrop(Bitmap src, int outW, int outH) {
        int sw = src.getWidth();
        int sh = src.getHeight();
        if (sw <= 0 || sh <= 0) return src;
        float scale = Math.max(outW / (float) sw, outH / (float) sh);
        int scaledW = Math.max(outW, Math.round(sw * scale));
        int scaledH = Math.max(outH, Math.round(sh * scale));
        Bitmap scaled = Bitmap.createScaledBitmap(src, scaledW, scaledH, true);
        int x = (scaledW - outW) / 2;
        int y = (scaledH - outH) / 2;
        if (scaled == src) {
            scaled = src.copy(src.getConfig(), false);
        }
        Bitmap out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(out);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        cv.drawBitmap(scaled, -x, -y, p);
        return out;
    }

    /**
     * 量化到 16 级灰阶。
     *
     * 用 255/(L-1) 做步长把 [0,255] 映射到 [0,L-1]，
     * 这样最低灰不是 0（纯黑）而是最接近实际能显示的 16 级分布。
     */
    static Bitmap quantizeGray(Bitmap src) {
        int w = src.getWidth();
        int h = src.getHeight();
        int[] px = new int[w * h];
        src.getPixels(px, 0, w, 0, 0, w, h);
        int step = 255 / (GRAY_LEVELS - 1);
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            // 先转灰度（Rec.601 亮度）
            int g = (Color.red(c) * 77 + Color.green(c) * 150 + Color.blue(c) * 29) >> 8;
            int q = (g + step / 2) / step * step;
            if (q > 255) q = 255;
            px[i] = 0xFF000000 | (q << 16) | (q << 8) | q;
        }
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        out.setPixels(px, 0, w, 0, 0, w, h);
        return out;
    }

    /**
     * 把一张图写成整屏 PNG（供方案 A 塞进 framework-res）。
     *
     * @param ctx
     * @param name 文件名
     */
    public static File writeWallpaperPng(Context ctx, Bitmap bmp, String name)
            throws Exception {
        return DarkCalendarBuilder.writePng(ctx, bmp, name);
    }

    /** 供 UI 显示用：当前壁纸种类的中文名 */
    public static String typeLabel(Context ctx) {
        if (StateStore.isPhotoWallpaper(ctx)) {
            String[] n = listPhotos(ctx);
            if (n.length == 0) {
                return "照片（无照片，将回落到日历）";
            }
            int i = StateStore.photoIndex(ctx);
            if (i < 0 || i >= n.length) i = 0;
            return "照片：" + n[i];
        }
        return "日历";
    }
}
