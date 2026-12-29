# 小米多看 Pro — 息屏农历日历（每日自动更新）

> **正式版 v1.0.0**　·　发布日期 2026-12-29　·　tag `v1.0.0`
> 分支策略、回退方式、正式版与测试版的隔离规则见
> [`docs/VERSION-POLICY.md`](docs/VERSION-POLICY.md)

把小米多看电纸书（MiBook Pro / `virgo-perf1`）的息屏画面换成农历日历，
**每天自动更新，不需要电脑、不需要 USB 线**。

![息屏效果](reference/images/device_installed_photo5_v7.png)

---

## 这是什么

一套**设备端自足**的方案：

```text
每天定时  AlarmManager 精确触发（默认 05:33，可改）
  → App 自己生成当天农历 PNG（1404×1872）
  → App 自己改写 /system/framework/framework-res.apk 里的 14 个息屏资源
     （photo5..8 + photo5/6_charging + lunar_calendar_view_top_bg_1..4 及其 charging 变体）
  → App 拷一份预制 OTA 包到 /cache/recovery/
  → App 自己 reboot recovery
  → recovery 自动安装 → 自动重启回 Android（约 90 秒）
```

手机/平板上装一个 App 就完事了，之后再也不用碰电脑。

> **为什么是 14 个而不是 4 个？**
> 系统的息屏画面实际由「两层全屏图 + 日期层」组成：
> `photo5..8`（ImageView）与 `lunar_calendar_view_top_bg_*`（容器 background）
> 都会出现，充电时还会切到 `_charging` 变体。
> 只改 4 个会漏掉另一半，息屏时有时会露出原厂米白底图。
> 详见 [`docs/SOLUTION-A-RESOURCE-COVERAGE.md`](docs/SOLUTION-A-RESOURCE-COVERAGE.md)。

---

## 效果

| | |
|---|---|
| ![USB 基准](reference/images/usb_wallpaper_success.png) | ![设备端 Java 渲染](reference/images/java_2026-03-01.png) |
| Mac 端 Python 渲染（视觉基准） | 设备端 Java 渲染（实机装入） |

左右内容一致，结构逐块对齐（行投影比对，最大位移 1px）。

---

## 快速开始

### 1. 准备工具链

```bash
bash tools/fetch_toolchain.sh
```

会下载 `build-tools`（aapt/d8/zipalign/apksigner）和 `android.jar`（API 27）。

### 2. 准备签名密钥

App 需要 **AOSP platform 密钥**才能获得 `INSTALL_PACKAGES` / `REBOOT` 权限，
并以 `android.uid.system`（uid 1000）身份运行。

→ 见 **[docs/SIGNING.md](docs/SIGNING.md)**

### 3. 构建 OTA 包（一次性）

```bash
export MIREADER_UPDATE_BINARY=/path/to/update-binary
export MIREADER_DEVICE_CERT=/path/to/device.pem
export MIREADER_DEVICE_KEY=/path/to/device-key.pem
python3 tools/build_ota.py app/assets/ota_update.zip
```

### 4. 构建 App

```bash
./build.sh /path/to/platform.p12
```

### 5. 安装

```bash
adb install -r build/calendar-lock.apk
```

### 6. 触发一次（可选，验证链路）

```bash
adb shell am broadcast \
  -a com.duokan.calendar.action.UPDATE \
  --ez force true \
  -n com.duokan.calendar/.UpdateReceiver
```

设备会重启一次，装完自动回来。验证：

```bash
adb shell md5sum /system/framework/framework-res.apk
```

→ 之后每天定时自动进行。

---

## 改每日更新时刻

**设备端（推荐，不需要电脑）**

打开「熄屏壁纸」App，底部有「每日自动更新时刻」，点开即时间选择器，
选完立即重排闹钟，当场生效。

**adb**

```bash
# 改成 06:10
adb shell am broadcast -a com.duokan.calendar.action.SET_TIME \
  --ei hour 6 --ei minute 10 -n com.duokan.calendar/.SetTimeReceiver

# 查询当前设置
adb shell am broadcast -a com.duokan.calendar.action.SET_TIME \
  -n com.duokan.calendar/.SetTimeReceiver
```

时刻存在 `StateStore` 里，**跨重启保留**。改完后闹钟会排到下一个该时刻
（已过的时刻排到明天）。

---

## 设置页设计（v1.0.0 定稿）

界面是**唯一**的用户入口，2026-12-29 定稿为白底方案。

### 结构

```text
熄屏壁纸                    ← 页面大标题（ActionBar 已隐藏，避免重复）
┌──────────────┐
│              │
│   息屏预览    │            ← 280dp 宽，居中，显示实际将写入的图
│              │
└──────────────┘
[ 日历 | 照片 ]              ← 分段控件：壁纸种类
设置
▣  当前壁纸            日历 ›
◷  重启闹钟  02:35 ›
   到点自动更新息屏图
↻  启用模式      重启模式 ›
   重启模式 · 改写系统资源后重启
今天：2026-12-29 冬月廿一 · 已更新 ✓ · 点此看详情
[ 生成预览 ]  [ 立即重启 ]     ← 次 / 主
```

### 配色（全部 16 级灰，无彩色）

| 元素 | 色值 |
|---|---|
| 页面底 / 卡片底 | `#FFFFFF` |
| 主文案 | `#1A1A1A` |
| 辅助文案 | `#6B6B6B` |
| 分组标签 / 箭头 | `#9E9E9E` |
| 分割线 | `#E4E4E4` |
| 芯片 / 未选中值底 | `#F0F0F0` |
| 选中值底 + 字 | `#E0E0E0` + `#000000` |
| 主按钮 | `#1A1A1A` 底 + `#FFFFFF` 字 |
| 次按钮 | `#F0F0F0` 底 + `#1A1A1A` 字 |
| 预览框底 | `#1A1A1A`（内容区） |

设计依据：Android 官方 Settings 规范（category 分区 + 细分隔线 +
主文案/supporting text 分层 + 右侧当前值）；e-ink 上白底黑字最省电也最清晰，
反相只留给真正的主操作按钮。

### 两个按钮的分工

| | 生成预览 | 立即重启 |
|---|---|---|
| 出图 + 16 级灰量化 | ✓ | ✓ |
| 改写 framework-res | ✗ | ✓ |
| 重启设备 | ✗ | ✓ |
| 写「今天已更新」记账 | ✗ | ✓ |
| **息屏画面生效** | **✗** | ✓ |

「生成预览」只把图写到 `/sdcard/mireader_standby_preview.png` 供查看，
**不碰系统、不重启、息屏画面不变**。
「立即重启」才是让画面真正生效的操作。

---

## 息屏壁纸种类开关（v1.0.0 新增）

息屏画面可以选两类：

- **日历** —— 黑底农历图，App 每天自动生成（默认）
- **照片** —— 你预先导入的图片

### 怎么用

```text
1. 把图片放进外置存储根目录的 MireaderWallpaper/ 文件夹
   （adb push a.jpg /sdcard/MireaderWallpaper/）
2. 打开 App →「息屏壁纸种类」→ 点一下切到「照片」
3. 「照片选择」按钮点一下换下一张
4. 下次重启生效
```

### 「重启时生效」是怎么做到的

开关本身只写状态，**不立即生效**。真正读取发生在「生成壁纸」那一刻：

```text
手动重启   → StatusActivity → CalendarUpdater.run(SRC_MANUAL, force=true)
             → RecoveryUpdater.runFull → prepareOnly → WallpaperSource.build ← 读开关
闹钟定时   → UpdateReceiver → CalendarUpdater.run(SRC_SCHEDULED)
             → RecoveryUpdater.runFull → prepareOnly → WallpaperSource.build ← 读开关
```

两条路径汇聚到同一个 `prepareOnly`，只改一处就够，
不会出现「手动生效、定时不生效」的漏改。

### 照片的处理

照片会先读 EXIF 方向（手机拍的竖图才正），再等比缩放居中裁切铺满
1404×1872，最后**量化到 16 级灰阶**——因为 e-ink 只有 16 级灰，
不量化会出现色阶断层（一片片脏斑）。

照片读不出来时**自动回落到日历壁纸**，不会白屏也不会变砖。

### 选定后不会轮流显示

照片模式下，选定哪张，**息屏就一直显示哪张**，不轮流。

这跟日历模式的语义一致 —— 日历也是当天内容固定，
只是内容会随日期变化。

```text
手动点「照片选择」    → 换到下一张（循环）
其余任何时候          → 一直是你选的那张
闹钟触发              → 仍然是你选的那张
```

「每天自动换一张」没做，因为那会让「手动选定」失去意义，
两个需求互相冲突。

「每次熄屏都换一张」要分两种情况看：

- **重启链**（正式版默认）做不到 —— 息屏图是编译进 framework-res 的
  静态资源，换图必须改系统分区 + 重启。
- **免重启链（路线丙）**理论上做得到 —— 它 hook 系统原生 `LunarCalendarView`，
  换 Bitmap 就能换画面，不碰系统分区。

但免重启悬浮层路线已**彻底删除**（见
[`docs/ROUTE-DECISION-2026-12-29.md`](docs/ROUTE-DECISION-2026-12-29.md)），
主线改走路线丙（hook 系统原生 `LunarCalendarView`）。

路线丙跑通后，「息屏时换哪张」就变成了真问题 ——
而且那时是**接管系统自己那条链**，行为与原厂完全一致。
轮播与否，到那一步再定。

### 校验

```bash
python3 tools/verify_wallpaper_switch.py
```

静态链路校验 15 项，当前 **15 / 15 通过**。
（这是静态验证，不等于实机显示验证。）

---

## 回退

```bash
./tools/rollback.sh check   # 看当前状态（含灰度补丁是否在）
./tools/rollback.sh apk     # 只换回 App（日常用这个）
./tools/rollback.sh state   # 清空 App 状态
./tools/rollback.sh full    # 完整回退（App + vdex 原版）★ 会抹掉灰度补丁
./tools/rollback.sh patch   # 重刷灰度补丁（full 之后的反向操作）
```

> ⚠️ **`full` 会抹掉灰度补丁** —— 息屏日期文字会重新出现「灰灰灰白」周期。
> 脚本会在执行前列出完整影响清单并要求手输 `yes` 确认。
> 日常研究出错用 `apk` 或 `state` 就够。用了 `full` 之后用 `patch` 刷回来。

详见 [`docs/VERSION-POLICY.md`](docs/VERSION-POLICY.md)。

---

## 只想生成一张图？（Mac 端，不改设备）

```bash
pip install lunar-python pillow
python3 tools/render_lunar_standby.py \
  --date 2026-12-26 --dark --pro \
  --width 1404 --height 1872 --out /tmp/cal.png
```

纯 Python 实现，输出与设备端 Java 渲染结构一致。

---

## 目录结构

```text
app/
  AndroidManifest.xml            共享 UID android.uid.system
  src/com/duokan/calendar/*.java 17 个类
  assets/
    data_terms.txt                节气日期 + 月干支分段 + 节日表
    data_yiji.txt                 宜忌表 + 词库
    font_regular.otf / font_medium.otf
    ota_update.zip                预制签名 OTA 包（构建产物）
tools/
  fetch_toolchain.sh              下载 build-tools + android.jar
  build_ota.py                    生成预制 OTA 包
  build_ota_vdex.py               打包「替换 services.vdex」的 OTA（含回滚包）
  patch_suspend_text_color.py     息屏日期文字单字节补丁器 + 自检
  render_lunar_standby.py         Mac 端渲染器（视觉基准）
  patch_framework_res.py          Mac 端 framework-res 补丁器
  export_assets.py                从 lunar_python 导出静态数据
  oracle.py                       Python 数据预言机（Java 字段基准）
  recovery_run.sh                 推包 → recovery → 自动重启
  grab_dark_frame.py              抓真实息屏暗帧（e-ink）
  capture_standby.sh              息屏抓帧（shell 版）
  rollback_fr.sh                  framework-res 一键回退
docs/
  SIGNING.md                      密钥准备
  DEPLOY.md                       部署与排错
  ARCHITECTURE.md                 架构与原理
  LAYOUT.md                       版式规格
  PITFALLS.md                     踩过的坑（重要）
  FIX-screensaver-no-reboot.md    息屏闹钟到点不重启的修复
  FIX-suspend-text-color-cycle.md 息屏日期文字「灰灰灰白」的修复
reference/images/                 视觉基准与实机效果图
```

---

## 文档

| 文档 | 内容 |
|---|---|
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | 原理、链路、为什么其他路线不行 |
| [docs/SIGNING.md](docs/SIGNING.md) | 密钥从哪来、怎么签 |
| [docs/DEPLOY.md](docs/DEPLOY.md) | 部署步骤、排错、回滚 |
| [docs/LAYOUT.md](docs/LAYOUT.md) | 版式规格（坐标、字号、规则） |
| [docs/PITFALLS.md](docs/PITFALLS.md) | **踩过的坑，移植前必读** |
| [docs/SOLUTION-A-RESOURCE-COVERAGE.md](docs/SOLUTION-A-RESOURCE-COVERAGE.md) | 方案 A 覆盖的 14 项资源、备份与回退 |
| [docs/FIX-scheduled-update-skip.md](docs/FIX-scheduled-update-skip.md) | 「定时更新到点不重启」的根因与修复 |
| [docs/NOREBOOT-ROUTE.md](docs/NOREBOOT-ROUTE.md) | 免重启路线：**已判定失败**，悬浮层方案的完整记录（保留作反面参考） |
| [docs/NOREBOOT-CROSSDAY.md](docs/NOREBOOT-CROSSDAY.md) | 免重启路线：跨天更新机制与真机验收（当时有效，现随路线作废） |
| [docs/SYSTEM-SUSPEND-MECHANISM.md](docs/SYSTEM-SUSPEND-MECHANISM.md) | **系统息屏壁纸机制梳理**（反汇编还原 + 资源实读 + 新免重启方向） |
| [docs/FIX-screensaver-no-reboot.md](docs/FIX-screensaver-no-reboot.md) | 「息屏状态闹钟到点不重启」的根因与修复（wakelock + goAsync） |
| [docs/FIX-suspend-text-color-cycle.md](docs/FIX-suspend-text-color-cycle.md) | **息屏日期文字「灰灰灰白」周期问题**：根因、单字节 dex 补丁、刷入与验收 |
| [docs/FIX-always-reboot-on-alarm.md](docs/FIX-always-reboot-on-alarm.md) | 「闹钟到点必重启」的行为改动与验证 |
| [docs/route-c/ROUTE-C-LSPOSED-HOOK.md](docs/route-c/ROUTE-C-LSPOSED-HOOK.md) | **路线丙：LSPosed hook 原生息屏链** —— 可行性报告与落地方案（有同设备同固件先例） |

---

## 已解决的系统层问题

本项目除了做「息屏农历日历」，还解决了设备本身的两个系统层缺陷。
两者都需要改 `/system`，都用 recovery 刷入，都有完整回滚。

| 问题 | 根因 | 解法 | 文档 |
|---|---|---|---|
| **息屏状态下闹钟到点不重启** | `UpdateReceiver.onReceive` 起裸线程就 return → Android 8.1 判定 App 空闲 → 进程可回收 → CPU 深度休眠 → **线程被冻结**，直到下次真实唤醒才解冻 | 两道锁：`PARTIAL_WAKE_LOCK` **同步**获取 + `goAsync()` 吊住进程 | [FIX-screensaver-no-reboot.md](docs/FIX-screensaver-no-reboot.md) |
| **息屏日期文字「灰灰灰白」周期变化** | `PowerManagerService.setCalendarView()` 的 off-by-one：`index <= 2` 判定写成 2，实际应是 3 → 第 4 槽位走硬编码纯白 `0xffffffff` | **单字节 dex 补丁**：只改 `services.vdex` 内 1 字节（`12 20` → `12 30`），odex/art 原封不动 | [FIX-suspend-text-color-cycle.md](docs/FIX-suspend-text-color-cycle.md) |

### 关于第二个问题：为什么是「改 1 字节」而不是「重编整个 services」

```text
① 目标方法在出厂 ODEX 里标记为 NO CODE → ART 解释执行 dex 字节码
   → 改 dex 即生效，不需要重编 ARM 机器码
② 出厂 vdex 内 dex 的 header 校验和本来就不匹配 → ART 不校验它
   → 原位改 1 字节，不用重算 SHA-1/adler32
③ art 记录的是 odex 的校验信息，odex 不动 → art 也不用动
→ 最终只需替换 1 个文件：/system/framework/oat/arm/services.vdex
```

⚠️ 走过的弯路：用 `dex2oat` 重编虽然能生成**静态自洽**的 odex/vdex/art，
但全部方法变成 `NO CODE`（出厂约 4300 个方法有机器码），会让 system_server
几乎全解释执行。**「能生成自洽文件」≠「能刷机」。**

工具：

```bash
# 单字节补丁器（自带完整性检查）
python3 tools/patch_suspend_text_color.py services.vdex services.patched.vdex
python3 tools/patch_suspend_text_color.py --verify services.patched.vdex

# 打包 + 回滚包
python3 tools/build_ota_vdex.py services.patched.vdex ota_patch_vdex.zip
python3 tools/build_ota_vdex.py --rollback services.vdex.orig ota_rollback_vdex.zip

# 刷入
bash tools/recovery_run.sh ota_patch_vdex.zip
```

---

## 两种启用模式

App 界面里「启用模式」一行可切换，默认是 **重启模式**。

| 启用模式 | 链路 | 每日更新机制 | 状态 |
|------|------|-------------|------|
| **重启模式（默认）** | 生成 PNG → 改写 framework-res 14 项资源 → recovery 安装 → 重启生效 | **重启闹钟**（AlarmManager 精确闹钟） | ✅ **正式版 v1.0.0**，零视觉差异 |
| **免重启模式** | 生成 PNG → root 写入运行时目录 → LSPosed hook 系统原生 `LunarCalendarView` 显示，**不重启** | **不排闹钟** —— 跨天由路线丙模块自己在系统链内负责 | ⚠️ **路线丙**，研究中；未装 LSPosed 模块时只写图不显示 |

> **「重启闹钟」只有重启模式才排。**
> 免重启模式**不排闹钟**（切到免重启时会取消已排的闹钟）——
> 换图和跨天更新都由路线丙模块接管，不依赖本 App 的闹钟或进程存活。
> 排了反而会被系统反复拉起进程，徒增功耗。

> 「壁纸种类」（日历 / 照片）与「启用模式」是两个独立维度：
> 前者决定**显示什么**，后者决定**用哪条链生效**。

### 版本定位

```text
正式版 v1.0.0  =  重启模式              ← tag v1.0.0，分支 main / release/v1.0.0
测试版         =  路线丙（LSPosed hook）  ← 分支 route-c/lsposed-hook，研究中
```

路线丙在**独立分支**继续研究，不改动正式版；失败或变砖不影响正式版使用。
隔离规则见 [`docs/VERSION-POLICY.md`](docs/VERSION-POLICY.md)。

### 免重启模式（路线丙）

免重启模式**不再**使用 App 自建悬浮层 —— 那条路线已于 2026-12-29 **彻底删除**
（代码、Manifest 声明、相关权限全部清理干净）。

现在的免重启模式对接**路线丙**：LSPosed 在 system_server 内 hook 系统原生
`LunarCalendarView`，接管系统自己那条显示链，App 只负责把 PNG 写到约定的
运行时目录。

```text
App（RouteCUpdater）
  → 生成 1404×1872 PNG
  → root 写入 /data/system/epd-wallpaper/images/standby.png
  → 通知 system_server 走一次「唤醒 → 息屏」循环
       ↓
LSPosed 模块（system_server 内）
  hook LunarCalendarView.<init>
    after: ImageView.setImageBitmap(运行时 PNG)
       系统日期 TextView → GONE（日期已在 PNG 内）
       ↓
系统原链（不变）
  SuspendLogo 窗口 → LunarCalendarView → E Ink 提交
```

旧悬浮层路线为什么被判定失败：App 悬浮层是**覆盖在系统壁纸之上的独立
Surface**，与系统 `SuspendLogo` 窗口是两条平行的显示链，存在两处不可消除的
差异：

1. **显示不等价** —— 悬浮层走自己的 e-ink 提交路径，系统窗口命中 WMS 的
   `title=="SuspendLogo" && type==2006` 特殊分支（重排图层、清焦点、锁输入），
   图层顺序与刷新时序都不同；
2. **不稳定** —— App 悬浮层生命周期与系统窗口不绑定（服务可能被回收、
   进程被杀后 poll 停在内存里）。

系统侧机制、堵点与后续可行方向见
[`docs/SYSTEM-SUSPEND-MECHANISM.md`](docs/SYSTEM-SUSPEND-MECHANISM.md)。
路线丙的完整设计见
[`docs/route-c/ROUTE-C-LSPOSED-HOOK.md`](docs/route-c/ROUTE-C-LSPOSED-HOOK.md)，
决策记录见
[`docs/ROUTE-DECISION-2026-12-29.md`](docs/ROUTE-DECISION-2026-12-29.md)。

### 测试版路线：路线丙（LSPosed hook 原生息屏链）

> 定位：**测试版**，在 `route-c/lsposed-hook` 分支研究，不影响正式版。

不另建显示链，而是**接管系统自己那条链** —— 在 `system_server` 内 hook
`android.widget.LunarCalendarView` 构造函数，用 `setImageBitmap()` 换掉静态资源。

```text
Root（Magisk patch 自己的 boot）
  → LSPosed（作用域 Android Framework）
  → hook LunarCalendarView.<init>(Context,Z,I,Z)
  → 读 /data/system/epd-wallpaper/images/*.png
  → setImageBitmap → 原生 SuspendLogo 链显示 → E Ink 提交
```

**有同设备同固件的第三方实机先例**（`virgo-perf1` / `20220615-182206`），
本机 dex 解析确认 hook 签名一致。方案见
[`docs/route-c/ROUTE-C-LSPOSED-HOOK.md`](docs/route-c/ROUTE-C-LSPOSED-HOOK.md)。

> 免重启模式**不模拟**系统的壁纸轮换（`photo5..8` 索引），
> 也不覆盖横屏资源。方案 A 更稳，推荐日常使用。

---

## 适用范围

| | |
|---|---|
| ✅ 小米多看 Pro（`virgo-perf1`） | 7.8 寸 1404×1872 |
| ⚠️ 小米多看一代（`virgo`） | 6 寸 758×1024，需改资源目录与画布尺寸 |
| ❌ Kindle / 其他品牌 | 完全不同的链路 |

代码里机型相关的只有三处：updater-script 的 `assert(getprop("ro.product.device") == "virgo-perf1")`、
资源目录 `drawable-sw748dp-hdpi-v13`、画布尺寸 1404×1872。

---

## 免责声明

- 本项目**不包含任何私钥**。AOSP platform / device 测试密钥是公开的，
  但请自行从 AOSP 源码编译获取，详见 [docs/SIGNING.md](docs/SIGNING.md)。
- 改写 `/system/framework/framework-res.apk` 会让设备失去 OTA 升级能力
  （recovery 会校验分区签名）。**请先备份原厂 framework-res。**
- 操作需要 root / recovery 权限，请自行评估变砖风险。

## License

MIT
