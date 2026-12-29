#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
把用户照片处理成小米多看 Pro 息屏壁纸。

算法与 App 端 WallpaperSource.java 完全一致：
  1. EXIF 方向摆正
  2. 等比缩放到宽度 1404
  3. center-crop 到 1404×1872
  4. Rec.601 亮度转灰
  5. 16 级灰阶量化（step = 255/15 = 17）

用法：
  python3 tools/make_wallpaper.py <输入图> <输出PNG> [--crop top|center|low|bottom]
  --crop=top|center|low|bottom   裁切位置（默认 center）
"""
import sys
import os
from PIL import Image

TARGET_W = 1404
TARGET_H = 1872
GRAY_LEVELS = 16
STEP = 255 // (GRAY_LEVELS - 1)   # 17


def apply_exif(img):
    """按 EXIF 方向摆正（与 App 端 buildPhoto 同义）"""
    try:
        ex = img.getexif()
        o = ex.get(274, 1)
    except Exception:
        o = 1
    if o == 1:
        return img, 0, False, False
    if o == 2:
        return img.transpose(Image.FLIP_LEFT_RIGHT), 0, True, False
    if o == 3:
        return img.transpose(Image.ROTATE_180), 180, False, False
    if o == 4:
        return img.transpose(Image.FLIP_TOP_BOTTOM), 0, False, True
    if o == 5:
        return img.transpose(Image.ROTATE_270).transpose(Image.FLIP_LEFT_RIGHT), 270, True, False
    if o == 6:
        return img.transpose(Image.ROTATE_270), 270, False, False
    if o == 7:
        return img.transpose(Image.ROTATE_90).transpose(Image.FLIP_LEFT_RIGHT), 90, True, False
    if o == 8:
        return img.transpose(Image.ROTATE_90), 90, False, False
    return img, 0, False, False


def quantize_gray_l(img):
    """同上，但直接产出 L 模式（省内存）"""
    rgb = img.convert('RGB')
    w, h = rgb.size
    data = bytearray(w * h)
    i = 0
    for (r, g, b) in rgb.getdata():
        gray = (r * 77 + g * 150 + b * 29) >> 8
        q = (gray + STEP // 2) // STEP * STEP
        if q > 255:
            q = 255
        data[i] = q
        i += 1
    return Image.frombytes('L', (w, h), bytes(data))


def crop_and_quantize(src, mode='center', enhance_mode='none'):
    """按指定位置裁切并量化，返回 (灰度图, 裁切起点y, 原尺寸, 缩放尺寸)"""
    rot, deg, fh, fv = apply_exif(src)
    if deg:
        rot = rot.rotate(deg, expand=True)
    if fh:
        rot = rot.transpose(Image.FLIP_LEFT_RIGHT)
    if fv:
        rot = rot.transpose(Image.FLIP_TOP_BOTTOM)

    w, h = rot.size
    scale = TARGET_W / float(w)
    nw = TARGET_W
    nh = int(round(h * scale))
    scaled = rot.resize((nw, nh), Image.LANCZOS)

    if mode == 'top':
        y0 = 0
    elif mode == 'low':
        y0 = int(nh * 0.62)
    elif mode == 'bottom':
        y0 = nh - TARGET_H
    else:  # center
        y0 = (nh - TARGET_H) // 2
    y0 = max(0, min(y0, nh - TARGET_H))

    cropped = scaled.crop((0, y0, TARGET_W, y0 + TARGET_H))
    cropped = enhance(cropped, enhance_mode)
    return quantize_gray_l(cropped), y0, (w, h), (nw, nh)


def report(img, tag):
    import numpy as np
    a = np.array(img)
    levels = len(set(a.flatten().tolist()))
    print('  %-10s 灰阶级数=%d  均值=%.1f  唯一值=%s'
          % (tag, levels, a.mean(), sorted(set(a.flatten().tolist()))))
    return levels


def enhance(img, mode):
    """
    亮度/对比增强档位（2026-12-29 实测得出）。

    ★ 三个反直觉的坑，改之前先看：
      ① gamma < 1 是「把中调压暗」，不是提亮。
         真正提亮必须 gamma + 线性亮度系数一起用。
      ② 「提黑场」(lift) 会把暗部挤成一坨 ——
         实测灰阶级数从 16 掉到 8~11，阴影全糊，16 级 e-ink 上是灾难。
      ③ 亮度不是越高越好。gamma 0.35 + 亮 1.25 均值到 230，
         但高光爆掉 49%，天空和草地糊成一片白，人物反而陷进去。

    干净解 = 自动对比度 → 线性提亮 → 轻度 gamma
    """
    from PIL import ImageOps, ImageEnhance

    def auto(x):
        x = ImageOps.autocontrast(x, cutoff=1)
        return ImageOps.autocontrast(x, cutoff=0.5)

    def gam(x, g):
        return x.convert('L').point(lambda p: int(255 * ((p / 255) ** g)))

    if mode == 'none':
        return img
    if mode == 'bright':          # 实测：整体 187.7，对比 20.3，爆白 4.8%
        return gam(ImageEnhance.Brightness(auto(img)).enhance(1.50), 0.80)
    if mode == 'brightest':      # 实测：整体 206.0，对比 19.2，爆白 18.0%
        return gam(ImageEnhance.Brightness(auto(img)).enhance(1.70), 0.70)
    if mode == 'normal':         # 实测：整体 133.6，对比 16.5，爆白 1.2%
        return gam(auto(img), 0.85)
    raise ValueError('未知增强档位: %s' % mode)


def main():
    if len(sys.argv) < 3:
        print(__doc__)
        sys.exit(1)
    inp, outp = sys.argv[1], sys.argv[2]
    mode = 'center'
    enhance_mode = 'none'
    i = 3
    while i < len(sys.argv):
        a = sys.argv[i]
        if a.startswith('--crop='):
            mode = a.split('=', 1)[1]
        elif a.startswith('--enhance='):
            enhance_mode = a.split('=', 1)[1]
        elif a in ('--crop', '--enhance'):
            i += 1
            if i < len(sys.argv):
                if a == '--crop':
                    mode = sys.argv[i]
                else:
                    enhance_mode = sys.argv[i]
        i += 1

    src = Image.open(inp)
    print('输入: %s  %sx%s  EXIF方向=%s'
          % (os.path.basename(inp), src.width, src.height,
             src.getexif().get(274, 1)))
    if enhance_mode != 'none':
        print('增强档位: %s' % enhance_mode)
    g, y0, osize, ssize = crop_and_quantize(src, mode, enhance_mode)
    g.save(outp)
    print('输出: %s  %dx%d  裁切起点 y=%d（原 %sx%s → 缩放 %dx%d）'
          % (outp, g.width, g.height, y0, osize[0], osize[1], ssize[0], ssize[1]))
    report(g, '结果')
    # 左上角亮度评估（系统白色日期文字的可见性）
    import numpy as np
    a = np.array(g)
    corner = a[131:291, 81:351]   # 系统日期层占位（1404×1872 坐标）
    print('  左上角日期覆盖区 均值=%.1f  min=%d max=%d  → 白色日期文字%s'
          % (corner.mean(), corner.min(), corner.max(),
             '不可见（偏亮）' if corner.mean() > 140 else '可读'))
    # 细节清晰度（局部对比 RMS）
    d = np.diff(a.astype(float), axis=1)
    print('  局部对比 RMS %.2f  高光占比 %.2f%%'
          % (np.sqrt((d ** 2).mean()), (a >= 252).mean() * 100))


if __name__ == '__main__':
    main()
