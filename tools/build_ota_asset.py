#!/usr/bin/env python3
"""
重新打包 App assets 里的 ota_update.zip（recovery 安装包）。

★ 2026-12-27：updater-script 升级到 v4
   - 备份当前 framework-res 到 /cache/recovery/mib/framework-res.backup.apk（chmod 777，可取回）
   - 打印备份与安装后 md5，便于校验
   - 其余步骤与 v2/v3 相同（原地覆盖 /system/framework/framework-res.apk）

用法: build_ota_asset.py <updater-script.txt> <输出 ota_update.zip>
"""
import hashlib
import struct
import subprocess
import sys
import tempfile
from pathlib import Path
from zipfile import ZipFile, ZIP_DEFLATED, ZipInfo, ZIP_STORED

BASE = Path(os.environ.get("MIREADER_HOME", Path.home() / ".hermes/mireader"))
REF = BASE / "deps/dump-kernel-reference.zip"
CERT = BASE / "deps/device-ota.pem"
KEY = BASE / "deps/public-aosp-testkey.pem"


def run(*args):
    subprocess.run(args, check=True, stdout=subprocess.DEVNULL)


def build(script_path: Path, output: Path):
    script = script_path.read_text()
    with ZipFile(REF) as z:
        updater = z.read("META-INF/com/google/android/update-binary")
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=output.parent) as tmp:
        tmp = Path(tmp)
        unsigned = tmp / "unsigned.zip"
        with ZipFile(unsigned, "w", compression=ZIP_DEFLATED) as z:
            z.writestr("META-INF/com/google/android/update-binary", updater)
            z.writestr("META-INF/com/google/android/updater-script", script)
            z.writestr("META-INF/com/android/otacert", CERT.read_bytes())
        raw = unsigned.read_bytes()
        assert raw[-22:-18] == b"PK\x05\x06" and raw[-2:] == b"\0\0"
        data = tmp / "signed-data"
        data.write_bytes(raw[:-2])
        sig = tmp / "signature.der"
        run("openssl", "cms", "-sign", "-binary", "-noattr", "-md", "sha1",
            "-in", str(data), "-signer", str(CERT), "-inkey", str(KEY),
            "-outform", "DER", "-out", str(sig))
        run("openssl", "cms", "-verify", "-inform", "DER", "-binary", "-in", str(sig),
            "-content", str(data), "-noverify", "-out", "/dev/null")
        signature = sig.read_bytes()
        prefix = b"signed by MiBook ota4"
        comment_size = len(prefix) + len(signature) + 6
        comment = prefix + signature + struct.pack("<HHH", len(signature) + 6, 0xffff, comment_size)
        assert b"PK\x05\x06" not in comment
        output.write_bytes(raw[:-2] + struct.pack("<H", comment_size) + comment)
    print(output, hashlib.sha256(output.read_bytes()).hexdigest())


if __name__ == "__main__":
    import os
    build(Path(sys.argv[1]), Path(sys.argv[2]))
