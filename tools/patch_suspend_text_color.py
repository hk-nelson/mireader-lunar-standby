#!/usr/bin/env python3
"""
patch_suspend_text_color.py —— 修复息屏日期文字「灰灰灰白」周期问题（单字节补丁）

═══════════════════════════════════════════════════════════════════════
【问题】
system_server 的 PowerManagerService 在息屏时按 mCurrentWallpaperIndex % 4
轮换 4 个槽位。第 1/2/3 次日期文字是灰色，第 4 次是纯白。

【根因】
PowerManagerService.setCalendarView(int resId, int index) 里：

    const/4 v0, #+2          ← dex 字节 12 20
    if-le v7, v0, :cond_0    ← dex 字节 37 07

  index <= 2 → blackTextView=true  → 文字取资源色 0xffaaaaaa（灰）
  index >  2 → blackTextView=false → 文字用硬编码 0xffffffff（纯白）

【关键事实】
  · 浅色分支是硬编码常量，不是资源 → 改 framework-res 资源无效
  · 出厂 odex 中该方法标记为 NO CODE → 由 ART 解释执行 dex 字节码
    → 改 dex 字节码即生效，无需重编 ARM 机器码
  · 浅色分支硬编码 0xffffffff → 只有改代码才能修

【本脚本做的事】
在 services.vdex 内嵌的 dex 里，把
    const/4 v0, #+2   (12 20)
改成
    const/4 v0, #+3   (12 30)
使 if-le 恒成立，index 0/1/2/3 全部走灰色分支。

═══════════════════════════════════════════════════════════════════════
【为什么只改 1 个字节就够，且不需要重算校验和】

  const/4 vA, #+B  编码为  0x12, (B << 4) | A
  → v0, #+2 = 0x12, 0x20
  → v0, #+3 = 0x12, 0x30
  指令长度不变（1 code unit）→ dex 里所有偏移表 / try-catch 表保持有效

  ★ 出厂 vdex 内 dex 的 header checksum / signature 本来就与内容不匹配
    （quickened 后的残留）。设备能正常启动，说明 ART 并不校验它。
    所以【原位改 1 字节、不动 header、不重算校验和】是安全的。

  ★ services.odex 里的 OatDexFile.checksum 与 services.vdex header 里
    记录的那份一致 —— 两者都不动 → 校验链不变。
  ★ services.art 是由 odex 生成的 app image，记录的是 odex 的
    OAT checksum 与 OAT BEGIN —— odex 不动 → art 也不用动。

  结论：最终只需要替换 1 个文件：
      /system/framework/oat/arm/services.vdex
═══════════════════════════════════════════════════════════════════════

用法：
    # 1) 从设备拉原件并打补丁
    python3 patch_suspend_text_color.py services.vdex services.patched.vdex

    # 2) 校验（脚本自带）
    python3 patch_suspend_text_color.py --verify services.patched.vdex

输出会打印补丁前后 md5、差异字节位置与上下文。
"""
import struct
import sys
import hashlib

# ── 补丁参数 ──────────────────────────────────────────────────────────
# dex 内相对偏移（不含 vdex 头），指向 `12 20` 两字节中的第二字节
DEX_REL_OFFSET = 0x32c184
OLD_BYTES = bytes([0x12, 0x20])   # const/4 v0, #+2
NEW_BYTES = bytes([0x12, 0x30])   # const/4 v0, #+3

# vdex010 头部：magic(4) version(4) num_dex(4) dex_size(4)
#               shared_size(4) vdeps_size(4) qinfo_size(4)
# dex 主体从偏移 28 开始
VDEX_DEX_OFFSET = 28


def md5(b):
    return hashlib.md5(b).hexdigest()


def find_dex(vdex: bytes):
    """返回 (dex 在 vdex 内的绝对偏移, dex 长度)"""
    off = vdex.find(b'dex\n')
    if off < 0:
        sys.exit('✗ vdex 里找不到 dex magic')
    size = struct.unpack_from('<I', vdex, off + 32)[0]
    return off, size


def patch(src_path, dst_path):
    vdex = bytearray(open(src_path, 'rb').read())
    dex_off, dex_size = find_dex(vdex)

    print('=== 源文件 ===')
    print('  路径      : %s' % src_path)
    print('  大小      : %d bytes' % len(vdex))
    print('  md5       : %s' % md5(vdex))
    print('  dex 偏移  : %d (0x%x)   dex 长度: %d' % (dex_off, dex_off, dex_size))

    target = dex_off + DEX_REL_OFFSET
    actual = bytes(vdex[target:target + 2])
    if actual != OLD_BYTES:
        sys.exit('✗ 补丁点不匹配\n'
                 '  期望 %s，实际 %s\n'
                 '  → 该固件的 dex 布局与本脚本不匹配，不要盲刷！'
                 % (OLD_BYTES.hex(), actual.hex()))

    # 上下文：前后各 8 字节，便于人工核对
    ctx_start = max(0, target - 8)
    ctx_end = min(len(vdex), target + 10)
    print('\n=== 补丁前上下文 ===')
    print('  偏移 %d (0x%x): %s' % (target, target, vdex[ctx_start:ctx_end].hex(' ')))
    print('  目标字节    : %s   ← const/4 v0, #+2' % actual.hex(' '))

    vdex[target:target + 2] = NEW_BYTES

    ctx = vdex[ctx_start:ctx_end]
    print('\n=== 补丁后上下文 ===')
    print('  偏移 %d (0x%x): %s' % (target, target, ctx.hex(' ')))
    print('  目标字节    : %s   ← const/4 v0, #+3' % NEW_BYTES.hex(' '))

    # ── 完整性检查 ──────────────────────────────────────────────
    orig = open(src_path, 'rb').read()
    diffs = [i for i in range(min(len(orig), len(vdex))) if orig[i] != vdex[i]]

    print('\n=== 完整性检查 ===')
    ok = True
    if len(orig) != len(vdex):
        print('  ✗ 文件长度变了'); ok = False
    else:
        print('  ✓ 文件长度不变 (%d)' % len(vdex))
    print('  %s 差异字节数: %d  %s'
          % ('✓' if len(diffs) == 1 else '✗', len(diffs),
             [hex(d) for d in diffs]))
    if len(diffs) != 1:
        print('  ✗ 期望恰好 1 字节差异'); ok = False
    if orig[:dex_off] != vdex[:dex_off]:
        print('  ✗ vdex header 被改动'); ok = False
    else:
        print('  ✓ vdex header 未改动')
    dex_end = dex_off + dex_size
    if orig[dex_end:] != vdex[dex_end:]:
        print('  ✗ quickening/verifier 区被改动'); ok = False
    else:
        print('  ✓ quickening/verifier 区未改动')
    if not ok:
        sys.exit('✗ 完整性检查未通过，未写出文件')

    open(dst_path, 'wb').write(vdex)
    print('\n=== 输出 ===')
    print('  路径 : %s' % dst_path)
    print('  md5  : %s' % md5(vdex))
    print('\n✓ 补丁完成。')
    print('  下一步：用 tools/build_ota_vdex.py 打成 OTA 包，')
    print('         再用 tools/recovery_run.sh 刷入。')
    return 0


def verify(path):
    """校验一个已打补丁的 vdex"""
    vdex = open(path, 'rb').read()
    dex_off, dex_size = find_dex(vdex)
    target = dex_off + DEX_REL_OFFSET
    actual = bytes(vdex[target:target + 2])

    print('=== 校验 %s ===' % path)
    print('  md5         : %s' % md5(vdex))
    print('  dex 偏移    : %d (0x%x)' % (dex_off, dex_off))
    print('  目标字节    : %s' % actual.hex(' '))
    if actual == NEW_BYTES:
        print('  ✓ 补丁已生效（const/4 v0, #+3）')
    elif actual == OLD_BYTES:
        print('  ✗ 仍是原值（const/4 v0, #+2）—— 未打补丁')
        return 1
    else:
        print('  ✗ 字节异常，不是本补丁的目标位置')
        return 1

    print('\n  上下文: %s' % vdex[target - 8:target + 10].hex(' '))
    print('  解读 : 1230 = const/4 v0,#3 | 3707 = if-le v7,v0,+58')
    return 0


if __name__ == '__main__':
    if len(sys.argv) < 3:
        print(__doc__)
        sys.exit(1)
    if sys.argv[1] == '--verify':
        sys.exit(verify(sys.argv[2]))
    sys.exit(patch(sys.argv[1], sys.argv[2]))
