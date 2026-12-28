#!/usr/bin/env python3
"""
build_ota_vdex.py —— 打包「替换 services.vdex」的 OTA 包（recovery 侧安装）

用途：把 patch_suspend_text_color.py 打好的 services.vdex 打成
      recovery 可安装的 OTA 包，用来修息屏日期文字「灰灰灰白」周期问题。

设计要点（都是本机实测踩出来的）：
  · 中转与备份都放 /cache（独立分区，不随 /system 重挂丢）
  · /system 原地覆盖，不净增文件
  · 失败可回滚（先备份原件，回滚包用同一套脚本反向拷回）
  · 回读 md5 写到 /cache/mib/ 并 chmod 777 —— Android 侧 uid1000 可读

recovery 侧硬约束（见 docs/PITFALLS.md）：
  · /system/bin/toybox 在 /system 未挂载时不存在
    → 必须先 mount("/system") 再 run_program
  · run_program 不经过 shell → 重定向/&&/管道全失效，只能用 cp/chmod/mkdir
  · mount() 可能返回空字符串，不能 assert
  · 结尾必须 unmount("/system")

用法:
    # 补丁包
    python3 build_ota_vdex.py services.patched.vdex ota_patch_vdex.zip

    # 回滚包（把原版写回）
    python3 build_ota_vdex.py --rollback services.vdex.orig ota_rollback_vdex.zip

环境变量:
    MIREADER_HOME   项目根目录（默认 ~/.hermes/mireader）
                    deps/ 需包含：
                      dump-kernel-reference.zip   （含 update-binary）
                      device-ota.pem              （设备 OTA 证书）
                      public-aosp-testkey.pem     （AOSP 公开测试密钥）
                    这三项都是签名材料，**不入库**，
                    参见 docs/SIGNING.md。
"""
import hashlib
import os
import struct
import subprocess
import sys
import tempfile
from pathlib import Path
from zipfile import ZipFile, ZIP_DEFLATED, ZipInfo, ZIP_STORED

HOME = Path(os.environ.get("MIREADER_HOME",
                           Path(os.path.expanduser("~/.hermes/mireader"))))
BASE = Path(os.environ.get("MIREADER_DEPS", HOME / "deps"))
REF = BASE / "dump-kernel-reference.zip"
CERT = BASE / "device-ota.pem"
KEY = BASE / "public-aosp-testkey.pem"

# 设备内目标路径
TGT_VDEX = "/system/framework/oat/arm/services.vdex"

# 备份/中转目录（持久 ext4，不是重启即清的 tmpfs）
CACHE = "/cache/mib"

# 设备代号断言（防止刷错机器）
DEVICE = "virgo-perf1"


def script_for(files, rollback=False):
    """files: [(设备内目标路径, 包内条目名), ...]"""
    lines = []
    lines.append('ui_print("MiBook: replace oat/vdex %s");' % ("ROLLBACK" if rollback else "PATCH"))
    lines.append('assert(getprop("ro.product.device") == "%s");' % DEVICE)
    lines.append('ui_print("Step0 mount system rw");')
    lines.append('assert(mount("ext4", "EMMC", "/dev/block/by-name/system", "/system") != "");')
    lines.append('run_program("/system/bin/toybox", "mkdir", "-p", "%s");' % CACHE)
    lines.append('ui_print("Step1 backup originals");')
    for tgt, entry in files:
        base = os.path.basename(tgt)
        lines.append('run_program("/system/bin/toybox", "cp", "%s", "%s/%s.original");' % (tgt, CACHE, base))
    lines.append('ui_print("Step2 copy new files");')
    for tgt, entry in files:
        base = os.path.basename(tgt)
        lines.append('assert(package_extract_file("%s", "%s/%s.new"));' % (entry, CACHE, base))
    lines.append('ui_print("Step3 install");')
    for tgt, entry in files:
        base = os.path.basename(tgt)
        src = ("%s/%s.original" % (CACHE, base)) if rollback else ("%s/%s.new" % (CACHE, base))
        lines.append('run_program("/system/bin/toybox", "cp", "%s", "%s");' % (src, tgt))
    lines.append('ui_print("Step4 fix perms");')
    for tgt, entry in files:
        lines.append('run_program("/system/bin/toybox", "chmod", "644", "%s");' % tgt)
        lines.append('run_program("/system/bin/toybox", "chown", "root:root", "%s");' % tgt)
    lines.append('run_program("/system/bin/toybox", "sync");')
    lines.append('ui_print("Step5 readback verify");')
    for tgt, entry in files:
        base = os.path.basename(tgt)
        lines.append('run_program("/system/bin/toybox", "md5sum", "%s");' % tgt)
        lines.append('run_program("/system/bin/toybox", "cp", "%s", "%s/after_%s");' % (tgt, CACHE, base))
        lines.append('run_program("/system/bin/toybox", "chmod", "777", "%s/after_%s");' % (CACHE, base))
        lines.append('run_program("/system/bin/toybox", "chmod", "777", "%s/%s.original");' % (CACHE, base))
    lines.append('ui_print("Step6 cleanup");')
    for tgt, entry in files:
        base = os.path.basename(tgt)
        lines.append('run_program("/system/bin/toybox", "rm", "-f", "%s/%s.new");' % (CACHE, base))
    lines.append('run_program("/system/bin/toybox", "sync");')
    lines.append('ui_print("Step7 unmount");')
    lines.append('unmount("/system");')
    lines.append('ui_print("MiBook: oat/vdex %s done");' % ("ROLLBACK done" if rollback else "PATCH done"))
    return "\n".join(lines) + "\n"


def run(*args):
    subprocess.run(args, check=True, stdout=subprocess.DEVNULL)


def build(output: Path, payloads, files, rollback=False):
    """payloads: [(包内条目名, 文件路径), ...]"""
    script = script_for(files, rollback=rollback)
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
            for entry, path in payloads:
                zi = ZipInfo(entry, date_time=(2026, 12, 29, 0, 0, 0))
                zi.compress_type = ZIP_STORED
                z.writestr(zi, Path(path).read_bytes())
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
        prefix = b"signed by MiBook oatpatch"
        comment_size = len(prefix) + len(signature) + 6
        comment = prefix + signature + struct.pack("<HHH", len(signature) + 6, 0xffff, comment_size)
        assert b"PK\x05\x06" not in comment
        output.write_bytes(raw[:-2] + struct.pack("<H", comment_size) + comment)
    output.with_suffix(".updater-script.txt").write_text(script)
    print(output, output.stat().st_size, "bytes",
          hashlib.sha256(output.read_bytes()).hexdigest()[:16])


if __name__ == "__main__":
    args = sys.argv[1:]
    if args and args[0] == "--rollback":
        out = Path(args[1])
        orig = Path(args[2])          # 原版 services.vdex
        build(out, [("services.vdex", orig)], [(TGT_VDEX, "services.vdex")], rollback=True)
    else:
        new = Path(args[0])           # 新版 services.vdex
        out = Path(args[1])           # 输出的 zip
        build(out, [("services.vdex", new)], [(TGT_VDEX, "services.vdex")], rollback=False)
