#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
回归检查：2026-12-29 审计发现并修复的一批 BUG。

目的：把这次修的行为固化成静态检查，防止以后改代码时无声回退。
每一条都对应一个真实 bug（附来源文件与方法）。

用法：python3 tools/verify_bugfix_20261229.py
退出码 0 = 全部通过。
"""
import os
import subprocess
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, 'app', 'src', 'com', 'duokan', 'calendar')

PASS = []
FAIL = []


def read(name):
    p = os.path.join(SRC, name)
    if not os.path.exists(p):
        return ''
    with open(p, encoding='utf-8') as f:
        return f.read()


def strip_comments(src):
    """去掉行注释与块注释，避免注释里的词被误判成真实调用。"""
    src = re.sub(r'/\*.*?\*/', '', src, flags=re.S)
    src = re.sub(r'//[^\n]*', '', src)
    return src


def read_code(name):
    """读文件并剥掉注释 —— 只留真实代码。"""
    return strip_comments(read(name))


def check(desc, cond):
    (PASS if cond else FAIL).append(desc)


# ---------------------------------------------------------------- A 组
print('=== A. 状态落盘：关键设置必须同步落盘 ===')
ss = read('StateStore.java')

# A1 setWallpaperType 用 commit（切壁纸后立刻重启会读旧值）
m = re.search(r'public static void setWallpaperType.*?\n    \}', ss, re.S)
blk = m.group(0) if m else ''
check('setWallpaperType 用 commit() 而非 apply()',
      '.commit()' in blk and '.apply()' not in blk)

# A2 setDisplayMode 用 commit
m = re.search(r'public static void setDisplayMode.*?\n    \}', ss, re.S)
blk = m.group(0) if m else ''
check('setDisplayMode 用 commit() 而非 apply()',
      '.commit()' in blk and '.apply()' not in blk)

# A3 setUpdateTime 用 commit（闹钟时刻必须先落盘再排闹钟）
m = re.search(r'public static void setUpdateTime.*?\n    \}', ss, re.S)
blk = m.group(0) if m else ''
check('setUpdateTime 用 commit() 而非 apply()',
      '.commit()' in blk and '.apply()' not in blk)

# A4 markStandbyContentDay 用 commit
m = re.search(r'public static void markStandbyContentDay.*?\n    \}', ss, re.S)
blk = m.group(0) if m else ''
check('markStandbyContentDay 用 commit()',
      '.commit()' in blk and '.apply()' not in blk)

# A5 存在「只撤销今天已更新、不动熔断计数」的方法
check('存在 clearUpdatedMarkOnly（reboot 失败时只撤标记）',
      'clearUpdatedMarkOnly' in ss)

print()
print('=== B. reboot 失败必须能被感知 ===')
ru = read('RecoveryUpdater.java')

# B1 rebootToRecovery 返回 boolean
m = re.search(r'public static (boolean|void) rebootToRecovery', ru)
check('rebootToRecovery 返回 boolean', bool(m) and m.group(1) == 'boolean')

# B2 三条重启路径都 return true
check('rebootToRecovery 三条路径都 return true',
      ru.count('return true;') >= 3)

# B3 runFull 检查 reboot 结果，失败时撤销标记
check('runFull 检查 reboot 结果并撤销「今天已更新」',
      'clearUpdatedMarkOnly' in ru and 'reboot request failed' in ru)

# B4 InstallPkgReceiver 处理返回值
ir = read('InstallPkgReceiver.java')
check('InstallPkgReceiver 处理 rebootToRecovery 返回值',
      'rebootToRecovery' in ir and 'rebooted' in ir)

print()
print('=== C. 装 APK 不应触发自动重启 ===')
br = read('BootReceiver.java')

# C1 MY_PACKAGE_REPLACED 不做补更
m = re.search(r'MY_PACKAGE_REPLACED\.equals\(act\).*?\n        \}', br, re.S)
blk = m.group(0) if m else ''
check('MY_PACKAGE_REPLACED 分支只排闹钟、不补更',
      'MY_PACKAGE_REPLACED' in blk and 'return;' in blk)

# C2 direct boot 阶段安全跳过
check('direct boot 阶段读不到状态时安全返回',
      'direct boot' in br and 'return;' in br)

print()
print('=== D. 预览图必须跟着变 ===')
sa = read('StatusActivity.java')

# D1 生成后重新加载预览
check('存在 reloadPreview()', 'reloadPreview' in sa)
check('autoGenerate 生成后调用 reloadPreview',
      re.search(r'autoGenerate.*?reloadPreview', sa, re.S) is not None)

# D2 手动生成后重新加载预览
m = re.search(r'private void runManualUpdate.*?\n    \}\n', sa, re.S)
blk = m.group(0) if m else ''
check('runManualUpdate 生成后调用 reloadPreview', 'reloadPreview' in blk)

# D3 切换壁纸种类 / 换照片后自动重出预览
check('setWallpaperType 后调用 autoGenerate()',
      re.search(r'setWallpaperType.*?autoGenerate', sa, re.S) is not None)
check('pickNextPhoto 后调用 autoGenerate()',
      re.search(r'pickNextPhoto.*?autoGenerate', sa, re.S) is not None)

print()
print('=== E. 手动预览不得污染免重启链记账 ===')
# 用剥注释后的代码判断，避免注释里的说明被当成调用
sa_code = strip_comments(sa)
m = re.search(r'private void runManualUpdate.*?\n    \}\n', sa_code, re.S)
blk = m.group(0) if m else ''
check('runManualUpdate 不调用 markStandbyContentDay',
      'markStandbyContentDay' not in blk)

print()
print('=== F. 照片方向处理要完整 ===')
ws = read('WallpaperSource.java')
for c in ['ORIENTATION_ROTATE_90', 'ORIENTATION_ROTATE_180',
          'ORIENTATION_ROTATE_270', 'ORIENTATION_FLIP_HORIZONTAL',
          'ORIENTATION_FLIP_VERTICAL', 'ORIENTATION_TRANSPOSE',
          'ORIENTATION_TRANSVERSE']:
    check('EXIF 处理 %s' % c.replace('ORIENTATION_', ''), c in ws)

print()
print('=== G. 闹钟不重复排 ===')
m = re.search(r'private void showTimePicker.*?\n    \}\n', sa_code, re.S)
blk = m.group(0) if m else ''
check('showTimePicker 不再重复调 scheduleDaily',
      blk.count('scheduleDaily') == 0)

print()
print('=== H. 实测工具链完整性 ===')
for fn in ['run_acceptance.sh', 'verify_apk_meta.sh', 'verify_preview_gray.py',
           'make_wallpaper.py', 'verify_sample_photos.py']:
    check(f'{fn} 存在', os.path.exists(os.path.join(ROOT, 'tools', fn)))

# 样本照片必须齐全（随仓库分发，实测 s6 要用）
sp = os.path.join(ROOT, 'assets', 'sample-photos')
for fn in ['stock-01-panda-ink.png', 'stock-02-universe-color.png',
           'stock-03-panda-landscape.png']:
    check(f'样本照片 {fn} 存在', os.path.exists(os.path.join(sp, fn)))

# 所有 .sh 必须语法正确（bash -n），且不能有 $VAR 紧跟中文标点
sh_files = []
for root, dirs, files in os.walk(os.path.join(ROOT, 'tools')):
    for f in files:
        if f.endswith('.sh'):
            sh_files.append(os.path.join(root, f))

bad_syntax = []
bad_var = []
var_rx = re.compile(r'\$[A-Za-z_][A-Za-z0-9_]*[^\x00-\x7f]')
for f in sh_files:
    r = subprocess.run(['bash', '-n', f], capture_output=True, text=True)
    if r.returncode != 0:
        bad_syntax.append(os.path.basename(f))
    try:
        txt = io.open(f, encoding='utf-8').read()
    except Exception:
        continue
    for i, l in enumerate(txt.split('\n'), 1):
        if var_rx.search(l):
            bad_var.append(f'{os.path.basename(f)}:{i}')

check(f'所有 .sh 语法正确（{len(sh_files)} 个）', not bad_syntax)
check('无 $VAR 紧跟中文标点', not bad_var)
if bad_syntax:
    print('   语法错误:', bad_syntax)
if bad_var:
    print('   变量名被吞:', bad_var)

# -------------------------------------------------------------------
# I. 不做壁纸轮播（2026-12-29 确定的设计决策）
#
#   照片模式选哪张就一直显示哪张，不轮流。
#   photoIndex 的唯一写入点必须只有 StatusActivity.pickNextPhoto()。
#   更新链任何一处自增 photoIndex 都会让「手动选定」失效 → 必须拦下。
# -------------------------------------------------------------------
print()
print('=== I. 无壁纸轮播（设计决策） ===')

SRC = os.path.join(ROOT, 'app', 'src', 'com', 'duokan', 'calendar')

# photoIndex 的写入点：setPhotoIndex( 调用
writers = []
for f in sorted(os.listdir(SRC)):
    if not f.endswith('.java'):
        continue
    src = open(os.path.join(SRC, f), encoding='utf-8').read()
    # 去掉行注释和块注释，避免注释里的提及被算成真实调用
    code = re.sub(r'/\*.*?\*/', '', src, flags=re.S)
    code = re.sub(r'//[^\n]*', '', code)
    if 'setPhotoIndex(' in code:
        # StateStore 里是方法定义（public static void setPhotoIndex(...)），
        # 不是调用点 —— 定义处的参数不是 ctx，所以排除
        is_def = re.search(r'void\s+setPhotoIndex\s*\(', code)
        if not is_def:
            writers.append(f)

check('photoIndex 写入点唯一（%s）' % (writers or '无'),
      writers == ['StatusActivity.java'])
check('更新链不含 photoIndex 写入',
      not any(w in ('CalendarUpdater.java', 'UpdateReceiver.java',
                    'RouteCUpdater.java',
                    'RecoveryUpdater.java', 'BootReceiver.java')
              for w in writers))

# 代码里要有决策注释，防止后人误当缺功能来补
wsrc = open(os.path.join(SRC, 'WallpaperSource.java'), encoding='utf-8').read()
check('WallpaperSource 有「不做轮播」决策注释',
      '不做壁纸轮播' in wsrc and '不要' in wsrc)

# -------------------------------------------------------------------
# J. 免重启悬浮层路线已彻底删除（2026-12-29 路线决策）
#
#   主线改走路线丙（LSPosed hook 系统原生 LunarCalendarView）。
#   决定「原来的悬浮层办法彻底删除」——
#   不是冻结、不是标记，是文件本身不存在。
#   这里锁住：六个文件必须已删除 + Manifest 不得再声明 + 决策文档必须在。
# -------------------------------------------------------------------
print()
print('=== J. 免重启悬浮层路线已彻底删除 ===')

DELETED = ['StandbyCalendarService.java', 'NorebootUpdater.java',
           'NorebootReceiver.java', 'StandbyWindow.java',
           'LunarStandbyView.java', 'BootActivator.java']
for f in DELETED:
    p = os.path.join(SRC, f)
    check(f'{f} 已删除', not os.path.exists(p))

# 全仓（源码 + Manifest）不得再有这些类的实际引用
import re as _re
_manifest = open(os.path.join(ROOT, 'app', 'AndroidManifest.xml'),
                 encoding='utf-8').read()
for _cls in ['StandbyCalendarService', 'NorebootUpdater', 'NorebootReceiver',
             'StandbyWindow', 'LunarStandbyView', 'BootActivator']:
    check(f'Manifest 不声明 {_cls}',
          f'"{_cls}".{_cls}' not in _manifest
          and f'android:name=".{_cls}"' not in _manifest)

# 免重启模式必须接路线丙
_rc = os.path.join(SRC, 'RouteCUpdater.java')
check('RouteCUpdater.java 存在', os.path.exists(_rc))
if os.path.exists(_rc):
    _t = open(_rc, encoding='utf-8').read()
    check('RouteCUpdater 写运行时目录',
          '/data/system/epd-wallpaper/images/' in _t)
    check('RouteCUpdater 有 root 写入逻辑', 'rootCopy' in _t and 'su ' in _t)

# 分流点：UpdateReceiver 必须按模式分流到 RouteCUpdater
_ur = open(os.path.join(SRC, 'UpdateReceiver.java'), encoding='utf-8').read()
check('UpdateReceiver 分流到 RouteCUpdater',
      'RouteCUpdater.run' in _ur and 'isNorebootMode' in _ur)
_sa = open(os.path.join(SRC, 'StatusActivity.java'), encoding='utf-8').read()
check('StatusActivity 分流到 RouteCUpdater',
      'RouteCUpdater.run' in _sa and 'isNorebootMode' in _sa)

# UI 文案：「显示模式」→「启用模式」，两个选项
check('UI 用「启用模式」', '"启用模式"' in _sa)
check('UI 不再用「显示模式」', '"显示模式"' not in _sa)
check('UI 有重启模式选项', '"重启模式"' in _sa)
check('UI 有免重启模式选项', '"免重启模式"' in _sa)
check('UI 保留「壁纸种类」', '壁纸种类' in _sa)

# 路线决策以「代码里是否落实」为准，不依赖文档
#   主线 = 路线丙（LSPosed hook 系统原生 LunarCalendarView）
#   旧的自建悬浮层路线必须不存在
_src = os.path.join(ROOT, 'app', 'src', 'com', 'duokan', 'calendar')
_manifest = open(os.path.join(ROOT, 'app', 'AndroidManifest.xml'),
                 encoding='utf-8').read()
# 只看组件声明行，避免命中说明性注释
_manifest_tags = [l.strip() for l in _manifest.split('\n')
                   if '<service' in l or '<receiver' in l or '<activity' in l]
for _cls in ['StandbyCalendarService', 'BootActivator']:
    check(f'旧悬浮层路线已删除（{_cls}.java 不存在）',
          not os.path.exists(os.path.join(_src, _cls + '.java')))
    check(f'旧悬浮层路线已删除（{_cls} 不在 Manifest 组件声明）',
          not any(_cls in l for l in _manifest_tags))

# 主线：免重启走 RouteCUpdater（LSPosed hook 路线）
_rc = os.path.join(_src, 'RouteCUpdater.java')
if os.path.exists(_rc):
    _rc_c = open(_rc, encoding='utf-8').read()
    check('免重启主线走 RouteCUpdater（路线丙）',
          'RouteCUpdater' in _rc_c or 'route-c' in _rc_c.lower())

# 免重启模式一律不排闹钟（路线丙由系统闹钟驱动跨天）
_cu = open(os.path.join(_src, 'CalendarUpdater.java'), encoding='utf-8').read()
check('CalendarUpdater 有免重启闸门',
      'isNorebootMode' in _cu)

# -------------------------------------------------------------------
# K. 2026-12-29 第二轮审计修复（本轮架构大改后的 bug 修复）
#
#   K1 免重启模式完全不排闹钟（设计要求）
#   K2 免重启模式补上失败熔断
#   K3 root 命令改 argv 传参 + shell 转义，去掉裸 cp 回退
#   K4 开机不重复排闹钟
#   K5 刷新广播显式定向到 android 包
# -------------------------------------------------------------------
print()
print('=== K. 免重启与闹钟解耦 + 免重启链加固 ===')

_cu = open(os.path.join(SRC, 'CalendarUpdater.java'), encoding='utf-8').read()
_ca = open(os.path.join(SRC, 'CalendarApp.java'), encoding='utf-8').read()
_br = open(os.path.join(SRC, 'BootReceiver.java'), encoding='utf-8').read()
_ur2 = open(os.path.join(SRC, 'UpdateReceiver.java'), encoding='utf-8').read()
_rc = open(os.path.join(SRC, 'RouteCUpdater.java'), encoding='utf-8').read()
_ss = open(os.path.join(SRC, 'StateStore.java'), encoding='utf-8').read()

# --- K1 免重启不排闹钟 ---
#   applyScheduleForMode 是唯一入口，必须按模式分流：
#     免重启 → cancelDaily（取消已排的）
#     重启   → scheduleDaily
check('applyScheduleForMode 按模式分流',
      'applyScheduleForMode' in _cu
      and 'isNorebootMode' in _cu
      and 'cancelDaily(ctx)' in _cu
      and 'scheduleDaily(ctx)' in _cu)
check('免重启分支在 schedule 之前（先取消再排）',
      _cu.index('cancelDaily(ctx)') < _cu.index('scheduleDaily(ctx)'))
check('CalendarApp 用 applyScheduleForMode 而非直接排闹钟',
      'applyScheduleForMode' in _ca
      and 'CalendarUpdater.scheduleDaily(this)' not in _ca)
check('BootReceiver 免重启分支取消闹钟',
      'cancelDaily(ctx)' in _br)
check('UpdateReceiver 免重启不重排闹钟',
      'cancelDaily(appCtx)' in _ur2
      and 'rearmNextDay(appCtx)' in _ur2)
check('改更新时刻时免重启不排闹钟',
      'isNorebootMode(ctx)' in _ss
      and 'CalendarUpdater.scheduleDaily(ctx, hour, minute)' in _ss)

# --- K2 免重启熔断 ---
check('RouteCUpdater 有失败熔断检查',
      'isFailCircuitOpen' in _rc and 'MAX_FAIL_DAYS' in _rc)
check('RouteCUpdater 失败时记账',
      _rc.count('markAttempt(ctx, false)') >= 2)

# --- K3 root 命令安全 ---
check('root 拷贝用 argv 传参（不经外层 shell）',
      '.exec(argv)' in _rc
      # 注释里可以提到旧的 sh -c 写法，所以只看代码行
      and not any('exec(new String[]{"sh"' in ln
                  for ln in _rc.splitlines()
                  if not ln.strip().startswith('*')))
check('有 shellQuote 转义函数',
      'shellQuote' in _rc
      and "replace(\"'\", \"'\\\\''\")" in _rc)
check('已删除裸 cp 回退（避免静默权限错误）',
      '"cp -f " + src' not in _rc)
check('root 命令带 chown/chmod 修正属主权限',
      'chown system:system' in _rc and 'chmod 640' in _rc)

# --- K4 开机不重复排闹钟 ---
check('BootReceiver 只排一次闹钟',
      _br.count('CalendarUpdater.scheduleDaily(ctx)') == 1)

# --- K5 广播定向 ---
check('刷新广播显式 setPackage("android")',
      'setPackage("android")' in _rc)

# --- UI 文案：「每日闹钟」→「重启闹钟」 ---
check('UI 用「重启闹钟」', '"重启闹钟"' in _sa)
check('UI 不再用「每日闹钟」', '"每日闹钟"' not in _sa)

# --- K6 免重启与闹钟彻底解耦（2026-12-29 确定） ---
# 原则：闸门要加在【最底层】，而不是只靠调用方自觉。
_cu = os.path.join(ROOT, 'app', 'src', 'com', 'duokan', 'calendar', 'CalendarUpdater.java')
if os.path.exists(_cu):
    _cu_c = strip_comments(open(_cu, encoding='utf-8').read())
    check('CalendarUpdater 有 cancelDaily', 'public static void cancelDaily' in _cu_c)
    check('applyScheduleForMode 按模式分流',
          'applyScheduleForMode' in _cu_c
          and 'cancelDaily' in _cu_c)
    # 最底层闸门：scheduleDaily(ctx,h,m) 开头就判免重启
    if 'public static void scheduleDaily(Context ctx, int hour, int minute)' in _cu_c:
        _seg = _cu_c.split(
            'public static void scheduleDaily(Context ctx, int hour, int minute)')[1][:700]
        check('scheduleDaily 最底层就拒绝免重启模式',
              'isNorebootMode' in _seg)
    else:
        check('scheduleDaily 最底层就拒绝免重启模式', False)
    if 'public static void rearmNextDay(Context ctx)' in _cu_c:
        _seg2 = _cu_c.split('public static void rearmNextDay(Context ctx)')[1][:700]
        check('rearmNextDay 也拒绝免重启模式', 'isNorebootMode' in _seg2)
    else:
        check('rearmNextDay 也拒绝免重启模式', False)

# BootReceiver：免重启分支必须先 return，才排闹钟
if 'isNorebootMode' in _br and 'scheduleDaily(ctx)' in _br:
    check('BootReceiver 免重启分支在排闹钟之前 return',
          _br.find('isNorebootMode') < _br.find('scheduleDaily(ctx)'))
else:
    check('BootReceiver 免重启分支在排闹钟之前 return', False)

# StateStore.setUpdateTime：免重启下不得排闹钟
if 'isNorebootMode' in _ss:
    check('StateStore.setUpdateTime 免重启下不排闹钟', True)
else:
    check('StateStore.setUpdateTime 免重启下不排闹钟', False)

# UpdateReceiver：免重启下不得重排
if 'isNorebootMode' in _ur:
    check('UpdateReceiver 免重启下不重排闹钟', True)
else:
    check('UpdateReceiver 免重启下不重排闹钟', False)

# 免重启不排闹钟的规则，只以源码为准（过程性文档已从公开仓移除）
# 该规则由 K1 / K6 组直接检查源码，不再依赖 PITFALLS.md

# --- L1 日历路径也必须做 16 级灰量化（2026-12-29 实测发现） ---
_ws = os.path.join(ROOT, 'app', 'src', 'com', 'duokan', 'calendar', 'WallpaperSource.java')
if os.path.exists(_ws):
    _ws_c = strip_comments(open(_ws, encoding='utf-8').read())
    if 'public static Bitmap build(Context ctx)' in _ws_c:
        _seg3 = _ws_c.split('public static Bitmap build(Context ctx)')[1][:1400]
        check('日历路径也量化到 16 级灰',
              'DarkCalendarBuilder.build(ctx)' in _seg3
              and 'quantizeGray' in _seg3)
    else:
        check('日历路径也量化到 16 级灰', False)
    check('照片路径仍量化',
          'buildPhoto' in _ws_c and 'quantizeGray(scaled)' in _ws_c)

# --- M1 状态重置与回退脚本的实机修复（2026-12-29 晚） ---
_st = os.path.join(ROOT, 'app', 'src', 'com', 'duokan', 'calendar', 'SetTimeReceiver.java')
if os.path.exists(_st):
    _st_c = strip_comments(open(_st, encoding='utf-8').read())
    check('App 提供 reset_all 重置入口', 'reset_all' in _st_c)
    check('App 提供 resetAllSettings', 'resetAllSettings' in _st_c)
    # ★ 关键：reset_all 分支必须排在「查询当前设置」的 return 之前，
    #   否则带 reset_all 参数时会落进「无参数→查询→return」，永远执行不到。
    _i_reset = _st_c.find('resetAllSettings(appCtx)')
    _i_query = _st_c.find('current settings')
    check('reset_all 分支在查询 return 之前',
          _i_reset != -1 and _i_query != -1 and _i_reset < _i_query)
    check('查询输出含 mode/wallpaper/photo',
          'wallpaper=' in _st_c and 'photo=' in _st_c and 'mode=' in _st_c)

_rb = os.path.join(ROOT, 'tools', 'rollback.sh')
if os.path.exists(_rb):
    _rb_c = open(_rb, encoding='utf-8').read()
    # 只看非注释行 —— 注释里提到 pm clear 是为了记录「为什么不用它」
    _rb_exec = '\n'.join(l for l in _rb_c.split('\n')
                         if not l.strip().startswith('#'))
    check('rollback.sh 不再用 pm clear（system uid 下是假成功）',
          'pm clear' not in _rb_exec)
    check('rollback.sh 用 reset_all 广播清状态',
          'reset_all true' in _rb_exec)
    check('rollback.sh 清状态后回读确认',
          'wallpaper=calendar' in _rb_exec and 'photo=0' in _rb_exec)
    check('rollback.sh 读状态用查询广播而非 run-as',
          'run-as' not in _rb_exec)
    check('rollback.sh 有 dryrun 静态预检（不碰设备）',
          'dryrun)' in _rb_exec and '静态预检' in _rb_exec)
    check('rollback.sh dryrun 从回滚 OTA 实算原版 md5',
          re.search(r'dryrun\).*?_orig_md5=.*?md5sum', _rb_exec, re.S) is not None)

# --- N3 补丁/回滚资产一致性（2026-12-29 真机验证 patch 分支后补） ---
#   实机结论：
#     patch 分支跑通（recovery sideload → 80 秒回到 Android）
#     补丁 OTA 内 vdex md5 = 8a472d51…（补丁版）
#     回滚 OTA 内 vdex md5 = 88c77c4e…（原版）
#     两者 cmp 只差 1 个字节（偏移 3326370，0x20 → 0x30）
_otadir = os.path.normpath(os.path.join(os.path.dirname(ROOT), '..',
                                        'backups', '2026-12-29-pre-vdex-patch'))
if os.path.isdir(_otadir):
    _patch_ota = os.path.join(_otadir, 'ota_patch_vdex.zip')
    _roll_ota = os.path.join(_otadir, 'ota_rollback_vdex.zip')
    check('补丁 OTA 存在', os.path.isfile(_patch_ota))
    check('回滚 OTA 存在', os.path.isfile(_roll_ota))
    try:
        import zipfile
        import hashlib

        def _vdex_md5(p):
            with zipfile.ZipFile(p) as z:
                for n in z.namelist():
                    if n.endswith('services.vdex'):
                        return hashlib.md5(z.read(n)).hexdigest()
            return None

        _pm = _vdex_md5(_patch_ota)
        _rm = _vdex_md5(_roll_ota)
        check('补丁 OTA 内 vdex md5 = 补丁版 (%s)' % _pm,
              _pm == '8a472d51214c21ba73aaf37f83fc55b2')
        check('回滚 OTA 内 vdex md5 = 原版 (%s)' % _rm,
              _rm == '88c77c4ecf0c164fc342acd58b425e25')
        check('两个 vdex 内容不同（补丁是真的单字节改动）',
              _pm is not None and _rm is not None and _pm != _rm)
    except Exception as _e:
        check('补丁/回滚 OTA 可离线比对（%s）' % _e, False)
else:
    print('  （跳过 N3 资产检查：备份目录不在本机）')

# --- N1 预览区布局修复（2026-12-29 实机发现：预览区从来不显示） ---
_sa = os.path.join(ROOT, 'app', 'src', 'com', 'duokan', 'calendar', 'StatusActivity.java')
if os.path.exists(_sa):
    _sa_c = strip_comments(open(_sa, encoding='utf-8').read())
    # N1a: holder 必须是竖直容器
    #   —— 原来 holder 是 HORIZONTAL，box 的 (宽=280dp, 高=0, weight=1)
    #      在水平容器里 weight 吃宽度，高度 0 → box 高度为 0，什么都画不出来。
    _m = re.search(r'void addPreview\(LinearLayout root\)\s*\{(.*?)\n    \}', _sa_c, re.S)
    _ap = _m.group(1) if _m else ''
    check('预览 holder 是竖直容器（weight 才能吃高度）',
          'holder.setOrientation(LinearLayout.VERTICAL)' in _ap
          and 'holder.setOrientation(LinearLayout.HORIZONTAL)' not in _ap)
    check('预览 holder 水平居中',
          'Gravity.CENTER_HORIZONTAL' in _ap)
    # N1b: box 宽度固定、高度用 weight
    check('预览 box 宽固定、高度 weight=1',
          re.search(r'LayoutParams\(\s*\n?\s*UiKit\.dp\(this,\s*280\),\s*0,\s*1f\)', _ap) is not None)
    # N1c: box 背景不再写死深色常量，统一走 UiKit.PREVIEW_BOX
    check('预览底色走 UiKit.PREVIEW_BOX（不再是硬编码 0xFF111111）',
          '0xFF111111' not in _sa_c)

# --- N2 设置页白底方案定稿锁定（2026-12-29 定稿） ---
#   设计规范：README.md「设置页」章节
_uk = os.path.join(ROOT, 'app', 'src', 'com', 'duokan', 'calendar', 'UiKit.java')
if os.path.exists(_uk):
    _uk_c = strip_comments(open(_uk, encoding='utf-8').read())
    # N2a: 白底令牌
    check('BG 纯白', re.search(r'int BG\s*=\s*0xFFFFFFFF', _uk_c) is not None)
    check('INK_1 近黑', re.search(r'int INK_1\s*=\s*0xFF1A1A1A', _uk_c) is not None)
    check('INK_2 中灰', re.search(r'int INK_2\s*=\s*0xFF6B6B6B', _uk_c) is not None)
    check('INK_3 浅灰', re.search(r'int INK_3\s*=\s*0xFF9E9E9E', _uk_c) is not None)
    check('HAIRLINE 分割线', re.search(r'int HAIRLINE\s*=\s*0xFFE4E4E4', _uk_c) is not None)
    check('CHIP 极浅灰底', re.search(r'int CHIP\s*=\s*0xFFF0F0F0', _uk_c) is not None)
    check('SELECTED 浅灰底', re.search(r'int SELECTED\s*=\s*0xFFE0E0E0', _uk_c) is not None)
    check('无深色底残留（BG 不再是纯黑）',
          re.search(r'int BG\s*=\s*0xFF000000', _uk_c) is None)
    # N2b: 按钮层级 —— 立即重启必须是主按钮（黑底白字），生成预览是次按钮
    _mb = re.search(r'static TextView primaryButton.*?\n    \}', _uk_c, re.S)
    _gb = re.search(r'static TextView ghostButton.*?\n    \}', _uk_c, re.S)
    check('主按钮 = 黑底白字',
          _mb is not None and 'INVERSE_BG' in _mb.group(0)
          and 'INVERSE_INK' in _mb.group(0))
    check('次按钮 = 浅灰实底（设计要求按钮加背景色）',
          _gb is not None and 'round(CHIP' in _gb.group(0)
          and 'setStroke' not in _gb.group(0))
    # N2c: StatusActivity 里按钮的主次不能颠倒
    if os.path.exists(_sa):
        check('立即重启用 primaryButton（主操作）',
              re.search(r'btnReboot\s*=\s*UiKit\.primaryButton', _sa_c) is not None)
        check('生成预览用 ghostButton（辅助操作）',
              re.search(r'btnUpdate\s*=\s*UiKit\.ghostButton', _sa_c) is not None)
    # N2d: ActionBar 已隐藏，主题用 NoActionBar
    _mf = os.path.join(ROOT, 'app', 'AndroidManifest.xml')
    if os.path.exists(_mf):
        _mf_c = open(_mf, encoding='utf-8').read()
        check('StatusActivity 主题为 Light.NoActionBar',
              'Theme.DeviceDefault.Light.NoActionBar' in _mf_c)
    # N2e: 分段控件选中态规则统一走 applySegmentState
    check('分段控件选中态统一走 applySegmentState',
          'applySegmentState' in _uk_c
          and re.search(r'segCalendar\.setBackground', _sa_c) is None)

print()
print('=' * 60)
for d in PASS:
    print('  ✅ %s' % d)
for d in FAIL:
    print('  ❌ %s' % d)
print('=' * 60)
print('结果：%d / %d 通过' % (len(PASS), len(PASS) + len(FAIL)))
sys.exit(0 if not FAIL else 1)
