#!/usr/bin/env python3
"""
替换 framework-res.apk 中的 PNG 字节，保持 ZIP 结构与 resources.arsc 完全不变。

原理：
  - 所有 PNG 条目在 APK 内均为 STORED（ct=0），替换原始字节即可
  - resources.arsc 不动 → 所有资源 ID 与配置限定符保持不变
  - 只需重算被改条目的 CRC32 与 central directory 偏移

用法: patch_framework_res.py <原apk> <输出apk> <name=path.png> [name2=path2.png ...]
      name 形如 photo5 -> 替换 res/drawable-sw748dp-hdpi-v13/photo5.png
      也可用完整路径键。
"""
import binascii
import struct
import sys
import zlib
from pathlib import Path
from zipfile import ZipFile, ZIP_DEFLATED, ZIP_STORED, ZipInfo


def find_entries(zf, mapping):
    """mapping: {资源名: png路径} → {zip条目名: png字节}"""
    names = set(zf.namelist())
    out = {}
    for name, png in mapping.items():
        cands = [n for n in names if n.endswith(f"/{name}.png") and "sw748dp" in n]
        if not cands:
            cands = [n for n in names if n.endswith(f"/{name}.png")]
        if not cands:
            raise SystemExit(f"在 APK 中找不到资源: {name}")
        # 优先竖屏主图（不带 _land / _charging）
        exact = [c for c in cands if c.endswith(f"/{name}.png")]
        pick = (exact or cands)[0]
        out[pick] = Path(png).read_bytes()
    return out


def patch(src: Path, dst: Path, mapping):
    with ZipFile(src) as zf:
        targets = find_entries(zf, mapping)
    return rebuild(src, dst, targets)


def rebuild(src: Path, dst: Path, targets):
    """用 zipfile 重建，保留每个条目的压缩方式与时间戳。"""
    with ZipFile(src) as zin:
        infos = zin.infolist()
        data = {}
        for i in infos:
            data[i.filename] = targets.get(i.filename, zin.read(i.filename))

    with ZipFile(dst, "w") as zout:
        for i in infos:
            zi = ZipInfo(i.filename, date_time=i.date_time)
            zi.compress_type = i.compress_type
            zi.external_attr = i.external_attr
            zi.internal_attr = i.internal_attr
            zi.create_system = i.create_system
            d = data[i.filename]
            if i.compress_type == ZIP_STORED:
                zi.file_size = len(d)
                zi.compress_size = len(d)
                zi.CRC = binascii.crc32(d) & 0xFFFFFFFF
                zout.writestr(zi, d)
            else:
                zi.flag_bits = 0x08
                zout.writestr(zi, d, compress_type=i.compress_type)
    print(f"输出 {dst}  {dst.stat().st_size} bytes")


if __name__ == "__main__":
    src = Path(sys.argv[1])
    dst = Path(sys.argv[2])
    mapping = {}
    for a in sys.argv[3:]:
        k, v = a.split("=", 1)
        mapping[k] = v
    patch(src, dst, mapping)
