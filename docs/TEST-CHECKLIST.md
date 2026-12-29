# 实测清单（v1.0.0 + 2026-12-29 审计修复版）

> 用途：正式版插机实测时照着一步步做，每步都有【预期结果】和【不通过怎么办】。
> 生成时间：2026-12-29
> 对应代码：main 分支（含 2026-12-29 审计修复的 11 项 BUG）
> 设备：小米多看 Pro（virgo-perf1，1404×1872，16 级灰阶）

---

## 0. 前置准备

```bash
# 0.1 设备连接
adb devices                      # 期望：只有一台，状态 device
adb shell getprop ro.product.device   # 期望：virgo-perf1

# 0.2 回退资产自检（必须全绿才继续）
bash tools/rollback.sh check
# 期望：
#   ✅ 回退用 APK : .../build/calendar-lock.apk
#   ✅ 原版 vdex    : ...
#   ✅ 回退 OTA    : ...
#   ✅ 补丁 OTA    : ...
#   services.vdex 状态：已打补丁（md5 8a472d51214c21ba73aaf37f83fc55b2）

# 0.3 灰度补丁状态（关键）
#   必须是「已打补丁」。若是「原版」，息屏日期文字会出现「灰灰灰白」周期，
#   先 ./rollback.sh patch 刷回来再测，否则分不清是补丁问题还是本次改动的问题。
```

**不通过怎么办**：设备没连 → 换线/授权；补丁状态是原版 → 先跑 `patch` 分支（需二次确认 yes）。

---

## 1. 装 App

```bash
adb install -r build/calendar-lock.apk
adb shell am start -n com.duokan.calendar/.StatusActivity
```

**预期结果**

```text
- 安装成功，无 INSTALL_FAILED_* 报错
- App 界面能打开（标题「熄屏壁纸」）
- ★ 装完不会自动重启设备（2026-12-29 修复项：MY_PACKAGE_REPLACED 不再触发补更）
```

**不通过怎么办**

```text
INSTALL_FAILED_UPDATE_INCOMPATIBLE → 签名不一致，改用 ./tools/rollback.sh apk 走同一条路径
                                 → 或先 uninstall 再装（会丢设置，先确认）
装完设备自己重启了            → 说明旧版 App 的 BootReceiver 在跑，
                                 先 am start 解开 stopped 再升级新版重测
```

---

## 2. 界面核对（不用重启就能验的项）

打开 App，逐项对照：

| 项 | 预期 | 对应修复 |
|---|---|---|
| 标题 | 「熄屏壁纸」 | 改名项 |
| 预览框 | 有图，**不是空白** | 预览重载 |
| 分段控件 | 「日历 / 照片」 | 方案 B |
| 当前壁纸 | 日历模式下值 = 「日历」 | 文案修正 |
| 重启闹钟 | 显示当前时间，点击可改 | 闹钟保留 |
| 启用模式 | 「重启模式」 | 改名项 |
| 底部按钮 | 「生成预览」+「立即重启」 | 语义明确化 |
| 脚注 | 说明两按钮区别 | 语义明确化 |

**关键检查 —— 预览会跟着变**（对应 Bug：预览不刷新）

```text
1. 点「照片」分段控件
   预期：预览框【立刻】变成照片的灰阶图（不用点任何按钮）
2. 再点一次「当前壁纸」行 → 换下一张照片
   预期：预览框【立刻】变成新照片
3. 切回「日历」
   预期：预览框【立刻】变回日历图
```

**不通过怎么办**：预览不动 → 抓 logcat 看 `auto generate failed`；多半是 /sdcard 写入失败。

---

## 3. 生成预览（不重启）

点「生成预览」。

**预期结果**

```text
- 底部状态区显示生成成功
- 预览框显示刚生成的图
- ★ 设备【不重启】（这是与「立即重启」的核心区别）
- ★ 息屏画面【没变】（系统资源没动）
```

**验证预览文件真的写了**

```bash
adb shell ls -l /sdcard/mireader_standby_preview.png
adb pull /sdcard/mireader_standby_preview.png /tmp/preview.png
# /tmp/preview.png 应该是 1404×1872 的 PNG
```

**不通过怎么办**

```text
生成失败 → adb logcat -d | grep -E "WallpaperSource|StatusActivity"
照片模式生成失败 → 检查照片是否放在 /sdcard/mireader_photos/，
                  且是真正的 jpg/png（改扩展名的假图会失败）
```

---

## 4. 立即重启（真正生效）

点「立即重启」。

**预期结果**

```text
- 设备重启进 recovery（约 90~300 秒）
- recovery 自动刷入后重启回 Android
- 息屏画面变成刚才生成的图
```

**验证**

```bash
# 刷完后 framework-res 确实变了
adb shell md5sum /system/framework/framework-res.apk
# 对比刷之前的 md5 —— 应该不同

# 抓重启期间的日志（要提前开）
adb logcat -c
```

**不通过怎么办**

```bash
# 设备没重启 = reboot 请求失败（2026-12-29 修复项）
adb logcat -d | grep -E "RecUpdater|reboot"
# 出现 "reboot request FAILED" → 设备端三条重启路都失败
#   → 用电脑端兜底：adb reboot recovery
#   → 此时「今天已更新」标记会被自动撤销（修复项），可以重试

# 息屏没变 → 查资源是否真的换了
adb shell ls /cache/mib/after_fr.apk     # recovery 里的回读校验
```

---

## 5. 闹钟链（定时更新）

```bash
# 看闹钟排得对不对
adb shell dumpsys alarm | grep -A3 duokan
```

**预期结果**

```text
- 有一条 RTC_WAKEUP 闹钟，时间 = App 里设的「每日闹钟」
- ★ 窗口 window=0（精确闹钟，不是 18 小时宽限）
```

**实测触发**

```bash
# 直接触发，验证定时链能跑通
adb shell am broadcast -a com.duokan.calendar.action.UPDATE
adb logcat -d | grep -E "UpdateReceiver|CalendarUpdater"
```

**预期结果**

```text
- 打印 "定时任务：到点无条件执行更新并重启"
- ★ 忽略「今天已更新」标记（这条链就是到点必跑）
- 设备重启，息屏图更新
```

**不通过怎么办**

```text
广播无反应 → 刚装完 App 时包处于 stopped 状态，
             先 am start 打开一次 App 再广播
到点没动静 → 看 dumpsys alarm 里 window 是不是很大（说明退回了 inexact）
```

---

## 6. 跨天/重启后补更

```bash
adb shell am broadcast -a android.intent.action.BOOT_COMPLETED -p com.duokan.calendar
adb logcat -d | grep BootReceiver
```

**预期结果**

```text
- 打印 mode=reboot
- 排了重启闹钟
- ★ 如果今天还没更新过 → 立即补更一次（会重启）
- ★ 如果今天已更新过 → 打印 "already up to date"，【不】重启
```

---

## 6b. 免重启模式【不排闹钟】（2026-12-29 新增）

**前提**：先在 App 里把「启用模式」切到 **免重启模式**。

```bash
# 1. 切到免重启模式后，看还有没有闹钟
adb shell dumpsys alarm | grep -A 3 "com.duokan.calendar"

# 2. 再切回重启模式，确认闹钟会重新排上
```

**预期结果**

```text
切到免重启模式：
- dumpsys alarm 里【没有】com.duokan.calendar 的闹钟
- 日志有 "免重启模式：不排每日闹钟" 或 "daily alarm cancelled"

切回重启模式：
- dumpsys alarm 里【有】RTC_WAKEUP 闹钟
```

**为什么这条重要**（老大明确要求「免重启模式跟闹钟无关」）：

```text
免重启链的跨天更新由路线丙模块自己在系统链内完成，
不依赖本 App 的闹钟或进程存活。
排了闹钟 → 每次触发都要 root 拷贝一次；
           设备未 Root 时全是白跑白刷日志，
           还会被系统反复拉起进程，徒增功耗。
```

---

## 7. 照片模式实测

```bash
# 放照片
adb push 你的照片.jpg /sdcard/mireader_photos/
```

**预期结果**

```text
- App 里「当前壁纸」显示文件名
- 点「立即重启」后，息屏是照片的灰阶版本
- ★ 竖构图照片不拉伸变形（center-crop）
- ★ EXIF 方向正确（竖拍照片不横倒）
- ★ 画面只有 16 级灰（不是彩色）
```

**验证灰阶**

```bash
adb pull /sdcard/mireader_standby_preview.png /tmp/p.png
python3 -c "
from PIL import Image; import numpy as np
a=np.array(Image.open('/tmp/p.png').convert('L')).ravel()
u=np.unique(a); print('灰阶级数:', len(u))
print('最大误差:', max(abs(u - np.round(u/17)*17)))
"
# 期望：灰阶级数 ≤ 16，最大误差 ≤ 8
```

---

## 8. 回退演练（测完必做）

```bash
# 8.1 只换 App（最轻）
./tools/rollback.sh apk

# 8.2 清状态
./tools/rollback.sh state

# 8.3 检查状态
./tools/rollback.sh check
```

**预期结果**

```text
- apk 分支：装回当前正式版构建产物，灰度补丁不受影响
- state 分支：pm clear，壁纸种类回到默认「日历」
- check 分支：显示 services.vdex 仍是「已打补丁」
```

**⚠️ 不要在实测中跑 `full` 和 `patch`** —— 它们会动系统分区、进 recovery，
只在真的需要抹掉/恢复灰度补丁时才用，且需要输入 yes 二次确认。

---

## 9. 收尾

```bash
git status                        # 确认工作区干净
adb logcat -d > /tmp/mireader-test.log   # 留一份完整日志
```

---

## 附：本次修复覆盖的 BUG 清单

| # | BUG | 影响 | 对应步骤 |
|---|---|---|---|
| 1 | 手动预览污染免重启链记账 | 切免重启后当天不更新 | 3 |
| 2 | 生成新图后预览框不刷新 | 预览永远显示旧图 | 2、3 |
| 3 | EXIF 方向漏 TRANSPOSE/TRANSVERSE/FLIP | 照片横竖颠倒 | 7 |
| 4 | Direct Boot 阶段读 SharedPreferences 崩溃 | 开机偶发崩溃 | 6 |
| 5 | 装 APK 触发自动重启 | 装完设备自己重启，打断测试 | 1 |
| 6 | 关键设置异步落盘竞态 | 切了不生效 | 2、5 |
| 7 | 闹钟重复排定 | 多余读盘 | 5 |
| 8 | 切换壁纸后预览图文不符 | 图文不一致 | 2 |
| 9 | reboot 失败被误判成功 | 今天不会再更新 | 4 |
| 10 | 回退目标指向旧基线 | 回退把 BUG 装回去 | 8 |
| 11 | `$VAR` 后紧跟中文标点 | Bash 变量名被吞，报错 | 8 |

自动回归检查：

```bash
python3 tools/verify_bugfix_20261229.py   # 25/25
python3 tools/verify_ui_scheme_b.py       # 45/45
python3 tools/verify_wallpaper_switch.py   # 15/15
```
