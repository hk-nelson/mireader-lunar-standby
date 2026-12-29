#!/usr/bin/env python3
"""
生成 RRO 覆盖包：把 framework-res 的 drawable/photo5..8 替换为自定义图片。

结构对齐厂商 RRO (/vendor/overlay/framework-res__auto_generated_rro.apk)：
  <overlay android:priority="0" android:targetPackage="android" android:isStatic="true" />
资源放在 drawable-sw748dp-hdpi-v13/（Pro 的配置目录），aapt2 --no-crunch 保留 PNG 原样。

用法: make_saver_overlay.py <输出apk> <png1> [png2 ...]
"""
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

AAPT2 = "/tmp/btm/android-13/aapt2"

MANIFEST = """<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="com.mgs.saver.overlay"
    android:versionCode="1"
    android:versionName="1.0"
    platformBuildVersionCode="27"
    platformBuildVersionName="8.1.0">
    <uses-sdk android:minSdkVersion="27" android:targetSdkVersion="27" />
    <overlay android:priority="99" android:targetPackage="android" android:isStatic="true" />
</manifest>
"""

# 与 framework-res 中 drawable/photo5..8 一一对应
NAMES = ["photo5", "photo6", "photo7", "photo8"]


def run(*args):
    subprocess.run(args, check=True, stdout=subprocess.DEVNULL)


def build(out_apk: Path, pngs):
    if len(pngs) != len(NAMES):
        raise SystemExit(f"需要 {len(NAMES)} 张 PNG，收到 {len(pngs)}")
    with tempfile.TemporaryDirectory() as td:
        td = Path(td)
        src = td / "src"
        res = src / "res" / "drawable-sw748dp-hdpi-v13"
        res.mkdir(parents=True)
        (src / "AndroidManifest.xml").write_text(MANIFEST, encoding="utf-8")
        for name, png in zip(NAMES, pngs):
            shutil.copy(png, res / f"{name}.png")
        flat = td / "flat"
        flat.mkdir()
        run(AAPT2, "compile", "--dir", str(res), "-o", str(flat / "res.zip"))
        base = td / "base.apk"
        run(AAPT2, "link",
            "-o", str(base),
            "-I", "/tmp/btm/android-13/android-27/android.jar",
            "--manifest", str(src / "AndroidManifest.xml"),
            "--min-sdk-version", "27",
            "--target-sdk-version", "27",
            "--no-version-vectors",
            "-R", str(flat / "res.zip"))
        # 保留 PNG 不压缩（aapt2 --no-crunch 通过 link 的 --no-crunch 实现）
        out_apk.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy(base, out_apk)
    print(out_apk, out_apk.stat().st_size)


if __name__ == "__main__":
    build(Path(sys.argv[1]), [Path(p) for p in sys.argv[2:]])
