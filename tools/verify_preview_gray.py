#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
验证预览图是否符合 e-ink 息屏要求。

检查项：
  ① 尺寸 = 1404×1872
  ② 灰阶级数 ≤ 16（e-ink 只有 16 级灰）
  ③ 量化误差在容差内
  ④ 不是纯白 / 纯黑（画面有内容）

用法：python3 tools/verify_preview_gray.py <png路径>
"""
import sys

try:
    from PIL import Image
    import numpy as np
except ImportError:
    print("缺少 PIL / numpy")
    sys.exit(2)


def main(path):
    im = Image.open(path)
    W, H = im.size
    print(f"尺寸: {W}×{H}")

    a = np.array(im.convert('L')).astype(np.int32)
    levels = np.unique(a)
    n = len(levels)
    print(f"灰阶级数: {n}")

    # 量化到 16 级的误差
    q = np.round(a / 17.0) * 17.0
    q = np.clip(q, 0, 255)
    err = np.abs(a - q).max()
    print(f"16级量化最大误差: {err}")

    print(f"均值: {a.mean():.1f}  最小: {a.min()}  最大: {a.max()}")

    ok = True
    if (W, H) != (1404, 1872):
        print("❌ 尺寸不对（应为 1404×1872）")
        ok = False
    else:
        print("✅ 尺寸正确")

    if n > 16:
        print(f"❌ 灰阶级数 {n} > 16 —— 没做 16 级量化，e-ink 上会出现色阶断层")
        ok = False
    else:
        print("✅ 灰阶级数 ≤ 16")

    if err > 8:
        print(f"❌ 量化误差 {err} 过大")
        ok = False
    else:
        print("✅ 量化误差在容差内")

    if a.mean() > 250:
        print("❌ 画面几乎全白（可能是加载失败）")
        ok = False
    elif a.mean() < 5:
        print("❌ 画面几乎全黑（可能是加载失败）")
        ok = False
    else:
        print("✅ 画面有内容")

    print()
    print("结果：" + ("全部通过" if ok else "存在问题"))
    return 0 if ok else 1


if __name__ == '__main__':
    if len(sys.argv) < 2:
        print(__doc__)
        sys.exit(2)
    sys.exit(main(sys.argv[1]))
