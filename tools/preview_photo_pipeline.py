#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
照片壁纸本地预演 —— 在插机之前先验一遍。

严格复刻 Java 侧 WallpaperSource 的处理链：
    EXIF 方向 → center-crop 1404×1872 → 量化 16 级灰
每一步都出图 + 出数，方便跟真机结果对照。

用法：python3 tools/preview_photo_pipeline.py <图片...> --outdir /tmp/xxx
"""
import os
import sys
import argparse

try:
    from PIL import Image
    import numpy as np
except ImportError:
    print("缺少 PIL / numpy")
    sys.exit(2)

W, H = 1404, 1872


def apply_exif_rotation(im):
    """复刻 WallpaperSource.applyExifRotation()"""
    ex = im.getexif() or {}
    o = ex.get(274, 1)
    deg, flipH, flipV = 0, False, False
    if o == 2:
        flipH = True
    elif o == 3:
        deg = 180
    elif o == 4:
        flipV = True
    elif o == 5:
        deg, flipH = 90, True
    elif o == 6:
        deg = 90
    elif o == 7:
        deg, flipV = 90, True
    elif o == 8:
        deg = 270
    return im.rotate(-deg, expand=True), o, (deg, flipH, flipV)


def center_crop(im, tw, th):
    """复刻 WallpaperSource.centerCrop()"""
    w, h = im.size
    scale = max(tw / w, th / h)
    nw, nh = max(tw, int(round(w * scale))), max(th, int(round(h * scale)))
    im2 = im.resize((nw, nh), Image.LANCZOS)
    left = (nw - tw) // 2
    top = (nh - th) // 2
    return im2.crop((left, top, left + tw, top + th)), (nw, nh)


def quantize_gray(im):
    """复刻 WallpaperSource.quantizeGray() —— 16 级灰"""
    a = np.array(im.convert('L')).astype(np.float32)
    q = np.round(a / 17.0) * 17.0
    q = np.clip(q, 0, 255).astype(np.uint8)
    return Image.fromarray(q)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('images', nargs='+')
    ap.add_argument('--outdir', default='/tmp/mireader_photo_preview')
    args = ap.parse_args()

    os.makedirs(args.outdir, exist_ok=True)
    base = os.path.basename(args.outdir.rstrip('/'))
    allok = True

    for path in args.images:
        name = os.path.basename(path)
        print(f"\n=== {name} ===")
        try:
            im = Image.open(path)
        except Exception as e:
            print(f"  ❌ 打不开: {e}")
            allok = False
            continue

        w, h = im.size
        ex = im.getexif() or {}
        print(f"  原图: {w}×{h}  EXIF方向={ex.get(274, 1)}  mode={im.mode}")

        rot, o, (deg, fh, fv) = apply_exif_rotation(im)
        print(f"  旋转后: {rot.size[0]}×{rot.size[1]}  (deg={deg} flipH={fh} flipV={fv})")

        crop, scaled = center_crop(rot, W, H)
        print(f"  缩放: {scaled[0]}×{scaled[1]}  → 裁切: {crop.size[0]}×{crop.size[1]}")

        q = quantize_gray(crop)
        a = np.array(q)
        levels = np.unique(a)
        err = np.abs(a.astype(np.float32) -
                     np.clip(np.round(a / 17.0) * 17.0, 0, 255)).max()
        print(f"  量化: 灰阶级数={len(levels)}  最大误差={err}  均值={a.mean():.1f}")

        out = os.path.join(args.outdir, os.path.splitext(name)[0] + '.png')
        q.save(out)

        ok = True
        if crop.size != (W, H):
            print("  ❌ 尺寸不对"); ok = False
        if len(levels) > 16:
            print("  ❌ 灰阶级数超 16"); ok = False
        if err > 8:
            print("  ❌ 量化误差过大"); ok = False
        if a.mean() > 250 or a.mean() < 5:
            print("  ❌ 画面几乎全白或全黑"); ok = False
        if ok:
            print(f"  ✅ 通过 → {out}")
        else:
            allok = False

    print()
    print("结果：" + ("全部通过" if allok else "存在问题"))
    return 0 if allok else 1


if __name__ == '__main__':
    sys.exit(main())
