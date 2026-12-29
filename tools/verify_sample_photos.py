#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
样本照片检查 —— 保证仓库自带的测试素材一直可用。

素材来自原厂 framework-res，随仓库分发。
检查项：
  ① 三个样本都在
  ② 尺寸符合预期（两个竖构图 1404×1872，一个横构图 1872×1404）
  ③ 彩色那张确实是 RGB（带彩色 → 测转灰能力）
  ④ 另外两张是灰度
  ⑤ 全部能被 PIL 正常打开

用法：python3 tools/verify_sample_photos.py
"""
import os
import sys

try:
    from PIL import Image
    import numpy as np
except ImportError:
    print("缺少 PIL / numpy")
    sys.exit(2)

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SAMPLES = os.path.join(ROOT, 'assets', 'sample-photos')

EXPECT = {
    'stock-01-panda-ink.png':       ((1404, 1872), 'L'),
    'stock-02-universe-color.png':  ((1404, 1872), 'RGB'),
    'stock-03-panda-landscape.png': ((1872, 1404), 'L'),
}

PASS = []
FAIL = []


def check(desc, cond):
    (PASS if cond else FAIL).append(desc)


print('=== 样本照片检查 ===')
print(f'目录: {SAMPLES}')
print()

if not os.path.isdir(SAMPLES):
    print('❌ 样本目录不存在')
    sys.exit(1)

for name, (exp_size, exp_mode) in EXPECT.items():
    p = os.path.join(SAMPLES, name)
    if not os.path.exists(p):
        check(f'{name} 存在', False)
        print(f'  ❌ {name} 缺失')
        continue
    try:
        im = Image.open(p)
    except Exception as e:
        check(f'{name} 可打开', False)
        print(f'  ❌ {name} 打不开: {e}')
        continue

    check(f'{name} 尺寸 {exp_size[0]}×{exp_size[1]}', im.size == exp_size)
    check(f'{name} 模式 {exp_mode}', im.mode == exp_mode)
    print(f'  ✅ {name:36s} {im.size[0]}×{im.size[1]} mode={im.mode}')

# 彩色那张：确认蓝红通道有差异（真的带彩色），否则测不到转灰
p = os.path.join(SAMPLES, 'stock-02-universe-color.png')
if os.path.exists(p):
    a = np.array(Image.open(p).convert('RGB')).astype(int)
    diff = int(np.abs(a[:, :, 2] - a[:, :, 0]).max())
    check(f'彩色样本确实带彩色（蓝红最大差 > 20，实际 {diff}）', diff > 20)
    print(f'  ℹ️  彩色样本蓝红通道最大差 = {diff}')

# 目录里不能有多余文件（避免误塞个人照片）
extra = [f for f in os.listdir(SAMPLES)
         if f not in EXPECT and f != 'README.md']
check(f'目录无多余文件（发现 {extra}）', not extra)

print()
print('=' * 60)
for d in PASS:
    print(f'✅ {d}')
for d in FAIL:
    print(f'❌ {d}')
print('=' * 60)
print(f'结果：{len(PASS)} / {len(PASS) + len(FAIL)} 通过')
sys.exit(0 if not FAIL else 1)
