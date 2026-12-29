# 小米多看 Pro 息屏日历

把小米多看 Pro（Android 8.1 / 电子墨水屏）的息屏画面改成农历日历，每天自动更新。
设备端自足 —— 不需要连电脑，不需要 cron。

---

## 工作原理

系统息屏画面来自 `/system/framework/framework-res.apk` 里的静态图片。本项目的做法：

```
App 生成 PNG（农历日历 / 照片）
  → 替换 framework-res.apk 中的 14 个息屏资源
     （photo5..8 + 其 _charging 变体 + lunar_calendar_view_top_bg_1..4 及其变体）
  → 打包成 OTA
  → recovery sideload 安装
  → 重启生效
```

只改 4 个资源不够：息屏画面由「两层全屏图 + 日期层」组成，
`photo5..8`（ImageView）与 `lunar_calendar_view_top_bg_*`（容器 background）都会出现，
充电时还会切到 `_charging` 变体。漏改会露出原厂底图。

### 关键事实

| 项目 | 值 |
|---|---|
| 设备 | 小米多看 Pro（codename `virgo-perf1`） |
| 系统 | Android 8.1.0 |
| 屏幕 | 1404 × 1872，16 级灰阶电子墨水屏 |
| 息屏资源 | `res/drawable-sw748dp-hdpi-v13/photo5..8.png` |
| 取图入口 | `PowerManagerService.setCalendarView()` → `LunarCalendarView` |
| 替换工具 | `tools/patch_framework_res.py` |
| OTA 打包 | `tools/build_ota.py` |

---

## 快速开始

### 1. 工具链

```bash
bash tools/fetch_toolchain.sh
```

下载 `build-tools`（aapt / d8 / zipalign / apksigner）和 `android.jar`（API 27）。

### 2. 签名密钥

App 需要 AOSP platform 密钥才能获得 `INSTALL_PACKAGES` / `REBOOT` 权限，
并以 `android.uid.system`（uid 1000）身份运行。本仓库不包含任何私钥，
详见 `docs/SIGNING.md`。

### 3. 构建 App

```bash
./build.sh /path/to/platform.p12
# 产物：build/calendar-lock.apk
```

### 4. 构建 OTA（一次性）

```bash
export MIREADER_UPDATE_BINARY=/path/to/update-binary
export MIREADER_DEVICE_CERT=/path/to/device.pem
export MIREADER_DEVICE_KEY=/path/to/device-key.pem
python3 tools/build_ota.py app/assets/ota_update.zip
```

### 5. 安装

```bash
adb install -r build/calendar-lock.apk
adb shell am start -n com.duokan.calendar/.StatusActivity
```

### 6. 触发一次（验证链路）

```bash
adb shell am broadcast -a com.duokan.calendar.action.UPDATE \
  --ez force true -n com.duokan.calendar/.UpdateReceiver
```

设备会重启一次，装完自动回来。验证：

```bash
adb shell md5sum /system/framework/framework-res.apk
```

---

## 每日更新时刻

设置页点击「重启闹钟」即可调整，跨重启保留。

```bash
# 设为 06:10
adb shell am broadcast -a com.duokan.calendar.action.SET_TIME \
  --ei hour 6 --ei minute 10 -n com.duokan.calendar/.SetTimeReceiver

# 查询当前设置
adb shell am broadcast -a com.duokan.calendar.action.SET_TIME \
  -n com.duokan.calendar/.SetTimeReceiver
# → mode=reboot wallpaper=calendar photo=0 last=(none)
```

> App 以 `android.uid.system` 身份运行，shared preferences 无法用 shell 或 `run-as` 读取。
> 状态查询只能走上述广播。

---

## 壁纸种类

| 类型 | 说明 |
|---|---|
| 日历 | 农历日期，默认 |
| 照片 | 自定义图片 |

照片放在 `/sdcard/MireaderWallpaper/`，支持 `.png` / `.jpg` / `.jpeg`，按文件名排序。
选择后固定显示该张，不轮播。

### 照片处理

设备在生成息屏图时自动完成 EXIF 方向校正、居中裁切、16 级灰阶量化。
照片读取失败时自动回落到日历壁纸，不会白屏。

若需在电脑端预先生成：

```bash
python3 tools/make_wallpaper.py <源图> <输出.png> --crop=low --enhance=bright
```

> **灰阶量化在哪一端做，取决于设备端是否自己做。**
> 本设备的 App 端会再量化一次，因此电脑端产物必须与其算法完全一致：
> Rec.601 亮度 `(r*77 + g*150 + b*29) >> 8`，16 级量化，`step = 255/15 = 17`。
> 其他设备（如 Kindle）应在电脑端**不要**量化 —— 实测 16 级抖动会让灰阶掉到 12 级。

---

## 设置页

白底黑字，主次分明。

```
熄屏壁纸
┌──────────────┐
│   息屏预览    │          280dp 居中，显示实际将写入的图
└──────────────┘
[ 日历 | 照片 ]
设置
▣  当前壁纸            日历 ›
◷  重启闹钟  02:35 ›
   到点自动更新息屏图
↻  启用模式      重启模式 ›
   重启模式 · 改写系统资源后重启
今天：… · 已更新 ✓ · 点此看详情
[ 生成预览 ]  [ 立即重启 ]
```

| 元素 | 色值 |
|---|---|
| 页面底 / 卡片底 | `#FFFFFF` |
| 主文案 | `#1A1A1A` |
| 辅助文案 | `#6B6B6B` |
| 分组标签 / 箭头 | `#9E9E9E` |
| 分割线 | `#E4E4E4` |
| 芯片 / 次按钮底 | `#F0F0F0` |
| 选中值底 + 字 | `#E0E0E0` + `#000000` |
| 主按钮 | `#1A1A1A` 底 + `#FFFFFF` 字 |
| 预览框底 | `#1A1A1A` |

设计依据：Android Settings 规范的 category 分区、细分隔线、主文案与
supporting text 分层；e-ink 上白底黑字最省电也最清晰，反相只留给主操作按钮。

### 两个按钮的分工

| | 生成预览 | 立即重启 |
|---|---|---|
| 出图 + 16 级灰量化 | ✓ | ✓ |
| 改写 framework-res | ✗ | ✓ |
| 重启设备 | ✗ | ✓ |
| 写「今天已更新」记账 | ✗ | ✓ |
| **息屏画面生效** | **✗** | ✓ |

「生成预览」只把图写到 `/sdcard/mireader_standby_preview.png` 供查看，
不碰系统、不重启、息屏画面不变。「立即重启」才是让画面真正生效的操作。

---

## 两种启用模式

| 模式 | 链路 | 每日更新机制 | 状态 |
|---|---|---|---|
| **重启模式**（默认） | 生成 PNG → 改写 framework-res → recovery 安装 → 重启 | 重启闹钟（AlarmManager 精确闹钟） | 正式版 v1.0.0 |
| **免重启模式** | 生成 PNG → root 写入运行时目录 → hook 系统原生 `LunarCalendarView` | 不排闹钟，跨天由路线丙模块负责 | 研究中（路线丙） |

免重启模式**不排闹钟**，切换过去会取消已排闹钟 —— 换图和跨天更新都由路线丙模块
接管，不依赖本 App 的进程存活，排了反而徒增功耗。

「壁纸种类」（显示什么）与「启用模式」（用哪条链生效）是两个独立维度。

免重启路线不再使用 App 自建悬浮层 —— 该路线已删除，原因是悬浮层与系统
`SuspendLogo` 窗口是两条平行显示链，存在图层顺序、刷新时序差异，且生命周期不绑定。

详见 `docs/ROUTE-DECISION.md` 与 `docs/route-c/ROUTE-C.md`。

---

## 工具

### 构建与部署

| 脚本 | 用途 |
|---|---|
| `tools/fetch_toolchain.sh` | 下载 aapt / d8 / zipalign / apksigner 与 android.jar |
| `tools/build_ota.py` | 打包 recovery 安装的 OTA |
| `tools/build_ota_asset.py` | 重新打包 App assets 里的 `ota_update.zip` |
| `tools/build_ota_vdex.py` | 打包灰度补丁用的 services.vdex OTA |
| `tools/patch_framework_res.py` | 把生成的 PNG 写进 framework-res.apk 的息屏资源 |
| `tools/patch_suspend_text_color.py` | 修复息屏日期文字「灰灰灰白」周期跳变（单字节 dex 补丁） |
| `tools/recovery_run.sh` | 在 recovery 中自动执行 update 包并重启回系统 |
| `tools/rollback_fr.sh` | 把 framework-res.apk 回退到指定版本 |
| `tools/rollback.sh` | 分层回退：`check` / `apk` / `state` / `patch` / `full` / `dryrun` |

### 图片

| 脚本 | 用途 |
|---|---|
| `tools/make_wallpaper.py` | 照片 → 息屏壁纸（裁切 + 增强 + 16 级灰量化） |
| `tools/render_lunar_standby.py` | 农历版面的 PNG 生成器（一代 758×1024 设计版，用于版面参考） |
| `tools/render_ui_preview.py` | 按真实 dp 渲染设置页效果图 |
| `tools/capture_standby.sh` | 抓取真实息屏画面（screenrecord → ffmpeg 抽帧） |

### 验证

| 脚本 | 用途 |
|---|---|
| `tools/verify_apk_meta.sh` | APK 版本号 / 签名指纹 / label / 包名 |
| `tools/verify_preview_gray.py` | 检查预览图的 16 级灰量化 |
| `tools/verify_sample_photos.py` | 检查三张原厂样张 |
| `tools/verify_ui_scheme_b.py` | 设置页结构与配色静态检查 |
| `tools/verify_wallpaper_switch.py` | 壁纸种类切换链路静态检查 |
| `tools/verify_bugfix_20261229.py` | 回归检查（覆盖一批已修复缺陷） |
| `tools/run_acceptance.sh` | 真机验收驱动脚本 |

静态检查全部可离线运行：

```bash
python3 tools/verify_bugfix_20261229.py
python3 tools/verify_ui_scheme_b.py
python3 tools/verify_wallpaper_switch.py
python3 tools/verify_sample_photos.py
```

---

## 回退

```bash
bash tools/rollback.sh check    # 查看状态（含灰度补丁是否在）
bash tools/rollback.sh apk      # 回退 App（日常用这个）
bash tools/rollback.sh state    # 清 App 设置
bash tools/rollback.sh dryrun   # 破坏性分支的静态预检（不碰设备）
```

`rollback.sh full` 会把 `services.vdex` 刷回原版，**同时移除灰度补丁**，
需显式确认。日常研究出错用 `apk` 或 `state` 即可。详见 `docs/DEPLOY.md`。

---

## 文档

| 文档 | 内容 |
|---|---|
| `docs/ARCHITECTURE.md` | 链路、源码结构、关键设计决策 |
| `docs/DEPLOY.md` | 部署、回滚、灰度补丁 |
| `docs/SIGNING.md` | 签名密钥准备 |
| `docs/SUSPEND-MECHANISM.md` | 系统息屏取图机制（反汇编结论） |
| `docs/ROUTE-DECISION.md` | 路线取舍记录 |
| `docs/route-c/ROUTE-C.md` | 免重启路线（LSPosed hook）方案 |
| `docs/KNOWN-ISSUES.md` | 已知问题 |

---

## 已知问题

**照片模式下，浅色壁纸左上角的白色日期文字不可见。**

系统日期文字颜色固定为白色，由 `LunarCalendarView` 绘制，App 侧无法控制。
三张原厂样张中两张受影响。

修复需改动系统日期绘制层并重刷系统资源，成本较高，当前不修。
详见 `docs/KNOWN-ISSUES.md`。

---

## 适用范围

已验证机型：**小米多看 Pro**（`virgo-perf1`，Android 8.1，7.8 寸 1404×1872）。

代码中机型相关的只有三处：updater-script 的设备断言、
资源目录 `drawable-sw748dp-hdpi-v13`、画布尺寸 1404×1872。

其他型号的息屏资源路径、分辨率、灰阶特性均不同，需重新适配。

---

## 免责声明

- 本项目**不包含任何私钥**，AOSP platform / device 测试密钥需自行从 AOSP 源码编译获取。
- 改写 `/system/framework/framework-res.apk` 会让设备失去 OTA 升级能力
  （recovery 会校验分区签名）。请先备份原厂 framework-res。
- 操作需要 root / recovery 权限，请自行评估变砖风险。

---

## License

MIT，见 `LICENSE`。第三方组件版权见 `NOTICE`。
