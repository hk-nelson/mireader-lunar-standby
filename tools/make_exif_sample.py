#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
造 EXIF 方向测试样本。

Pillow 11.3 的 Exif API 不能直接改嵌套 IFD 且重新序列化，
这里手写最小 TIFF/EXIF 块（只含 Orientation + 必要的 IFD0 条目），
保证能被 Android ExifInterface 正确读取。

用法：
  python3 tools/make_exif_sample.py <输入图> <输出图> <orientation 1-8>
"""
import struct
import sys


def build_exif_block(orientation, make=b'ACME', model=b'Cam'):
    """构造 TIFF 头 + IFD0（Orientation + Make + Model），可选 ExifIFD（指向原图 EXIF 保留）"""

    def ifd_entry(tag, typ, count, value_bytes):
        return struct.pack('<HHI', tag, typ, count) + value_bytes

    # TIFF 头
    tiff = b'II'                      # 小端
    tiff += struct.pack('<H', 42)     # magic
    tiff += struct.pack('<I', 8)      # IFD0 偏移

    # IFD0 条目
    entries = []
    # Orientation (0x0112) SHORT count=1 → 值放在值区
    entries.append((0x0112, 3, 1, struct.pack('<H', orientation) + b'\x00\x00', 2))
    # Make (0x010F) ASCII
    mb = make + b'\x00'
    entries.append((0x010F, 2, len(mb), mb, 2))
    # Model (0x0110) ASCII
    mob = model + b'\x00'
    entries.append((0x0110, 2, len(mob), mob, 2))
    # ExifIFD pointer (0x8769) LONG → 指向 Exif 子 IFD
    entries.append((0x8769, 4, 1, struct.pack('<I', 0), 4))

    entries.sort(key=lambda e: e[0])
    n = len(entries)

    # 布局: [IFD0][值区][ExifIFD][Exif值区]
    ifd_size = 2 + n * 12 + 4
    val_off = 8 + ifd_size

    val_blob = b''
    fixed_entries = []
    for tag, typ, cnt, raw, _sz in entries:
        if tag == 0x8769:
            continue
        if len(raw) <= 4:
            fixed_entries.append((tag, typ, cnt, raw.ljust(4, b'\x00')))
        else:
            off = val_off + len(val_blob)
            fixed_entries.append((tag, typ, cnt, struct.pack('<I', off)))
            val_blob += raw
            if len(val_blob) % 2:
                val_blob += b'\x00'

    exif_ifd_off = val_off + len(val_blob)
    if exif_ifd_off % 2:
        exif_ifd_off += 1
        val_blob += b'\x00'

    # ExifIFD 里放一个 UserComment 占位 + 结束标记
    exif_entries = [
        (0x9286, 7, 8, struct.pack('<I', 0)),  # UserComment (placeholder)
    ]
    exif_n = len(exif_entries)
    exif_ifd_size = 2 + exif_n * 12 + 4
    exif_val_off = exif_ifd_off + exif_ifd_size
    exif_val = b'ASCII\x00\x00\x00Test'   # 8 bytes

    fixed_entries.append((0x8769, 4, 1, struct.pack('<I', exif_ifd_off)))
    fixed_entries.sort(key=lambda e: e[0])

    # 重新算（可能因新增 0x8769 改变了条目数）
    n = len(fixed_entries)
    ifd_size = 2 + n * 12 + 4
    val_off = 8 + ifd_size
    # 值区偏移需要重算 —— 简化：先固定值区再写
    val_blob2 = b''
    final_entries = []
    for tag, typ, cnt, raw in fixed_entries:
        if tag == 0x8769:
            final_entries.append((tag, typ, cnt, raw))
        elif len(raw) <= 4 and not raw.lstrip(b'\x00'):
            final_entries.append((tag, typ, cnt, raw))
        else:
            final_entries.append((tag, typ, cnt, raw))  # 占位，下面重填
    return None  # 下面用更简单可靠的实现


def build_exif_simple(orientation):
    """
    最小但合法的 EXIF：IFD0 只放 Orientation。
    值区只有 2 字节（SHORT 值），padding 到 4。
    """
    tiff = b'II' + struct.pack('<H', 42) + struct.pack('<I', 8)
    # 1 个条目
    ifd = struct.pack('<H', 1)
    ifd += struct.pack('<HHI', 0x0112, 3, 1)          # Orientation, SHORT, count=1
    ifd += struct.pack('<H', orientation) + b'\x00\x00'  # 值区（前2字节是值，后2字节padding）
    ifd += struct.pack('<I', 0)                        # next IFD = 0
    # 修正：orientation 值其实应该放在「值区」，但 SHORT count=1 且 ≤4字节时
    # 规范允许直接内联在值字段。这里内联。
    return tiff + ifd


def main():
    if len(sys.argv) < 4:
        print(__doc__)
        return 2
    src, dst, orientation = sys.argv[1], sys.argv[2], int(sys.argv[3])
    if orientation < 1 or orientation > 8:
        print('orientation 必须在 1~8')
        return 2

    with open(src, 'rb') as f:
        data = f.read()

    # 定位原 EXIF（APP1）
    marker = b'\xff\xe1'
    exif_start = data.find(marker)
    old_app1 = None
    if exif_start != -1:
        seg_len = struct.unpack('>H', data[exif_start + 2:exif_start + 4])[0]
        old_app1 = data[exif_start:exif_start + 2 + seg_len]

    # 新 APP1: 长度 = 2 + 6 + tiff长度
    tiff = build_exif_simple(orientation)
    payload = b'Exif\x00\x00' + tiff
    app1 = marker + struct.pack('>H', len(payload) + 2) + payload

    # 替换或插入
    if old_app1 is not None:
        idx = data.find(old_app1)
        data = data[:idx] + app1 + data[idx + len(old_app1):]
    else:
        # 插到 SOI 之后
        assert data[:2] == b'\xff\xd8', '不是 JPEG'
        data = data[:2] + app1 + data[2:]

    with open(dst, 'wb') as f:
        f.write(data)
    print(f'生成 {dst}  orientation={orientation}  ({len(app1)} 字节 APP1)')
    return 0


if __name__ == '__main__':
    sys.exit(main())
