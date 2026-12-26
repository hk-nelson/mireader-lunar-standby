#!/usr/bin/env python3
"""
预制 OTA 更新包（设备端固定使用）。

与「把 framework-res 打包进 OTA」的做法不同：
  - OTA 包里**不含** framework-res.apk（71MB）
  - updater-script 改为从 /cache/recovery/mib/new_fr.apk 读取
  → OTA 包恒定不变（约 1.2MB），设备端只需生成/替换 framework-res

OTA 包用 AOSP **device** 密钥签名（公开测试密钥，见 docs/SIGNING.md）。

用法:
    python3 tools/build_ota.py <output.zip>

依赖:
    MIREADER_UPDATE_BINARY   update-binary 的路径（recovery 用的那个）
    MIREADER_DEVICE_CERT     device 证书 PEM
    MIREADER_DEVICE_KEY      device 私钥 PEM
"""
import hashlib
import os
import struct
import subprocess
import sys
import tempfile
from pathlib import Path
from zipfile import ZipFile, ZIP_DEFLATED, ZipInfo

SCRIPT = '''ui_print("MiBook: calendar standby update");
assert(getprop("ro.product.device") == "virgo-perf1");
ui_print("Step0 mount system rw");
assert(mount("ext4", "EMMC", "/dev/block/by-name/system", "/system") != "");
ui_print("Step1 prepare dir");
run_program("/system/bin/toybox", "mkdir", "-p", "/cache/recovery/mib");
ui_print("Step2 backup original framework-res");
run_program("/system/bin/toybox", "cp", "/system/framework/framework-res.apk", "/cache/recovery/mib/framework-res.original.apk");
ui_print("Step3 copy new framework-res from cache");
run_program("/system/bin/toybox", "cp", "/cache/recovery/mib/new_fr.apk", "/system/framework/framework-res.apk");
ui_print("Step4 fix perms");
run_program("/system/bin/toybox", "chmod", "644", "/system/framework/framework-res.apk");
run_program("/system/bin/toybox", "chown", "root:root", "/system/framework/framework-res.apk");
run_program("/system/bin/toybox", "sync");
ui_print("Step5 readback verify");
run_program("/system/bin/toybox", "md5sum", "/system/framework/framework-res.apk");
run_program("/system/bin/toybox", "cp", "/system/framework/framework-res.apk", "/cache/recovery/mib/after_fr.apk");
run_program("/system/bin/toybox", "chmod", "777", "/cache/recovery/mib/after_fr.apk");
ui_print("Step6 cleanup");
run_program("/system/bin/toybox", "rm", "-f", "/cache/recovery/mib/new_fr.apk");
run_program("/system/bin/toybox", "sync");
ui_print("Step7 unmount");
unmount("/system");
ui_print("MiBook: calendar standby updated");
'''


def _env(name, required=True):
    v = os.environ.get(name)
    if required and not v:
        raise SystemExit(f"!! 缺少环境变量 {name}（见 docs/SIGNING.md）")
    return v


def run(*args):
    subprocess.run(args, check=True, stdout=subprocess.DEVNULL)


def build(output: Path, update_binary: Path, cert: Path, key: Path):
    with ZipFile(update_binary) as z:
        updater = z.read("META-INF/com/google/android/update-binary")

    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=output.parent) as tmp:
        tmp = Path(tmp)
        unsigned = tmp / "unsigned.zip"
        with ZipFile(unsigned, "w", compression=ZIP_DEFLATED) as z:
            zi = ZipInfo("META-INF/com/google/android/update-binary",
                         date_time=(2026, 1, 1, 0, 0, 0))
            z.writestr(zi, updater)
            zi2 = ZipInfo("META-INF/com/google/android/updater-script",
                          date_time=(2026, 1, 1, 0, 0, 0))
            z.writestr(zi2, SCRIPT.encode("utf-8"))
            zi3 = ZipInfo("META-INF/com/android/otacert",
                          date_time=(2026, 1, 1, 0, 0, 0))
            z.writestr(zi3, cert.read_bytes())

        raw = unsigned.read_bytes()
        # Android recovery 的 OTA 签名格式：ZIP 尾部挂 CMS 签名
        assert raw[-22:-18] == b"PK\x05\x06" and raw[-2:] == b"\0\0"
        data = tmp / "signed-data"
        data.write_bytes(raw[:-2])
        sig = tmp / "signature.der"
        run("openssl", "cms", "-sign", "-binary", "-noattr", "-md", "sha1",
            "-in", str(data), "-signer", str(cert), "-inkey", str(key),
            "-outform", "DER", "-out", str(sig))
        run("openssl", "cms", "-verify", "-inform", "DER", "-binary", "-in", str(sig),
            "-content", str(data), "-noverify", "-out", "/dev/null")

        signature = sig.read_bytes()
        prefix = b"signed by MiBook cal"
        comment_size = len(prefix) + len(signature) + 6
        comment = prefix + signature + struct.pack("<HHH", len(signature) + 6, 0xffff, comment_size)
        assert b"PK\x05\x06" not in comment
        output.write_bytes(raw[:-2] + struct.pack("<H", comment_size) + comment)

    output.with_suffix(".updater-script.txt").write_text(SCRIPT)
    print(output, output.stat().st_size, "bytes",
          hashlib.sha256(output.read_bytes()).hexdigest()[:16])


if __name__ == "__main__":
    out = Path(sys.argv[1] if len(sys.argv) > 1 else "app/assets/ota_update.zip")
    build(out,
          Path(_env("MIREADER_UPDATE_BINARY")),
          Path(_env("MIREADER_DEVICE_CERT")),
          Path(_env("MIREADER_DEVICE_KEY")))
