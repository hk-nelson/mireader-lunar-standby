#!/usr/bin/env python3
"""抓真实息屏暗帧（e-ink 专用）。

用法: grab_dark_frame.py <输出前缀> [重试次数]

原理
----
e-ink 熄屏后 screencap 只能拿到全黑 framebuffer；
screenrecord 走 SurfaceFlinger 合成器，能抓到真实息屏画面。
但时序很难命中：
  - 熄屏必须发生在 screenrecord 真正开始录制之后
  - 熄屏那一瞬间 e-ink 才产生新帧，之后画面静止 → 编码器不再输出帧

所以必须多次重试，直到抓到 mean<100 的暗帧（亮屏帧 mean≈235）。

★ 熄屏用 `input keyevent 26`（KEYCODE_POWER 的数字码），
  不用 KEYCODE_POWER 名字 —— 2026-12-27 实测这台设备上
  KEYCODE_POWER 按了没反应（mWakefulness 仍是 Awake），26 才真的熄屏。
  熄屏没生效 → e-ink 不刷新 → 抓到的全是亮屏帧。

★ 只能抓到「App 悬浮层」模式（免重启路线）的暗帧。
  方案 A 模式下系统的 SuspendLogo 内容不进 screenrecord 合成输出，
  反复重试也抓不到 —— 这不代表方案 A 有问题，
  方案 A 的真实息屏效果需另行验证（framework-res 资源比对 / 用户肉眼验收）。
"""
import subprocess, time, os, shutil, glob, sys
import numpy as np
from PIL import Image

D = os.environ.get("MIREADER_SER", "CHANGE_ME_ADB_SERIAL")


def sh(cmd):
    return subprocess.run(["adb", "-s", D, "shell", cmd],
                          capture_output=True, text=True).stdout


def ensure_awake():
    st = sh("dumpsys power")
    if "mWakefulness=Asleep" in st:
        sh("input keyevent KEYCODE_WAKEUP")
        time.sleep(2)


def grab(out, fr):
    sh("rm -f /data/local/tmp/x.mp4")
    p = subprocess.Popen(["adb", "-s", D, "shell",
                           "screenrecord --time-limit 20 --size 1404x1872 "
                           "--bit-rate 20000000 /data/local/tmp/x.mp4"],
                          stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    time.sleep(6)          # 给 screenrecord 足够时间真正开始录
    sh("input keyevent 26")   # 熄屏
    time.sleep(8)
    p.wait()
    subprocess.run(["adb", "-s", D, "pull", "/data/local/tmp/x.mp4", out],
                   capture_output=True)
    if not os.path.exists(out):
        return None
    if os.path.isdir(fr):
        shutil.rmtree(fr)
    os.makedirs(fr)
    subprocess.run(["ffmpeg", "-y", "-i", out, "-vf", "fps=4", fr + "/f%03d.png"],
                   capture_output=True)
    return sorted(glob.glob(fr + "/*.png"))


if __name__ == "__main__":
    tag = sys.argv[1] if len(sys.argv) > 1 else "x"
    tries = int(sys.argv[2]) if len(sys.argv) > 2 else 5
    mp4 = "/tmp/%s.mp4" % tag
    fr = "/tmp/%s_f" % tag

    for attempt in range(tries):
        ensure_awake()
        frames = grab(mp4, fr)
        if not frames:
            print("尝试%d: 拉取失败" % attempt)
            continue
        darks = []
        for f in frames:
            m = np.array(Image.open(f).convert("L")).mean()
            if m < 100:
                darks.append((f, m))
        print("尝试%d: 帧数=%d 暗帧=%d" % (attempt, len(frames), len(darks)))
        if darks:
            print("  ★ 暗帧: %s" % [(os.path.basename(f), round(m, 2))
                                    for f, m in darks[:3]])
            print("  视频: %s" % mp4)
            print("  帧目录: %s" % fr)
            # 存一张最暗的做代表
            best = min(darks, key=lambda x: x[1])
            shutil.copy(best[0], "/tmp/%s_best.png" % tag)
            print("  代表帧: /tmp/%s_best.png (mean=%.2f)" % (tag, best[1]))
            sys.exit(0)
    print("未抓到暗帧（%d 次尝试）" % tries)
    print("提示：方案 A 模式下系统的 SuspendLogo 不进 screenrecord 合成输出，")
    print("      重试也抓不到属于正常现象，不是设备故障。")
    sys.exit(1)
