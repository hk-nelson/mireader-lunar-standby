# 架构与原理

## 一句话

改 `/system/framework/framework-res.apk` 里的 `photo5..8.png`，
让系统息屏时直接用我们的图；再用一个小 App 每天在设备端自动完成这件事。

---

## 息屏画面的真实构成

```text
息屏画面 = framework-res.apk 内 res/drawable-sw748dp-hdpi-v13/photo5..8.png
         + 系统自动叠加的日期层（左上角「26」+「2026年12月」，灰白字）
```

- 系统日期层固定占左上角 **y=131~291, x=81~351**（1404×1872 坐标）
- 系统日期是**灰白字** → 日历图必须**深色底**
- 左上角必须**留白**，报头信息挪到右上

**所以能改 `framework-res.apk` 就够了**，不需要碰系统服务。

---

## 为什么只有这一条路

试过并**排除**的三条（详见 [PITFALLS.md](PITFALLS.md) 第 13 条）：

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
 05:10 AlarmManager  │   UpdateReceiver                     │
 (RTC_WAKEUP,        │     └→ CalendarUpdater.run()        │
  repeat 86400000)   │        └→ RecoveryUpdater.runFull() │
                     │             ├─ DarkCalendarBuilder │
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
LunarCalendar.java    1900–2100 农历算法（与 framework 交叉校验 5844 天零误差）
TermData.java         24 节气日期 + 节气月干支 13 段表
GanZhi.java           日干支（儒略日偏移）+ 年干支
YiJiTable.java        宜忌紧凑表 + 142 项词库
Festivals.java        固定/其他/动态节日 + 倒计时

# ── 渲染层 ──────────────────────────────────
Painter.java          绘图接口（平台无关）
ProLayout.java        版面逻辑（平台无关）
AndroidPainter.java   Android Canvas 实现 + 字体加载
DarkCalendarBuilder.java  生产入口

# ── 部署层 ──────────────────────────────────
ZipPatcher.java       纯 Java 流式 ZIP 条目替换器
RecoveryUpdater.java  prepare + 拷 OTA + 写 command + reboot
CalendarUpdater.java  每日编排 + AlarmManager 调度
UpdateReceiver.java   每日触发
BootReceiver.java     开机重排 + 跨天补更
StateStore.java       当日状态 + 失败计数
StatusActivity.java   状态面板 + 手动更新按钮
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
