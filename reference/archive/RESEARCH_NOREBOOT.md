# 免重启自动更新 —— 方向研究成果（2026-12-26）

> 状态：**技术闭环已验证，视觉方案被用户否决，已回滚到 v8 原样。**
> 本文档保存完整研究成果，供后续查阅。**当前生产路线仍是「重启更新」。**

---

## 一、结论摘要

| 项 | 结论 |
|---|---|
| 免重启可行吗？ | ✅ 技术上完全可行，链路闭环 |
| 画面效果 | ❌ 用户否决（要求与 v8 一模一样） |
| 生产采用 | ❌ 暂不采用，保留「重启更新」为主路线 |
| 研究价值 | ✅ 关键机制全部摸清，可复用 |

---

## 二、目标需求（用户定义）

```text
A1：完全不重启
B2：按电源键后先更新，再真正熄屏
C ：按自然日比较，不是精确到时分秒
D ：允许更新过程短暂停顿
```

**已全部满足。**

---

## 三、系统机制（关键发现）

### 3.1 息屏图是运行时 View，不是静态 PNG

```text
PowerManagerService.showSuspendLogo()
  → showCustomWallPaper() 返回 0（厂商自己留的洞）
  → setCalendarView(index, mode)
  → new android.widget.LunarCalendarView(ctx, blackText, resId, charging)
  → WindowManager.LayoutParams(type = 2006, title = "SuspendLogo")
```

**每次熄屏都会新建 View。** 不是只贴一张静态图。

### 3.2 WMS 对 SuspendLogo 有特殊层级处理

实测（Android 8.1 / API 27 真机）：

```text
系统 SuspendLogo   type=2006  baseLayer=221000
本服务 SuspendLogo type=2010  baseLayer=261000   ← 更高
```

`title == "SuspendLogo"` 是关键。

### 3.3 系统 LunarCalendarView 的内部结构

```text
标题区：
  2026 年 12 月
  冬月十八            ← 超大
  2026年12月26日 星期六
  丙午年（马年）

日期格（LockScreenCalendarAdapter，每格）：
  LinearLayout
  ├─ TextView '30'    ← 公历数字
  └─ TextView '廿二'  ← 农历小字
```

系统视图是**米白底黑字**。它的 `initView` / `initView2` 会自己铺满底色并重画整块内容，**不是叠加层**。

> ⚠️ 早期 v8 代码注释假设「系统在静态图上叠一层日期」——**这个前提是错的**，
> 所以左上角留白永远空着。

---

## 四、免重启实现（已验证的完整方案）

### 4.1 架构

```text
com.duokan.calendar (sharedUserId=android.uid.system, uid=1000, persistent=true)
├─ StandbyCalendarService   常驻服务：窗口状态机 + 预生成 + WakeLock
├─ BootReceiver             开机拉起服务
└─ StatusActivity           状态面板 + 手动生成 + 预览导出
```

关键权限：`SYSTEM_ALERT_WINDOW`（建 type=2010 悬浮层）、`WAKE_LOCK`。

### 4.2 时序（实测真机日志）

**预生成后（最终形态）**：

```text
Going to sleep due to power button
  +16ms  检测到熄屏意图（isInteractive true→false）
  +17ms  今日已生成，直接复用缓存
  +17ms  悬浮层切为 VISIBLE
  +19ms  释放 WakeLock
系统 show logo begine 约晚 372ms
  → 全屏 damage → flush framebuffer to eink panel OK
```

**冷启动（无预生成）**：

```text
Going to sleep
  +52ms   检测熄屏意图
  +300ms  内容生成完成
  释放 WakeLock
  系统建窗晚 128ms
  全屏 damage
  flush framebuffer to eink panel OK
```

### 4.3 三种熄屏信号的实测对比

| 信号 | 相对按键延迟 | 能否用 |
|---|---|---|
| `PowerManager.isInteractive()` 变 false | **+33ms** | ✅ 最佳，早 344ms |
| `ACTION_SCREEN_OFF` 广播 | +419ms | ❌ 比 e-ink flush 晚 300ms |
| `IInputManager.monitor` | — | ❌ Android 8.1 无此方法 |
| AccessibilityService `onKeyEvent` | — | ❌ 电源键/音量键都不触发 |
| `MONITOR_INPUT` 权限 | — | ❌ 8.1 已移除该权限定义 |

**结论：用 `isInteractive()` 轮询（30ms 间隔），不用广播。**

### 4.4 遮挡控制

```text
平时：悬浮层 GONE → mHasSurface=false，零开销零遮挡
熄屏前：切 VISIBLE
唤醒（ACTION_SCREEN_ON）：立刻切回 GONE
```

实测唤醒后 App 层 `visibleRegion=[0,0,0,0]`，完全退出合成。

### 4.5 WakeLock 的必要性与副作用

```text
SCREEN_BRIGHT_WAKE_LOCK | ON_AFTER_RELEASE
```

- **必要**：不持有时系统立即熄屏，来不及生成内容。
- **副作用**：会阻止屏幕自动熄灭。
- **解法**：
  1. 预生成（把生成成本挪到空闲时刻，熄屏时只切可见性，0ms）
  2. `HOLD_MAX_MS = 30000` 超时自动释放

设备 `screen_off_timeout` = 30 分钟，副作用可接受。

---

## 五、走过的弯路（重要教训）

### 5.1 教训一：左上角留白是构图的一部分

**我犯的错**：把「画面自足」当成「左上角必须补内容」。

- 实现了自绘左上角日期区（大日号 + 年月 + 农历/星期三行）
- 做了 4 个候选（A 三行 / B 两行 / C 紧凑 / blank 留白）给用户选
- **用户全部否决**，明确要求「要 v8 版本一模一样的效果」

**最终处理**：完全回滚，左上角保持 v8 原样的纯留白。

> 免重启方案里整屏悬浮层已盖住系统息屏图（z=261000 > 221000），
> 画面本就自足，**不需要再补任何东西**。
> 留白让右上角的月/年/农历/周数成为唯一焦点，这是 v8 观感好的原因之一。

**技术可行 ≠ 用户想要。**

### 5.2 教训二：v8 的格内农历本来就可见

**我犯的错**：以为 v8 的 13px/MID=150 农历「真机几乎看不见」，于是放大到 16px/SUB=190 并压缩 gap 8→6。

**程序化复核打脸**：

| | 农历字高 | 数字↔农历间隙 | 农历灰度中位 |
|---|---|---|---|
| v8 | 28px | **17px** | 138 |
| 改后 | 32px | **12px** | 177 |

- v8 农历段 5810 个像素、灰度中位 138，黑底上**清晰可读**
- 提亮 + 压缩间隙 → 数字和农历挤成一团 → **观感更差**

> **改动前先量化现状。** 「看不见」这个判断必须用像素数据验证，不能靠印象。

### 5.3 教训三：e-ink 的 screencap 不可信

`screencap` 无法捕获真实 e-ink 息屏帧（亮屏时全白/全黑，灭屏时全黑）。
**唯一可靠手段**：从 App 导出 PNG（`/sdcard/mireader_standby_preview.png`）+ 程序化像素分析。

### 5.4 教训四：adb input tap 在这台 e-ink 设备上不可靠

按钮经常点不动。解法：改成 Activity 启动即自动生成并导出，不依赖点击。

---

## 六、代码位置

```text
<项目工作目录>/
├─ app/src/com/duokan/calendar/
│  ├─ StandbyCalendarService.java   免重启主实现（窗口状态机 + 预生成 + WakeLock）
│  ├─ BootReceiver.java             开机拉起服务
│  ├─ StatusActivity.java           状态面板 + 预览导出
│  ├─ StateStore.java               自然日状态（standby_content_day）
│  ├─ DarkCalendarBuilder.java      1404×1872 Bitmap 构建入口
│  ├─ ProLayout.java                版面（含 PRO_MODE 左上留白决策记录）
│  ├─ Painter.java / AndroidPainter.java   Canvas 绘制
│  └─ LunarCalendar.java            农历算法（1900–2100）
├─ build.sh
└─ reference/
   ├─ RESEARCH_NOREBOOT.md          ← 本文档
   └─ images/                       真机验证图

<脚本目录>/
├─ mireader_cal_design.py           Python 权威版渲染（--topstyle 控制左上角）
└─ oracle.py                        交叉校验
```

---

## 七、验证产物

| 文件 | MD5 | 说明 |
|---|---|---|
| `reference/images/device_installed_photo5_v8.png` | `3b6177351da367153f2bcf4bf640de7d` | v8 真机基准图 |
| `reference/images/device_installed_photo5_v11_reboot.png` | `3b6177351da367153f2bcf4bf640de7d` | 回滚后验证，与上者**逐字节相同** |
| `reference/images/python_2026-12-26_v8.png` | — | Python v8 |
| `reference/images/python_2026-12-26_v11.png` | — | Python 回滚后，与 v8 **全图差异 0.0%** |

---

## 八、重启闭环验证结果（2026-12-26 21:44–21:48 已实跑）

### 8.1 恢复原厂

```bash
bash ~/.hermes/scripts/mireader_restore_stock_v2.sh
```

> ⚠️ `mireader_restore_stock.sh`（旧版）有编码问题，报
> `MODE: unbound variable`。用 v2 版替代。
> v2 版等价实现，绕开了原脚本的坑。

过程：

```text
21:40:49  platform 签名原版 framework-res
21:40:50  打包 recovery 安装包
21:40:50  写 /cache/recovery/command → reboot recovery
21:42:32  recovery 自动装完并重启回 Android
21:42:41  ✅ md5 校验通过
```

恢复后：

```text
/system/framework/framework-res.apk = 8fa3a1049add3d123388c70cf63b802d
```

### 8.2 重启更新链闭环

```bash
adb shell "am broadcast -a com.duokan.calendar.action.UPDATE --ez force true \
  -n com.duokan.calendar/.UpdateReceiver"
```

```text
21:44  广播 force=true
       → DarkCalendarBuilder 生成当天 1404×1872 PNG
       → ZipPatcher 写进 framework-res.apk 的 photo5..8
       → 拷 assets/ota_update.zip 到 /cache/recovery/update.zip
       → 写 /cache/recovery/command
       → reboot recovery
21:47  recovery 自动安装 → 自动重启回 Android
21:48  framework-res = 9c03560a30879ba10ac8727618070c45
```

**装入图的硬核对**（从设备 pull 回 framework-res，解包提取 photo5）：

```text
res/drawable-sw748dp-hdpi-v13/photo5.png
  md5 = 3b6177351da367153f2bcf4bf640de7d
  size = 1404×1872
  ← 与 v8 基准图 device_installed_photo5_v8.png 完全一致
```

### 8.3 幂等验证

重启回来后：

```text
I/CalUpdater: already updated today (2026-12-26), skip
I/BootReceiver: already up to date
```

**不会无限重启循环。** ✓

### 8.4 两条链并存状态

```text
重启链闹钟：RTC_WAKEUP  com.duokan.calendar.action.UPDATE
              when = 2026-12-27 05:10:00
              repeatInterval = 86400000
免重启链：StandbyCalendarService 已在跑
状态键隔离：last_update_day / standby_content_day
```

---

## 九、明天的验证计划（跨自然日自动更新）

**已具备条件**（2026-12-26 收尾状态）：

| 项 | 状态 |
|---|---|
| 设备 framework-res | 已是 v8 图（手动 force 已装入） |
| 每日闹钟 | 2026-12-27 05:10:00，`repeatInterval=86400000` |
| 重启更新链 | ✅ 完整可用（已实跑闭环） |
| 免重启服务 | ✅ 常驻运行中 |
| 幂等保护 | ✅ 验证通过 |

**明天要验的核心：跨自然日自动触发**

```text
05:10  闹钟触发 → isUpdatedToday("2026-12-27") = false
      → 生成 12-27 的图 → patch → recovery → 重启
      → 重启后 photo5 应为 12-27 的内容
      → 且 "already updated today (2026-12-27), skip" 不重复跑
```

**怎么判断成功**：

```bash
# 1. 新的 photo5 md5 应不同于 3b617735...（12-26 的图）
adb pull /system/framework/framework-res.apk /tmp/fr_1227.apk
# 解包提取 photo5 → 导出 PNG → 程序化对比

# 2. 日志应显示走完整链
adb logcat -d | grep -E "CalUpdater|RecUpdater"
```

**风险点**：

- 05:10 时设备若在深度待机，AlarmManager 的 `RTC_WAKEUP` 会唤醒它 → 应无问题
- 若前一天已经失败，`fail_count` 达 3 会跳过当天重试（防死循环），需手动清
- 跨日后免重启链也会预生成新图（两条链独立，互不干扰）

---

## 十、待办

- [x] 保存「免重启方向」研究成果
- [x] 设备恢复到「需重启才生效」状态
- [x] 重启更新闭环实跑验证通过
- [ ] 明天 05:10 验证跨自然日自动更新
- [ ] 归档本文档到 skill（`ereader-customization` → references/）

---

*文档创建：2026-12-26 | 设备：[REDACTED] | Android 8.1 / API 27 / 1404×1872*

