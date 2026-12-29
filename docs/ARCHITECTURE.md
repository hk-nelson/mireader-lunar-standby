# 架构与原理

## 一句话

改 `/system/framework/framework-res.apk` 里的 `photo5..8.png`，
让系统息屏时直接用我们的图；再用一个小 App 每天在设备端自动完成这件事。

---

## 息屏画面的真实构成

```text
息屏画面 = framework-res.apk 内 res/drawable-sw748dp-hdpi-v13/ 的 14 个资源
           photo5..8 + 其 _charging 变体
           + lunar_calendar_view_top_bg_1..4 + 其 _charging 变体
         + 系统自动叠加的日期层（左上角「26」+「2026年12月」，灰白字）
```

息屏画面由「两层全屏图」叠加：`photo5..8`（ImageView）与
`lunar_calendar_view_top_bg_*`（容器 background）都会出现，
充电时切到 `_charging` 变体。只改 `photo5..8` 会露出原厂底图。

- 系统日期层固定占左上角 **y=131~291, x=81~351**（1404×1872 坐标）
- 系统日期是**灰白字** → 日历图必须**深色底**
- 左上角必须**留白**，报头信息挪到右上

**所以能改 `framework-res.apk` 就够了**，不需要碰系统服务。

---

## 为什么只有这一条路

试过并**排除**的三条：

```text
❌ 动态 RRO overlay
   photo5..8 是 private 资源，Android 8.1 RRO 只能覆盖 public 资源
   → system_server 根本不用它

❌ 厂商「自定义息屏图」接口
   链路断在 persist.sys.mogu.wallpaper，只写属性没人读

❌ framework setCalendarView() / LunarCalendarView
   当前固件是死代码；LunarCalendarView 输出的是启动页海报
```

剩下唯一有实机证据能改变真实息屏的路线，就是改 `framework-res.apk`。

---

## 完整链路

```text
                     ┌─────────────────────────────────────┐
                     │  Android 系统（正常运行）             │
                     │                                     │
 05:33 AlarmManager  │   UpdateReceiver                     │
 (RTC_WAKEUP,        │     └→ CalendarUpdater.run()        │
  setExactAndAllow-  │        └→ RecoveryUpdater.runFull() │
  WhileIdle, 单次)   │             ├─ DarkCalendarBuilder │
                     │             │    └→ ProLayout        │
                     │             │       + AndroidPainter │
                     │             │    → 1404×1872 PNG    │
                     │             ├─ ZipPatcher           │
                     │             │    → 新 framework-res   │
                     │             ├─ 拷 ota_update.zip     │
                     │             │    → /cache/recovery/   │
                     │             ├─ 写 command            │
                     │             ├─ StateStore 落盘       │
                     │             │  （必须在 reboot 前）   │
                     │             └─ reboot recovery       │
                     └──────────────┬──────────────────────┘
                                    ↓
                     ┌─────────────────────────────────────┐
                     │  recovery                           │
                     │    读 command → 装 update.zip       │
                     │    → updater-script:                 │
                     │         cp /cache/recovery/mib/      │
                     │            new_fr.apk                │
                     │            → /system/framework/      │
                     │              framework-res.apk        │
                     │    → unmount /system                 │
                     │    → 自动重启回 Android              │
                     └─────────────────────────────────────┘
```

---

## 关键设计决策

### 1. OTA 包里不含 framework-res

传统做法：把改好的 71.8MB framework-res 打包进 OTA → 包巨大，每次都要重打。

本方案：OTA 包**恒定不变**（约 1.2MB），只包含
`update-binary` + `updater-script` + 证书。
真正的 `framework-res.apk` 由设备端 App 在运行时生成，放到
`/cache/recovery/mib/new_fr.apk`，recovery 只负责 `cp`。

**好处**：OTA 包只需签一次；每天变的只有那张 PNG。

### 2. App 不携带任何私钥

```text
assets/ota_update.zip   ← 预制好的、已经签名的 OTA 包（编译期产物）
```

App 运行时只做「拷贝」，不涉及签名。
App 自己的签名（platform key）只用于获得系统权限，与 OTA 包无关。

### 3. 「今天已更新」标记在 reboot 前写

reboot 之后进程立刻被杀，标记写在 reboot 之后就丢了。
所以必须通过 `preReboot` 回调，在触发重启**之前**落盘。

### 4. 幂等 + 失败冷却

```text
StateStore.last_update_day   今天是否已成功更新
StateStore.fail_count        连续失败次数，≥3 当天不再自动重试
```

防止 recovery 安装失败 → 开机 → 再装 → 再失败 → 无限重启。

### 5. 开机跨天补偿

`BootReceiver` 监听 `BOOT_COMPLETED`：
- 重新安排每日闹钟
- 检查今天是否已更新；没有则立即补一次

关机的日子不会漏更新。

---

## 源码结构

```text
app/src/com/duokan/calendar/

# ── 数据层 ──────────────────────────────────
LunarCalendar.java      农历算法（与 framework 交叉校验 5844 天零误差）
TermData.java           24 节气日期 + 节气月干支 13 段表
GanZhi.java             日干支（儒略日偏移）+ 年干支
YiJiTable.java          宜忌紧凑表 + 142 项词库
Festivals.java          固定/其他/动态节日 + 倒计时

# ── 渲染层 ──────────────────────────────────
Painter.java            绘图接口（平台无关）
ProLayout.java          版面逻辑（平台无关）
AndroidPainter.java     Android Canvas 实现 + 字体加载
DarkCalendarBuilder.java  日历壁纸生产入口

# ── 壁纸来源 ────────────────────────────────
WallpaperSource.java    日历/照片统一入口：EXIF 摆正、裁切、16 级灰量化
                        照片读取失败时回落到日历壁纸

# ── 部署层 ──────────────────────────────────
ZipPatcher.java         纯 Java 流式 ZIP 条目替换器
RecoveryUpdater.java    prepare + 拷 OTA + 写 command + reboot
CalendarUpdater.java    每日编排 + AlarmManager 调度
UpdateReceiver.java     每日触发
BootReceiver.java       开机重排 + 跨天补更
RouteCUpdater.java      免重启链的实验性 PNG 写入器（占位，未定稿）

# ── 状态与 UI ───────────────────────────────
StateStore.java         当日状态 + 失败计数 + 设置持久化
SetTimeReceiver.java    设置时间 / 查询状态 / 重置的广播入口
StatusActivity.java     设置页
UiKit.java              浅色设计令牌与控件
CalendarApp.java        应用入口
```

**分层的好处**：版面逻辑不依赖 Android，可以在桌面用 Java2D 验证；
换渲染后端不用动数据层。

---

## 双实现一致性

Python（Mac 端）与 Java（设备端）两套渲染器，共用同一份数据口径。

**数据口径基准**是 Python 的 `lunar_python` 库：

```text
农历月日 / 年干支 / 生肖 / 月干支 / 日干支 / 节气
ISO周数 / 年积日 / 月相 / 宜忌 → 4 个测试日期零差异
```

**版面一致性**用行投影程序化比对（不是肉眼看）：

```text
日期          Python  Java   结果
2026-12-26    25 块   25 块   最大位移 1px
2026-03-01    27 块   27 块   最大位移 1px
```

---

## 性能

```text
生成 PNG（1404×1872）      < 1 秒
改写 framework-res（71.8MB）约 4.5 秒
recovery 安装 + 重启         约 90 秒
```

---

## 机型适配

代码里机型相关只有三处：

```text
1. updater-script: assert(getprop("ro.product.device") == "virgo-perf1")
2. 资源目录: res/drawable-sw748dp-hdpi-v13/
3. 画布尺寸: 1404×1872（基准系 758×1024，scale = 1.828）
```

**小米多看一代（6 寸 758×1024）** 需要改：
资源目录 → `drawable-sw572dp-hdpi-v13`，
画布 → 758×1024，
`assert` 里的 device 名 → `virgo`。

`ProLayout` 里的坐标是**基准系**（758×1024），
`AndroidPainter` 负责缩放到实际画布，所以换尺寸不用改版面逻辑。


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

## 设置页设计

白底黑字，参照 Android Settings 的 category 分区与信息层级。

### 配色令牌

```
页面底 / 卡片底      #FFFFFF
主文案               #1A1A1A
辅助文案             #6B6B6B
分组标签 / 箭头      #9E9E9E
分割线               #E4E4E4
芯片 / 次按钮底       #F0F0F0
选中值底 + 字         #E0E0E0 + #000000
主按钮               #1A1A1A 底 + #FFFFFF 字
预览框底             #1A1A1A
```

全部落在 16 级灰阶内，无彩色。e-ink 上白底黑字对比最充分、功耗最低，
反相（深底白字）只留给主操作按钮。

### 布局要点

```text
标题（ActionBar 置空，避免与页面内标题重复）
息屏预览      280dp 宽，居中，高度用 weight 撑满
[ 日历 | 照片 ]  分段控件
设置分组      每项 = 主文案 + 右侧值 + 细分隔线
状态行        今天：… · 已更新 ✓ · 点此看详情
[ 生成预览 ] [ 立即重启 ]
```

预览框与说明文字同处一个**竖直**容器：水平容器里 `weight` 分配的是宽度，
高度为 0 的子 View 会完全不显示。

### 按钮语义

| | 生成预览 | 立即重启 |
|---|---|---|
| 出图 + 16 级灰量化 | ✓ | ✓ |
| 改写 framework-res | ✗ | ✓ |
| 重启设备 | ✗ | ✓ |
| 写「今天已更新」记账 | ✗ | ✓ |
| 息屏画面生效 | ✗ | ✓ |

「生成预览」仅写入 `/sdcard/mireader_standby_preview.png` 并刷新预览框，
不碰系统资源、不重启、记账不变。「立即重启」才是让息屏画面生效的操作。
