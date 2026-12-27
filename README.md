# 小米多看 Pro — 息屏农历日历（每日自动更新）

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

打开「日历息屏」App，底部有「每日自动更新时刻」，点开即时间选择器，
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
  render_lunar_standby.py         Mac 端渲染器（视觉基准）
  patch_framework_res.py          Mac 端 framework-res 补丁器
  export_assets.py                从 lunar_python 导出静态数据
  oracle.py                       Python 数据预言机（Java 字段基准）
docs/
  SIGNING.md                      密钥准备
  DEPLOY.md                       部署与排错
  ARCHITECTURE.md                 架构与原理
  LAYOUT.md                       版式规格
  PITFALLS.md                     踩过的坑（重要）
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
| [docs/NOREBOOT-ROUTE.md](docs/NOREBOOT-ROUTE.md) | 免重启路线：显示等价性验证、开机自启解法 |
| [docs/NOREBOOT-CROSSDAY.md](docs/NOREBOOT-CROSSDAY.md) | 免重启路线：跨天更新机制与真机验收 |

---

## 两种显示模式

App 界面里有开关，默认是 **重启（方案 A）**。

| 模式 | 链路 | 每日更新机制 |
|------|------|-------------|
| **重启（方案 A，默认）** | 生成 PNG → 改写 framework-res 14 项资源 → recovery 安装 → 重启生效 | AlarmManager 精确闹钟 |
| **免重启（可选）** | 生成 PNG → App 常驻前台服务 + 悬浮层直接显示 | AlarmManager 精确闹钟 → 生成 PNG → 重载悬浮层 |

两种模式互斥运行，且**都排每日精确闹钟**（不依赖进程存活）：

```text
reboot  → 闹钟 → recovery → 重启
noreboot → 闹钟 → 生成 PNG → reload 悬浮层 → 不重启
```

两条链的记账完全隔离（`last_update_day`/`scheduled_run_day` vs `standby_content_day`），互不污染。

免重启模式已通过真机验收：真实息屏显示、指定日期换图、开机自启、
每日闹钟到点更新、跨天更新、模式互斥切换。
详见 [`docs/NOREBOOT-ROUTE.md`](docs/NOREBOOT-ROUTE.md)。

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
