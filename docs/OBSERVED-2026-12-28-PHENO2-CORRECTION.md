# 现象 2 修正版：熄屏状态下日期如何跨日更新（2026-12-28 二次分析）

> ⚠️ **本文档修正了 `OBSERVED-2026-12-28.md` 现象 2 的结论。**
> 旧结论："系统每次熄屏重建视图，所以日期是点亮后才有" —— **错误**。
> 用户实测澄清：**持续熄屏跨日，第二天日期已经更新了。**

---

## 一、错误的来源

旧分析只看了 `showSuspendLogo → setCalendarView → new LunarCalendarView`，
得出"日期在熄屏那一刻算好，是静态值"。

**这个推理有个漏洞**：它假设"熄屏状态 = 系统完全冻结"。
但多看熄屏 ≠ CPU 停止运行。

---

## 二、真实机制（反汇编实证）

### 2.1 息屏图层是「资源位图 + 运行时 TextView」两层

```text
PowerManagerService.showSuspendLogo:()V          (424086)
  0x000b: invoke-direct showCustomWallPaper:()Z   → 恒返回 false（死路径，死代码）
  0x0011: sget  mCurrentWallpaperIndex
  0x0013: rem-int/lit8 v2, v0, #4        ← idx = index % 4
  0x0017: sget  mCurrentWallpaperIndex
  0x0019: add-int/lit8 v0, v0, #1        ← index 递增
  0x001b: packed-switch v2 → 4 个分支
            case 0 → resId = 0        ← 无图，只剩 top_bg
            case 1 → photo5
            case 2 → photo6
            case 3 → photo7
  0x001f: invoke-direct setCalendarView(resId, idx)
  0x0027: const/16 v3, #int 2006        ← TYPE_BOOT_PROGRESS? 实际是厂商自定义类型
  0x0032: const-string "SuspendLogo"
  → WindowManager.addView(view, "SuspendLogo")
```

```text
PowerManagerService.setCalendarView:(II)V
  0x0003: if-le v7, #2 → 跳过建视图    ← idx > 2 时不建日历视图
  0x002c: new LunarCalendarView(Context, Z, I, Z)   ← 每次都 new
```

```text
android.widget.LunarCalendarView（framework classes1.dex，完整方法表）
  public <init>(Context)
  public <init>(Context, Z)
  public <init>(Context, Z, I)
  public <init>(Context, Z, I, Z)
  private init()
  private initView(Context)
  private initView2(Context)
  private getDayofWeek(String)
  private getMonthEngStr(int)
  private getTitleBgResource(int)
  private getMonthDays(...)          ← 在 LunarCalendar 里
  public dip2px(float)
  protected onFinishInflate()
```

**★ 关键：整个类里没有任何定时器** —— 没有 `postDelayed`、没有 `Runnable`、
没有 `AlarmManager`、没有 `onDraw`、没有 `registerReceiver`。
它是**纯静态视图**，日期在构造时算一次。

```text
android.widget.LunarCalendar
  public <init>(Context)
  private initData()
  public getYear() / setYear(int)
  public getLunarMonth() / setLunarMonth(String)
  public getLeapMonth() / setLeapMonth(int)
  public getLunarDate(int,int,int,boolean)
  public getChinaDayString(int)
  public cyclical(int) / cyclicalm(int)
  public animalsYear(int)
  public getYear()
```

### 2.2 但系统有一个「每分钟 + 跨日」的时钟广播机制

**`AlarmManagerService$ClockReceiver`** —— 这是 Android 原生机制，但**这里用的是 AlarmManager 自己排的 RTC alarm，不是 Handler 定时器**：

```text
AlarmManagerService.<init>  (118f04 附近)
  0x0096: const-string "*alarm*"           ← mTimeTickSender
  0x00a6: const-string "android.intent.action.TIME_TICK"
  0x00a9: new Intent("android.intent.action.TIME_TICK")
  0x00b4: PendingIntent.getBroadcastAsUser(..., 0x5020, ...)
  0x00bc: const-string "android.intent.action.DATE_CHANGED"
  0x00bf: new Intent("android.intent.action.DATE_CHANGED")
  0x00cf: PendingIntent.getBroadcastAsUser(..., 0x2020, ...)
  0x00d7: new AlarmManagerService$ClockReceiver(this)
```

`0x5020` / `0x2020` 里含 `RTC_WAKEUP` 语义 —— **这是能在设备 standby 时把 CPU 唤醒的 alarm**。

```text
AlarmManagerService$ClockReceiver.scheduleDateChangedEvent:()V   (1563e8)
  0x0000: Calendar.getInstance()
  0x0004: System.currentTimeMillis()
  0x000b: const/16 v2, #11   ← Calendar.HOUR_OF_DAY = 11? 不，是分支常量
  0x0011: const/16 v2, #12
  0x0017: const/16 v2, #13
  0x001d: const/16 v2, #14
  0x0023: const/4 v2, #5  + v4 = 1     ← 月份分支：5 → 下个月1日？
  ...
  → set() 到下一个午夜 → 用 AlarmManager 排一个 alarm
```

（反汇编被混淆，具体常量需真机 logcat 确认，但**结构确定**：按当前时间算出下一个午夜并排 alarm。）

```text
AlarmManagerService$AlarmThread.run
  0x0060: iget mClockReceiver
  0x0062: invoke-virtual mClockReceiver.scheduleTimeTickEvent()
  0x0069: invoke-virtual mClockReceiver.scheduleDateChangedEvent()
  ← 时间变更后重排这两个事件
```

### 2.3 但 services.jar 里没有人在收到 DATE_CHANGED 后重绘息屏图

**这是最关键的一条否定证据：**

```text
sv_dump.txt（services.jar，1,873,910 行，全量反汇编）中
"android.intent.action.DATE_CHANGED" 出现位置：
  4828  (118f50)  ← AlarmManagerService 自己注册 PendingIntent
  520607 / 520651  ← AlarmManagerService 自己的分支
共 3 处，全在 AlarmManagerService 内部。

没有任何 system_server 组件注册 DATE_CHANGED 接收器去刷新 PowerManagerService 的息屏窗口。
```

也就是说：**AOSP 标准机制里，DATE_CHANGED 广播是发给普通 App 的（App 自己刷新 UI），
system_server 内部的息屏窗口并不监听它。**

### 2.4 那到底是什么让日期变了？

按可能性排序（**都需要真机 logcat 确认，不能只靠代码定论**）：

#### 假设 A：我们自己的 App 干的（★最可能）

**我们 App 在重启模式下，每天凌晨 05:10 自己就重启一次。**

```text
CalendarUpdater.UPDATE_HOUR = 5
CalendarUpdater.UPDATE_MINUTE = 10
CalendarUpdater.scheduleDaily(ctx, hour, minute)
  am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.getTimeInMillis(), pi)
```

**重启 → 重新走一次熄屏流程 → new LunarCalendarView → 日期 = 今天。**

老大观察到的"第二天日期已更新"，**很可能就是 05:10 那次每日更新重启造成的**，
而不是"熄屏状态下系统自己重绘了"。

时间线对得上：熄屏 → 05:10 alarm 唤醒 → App 生成当天图 → patch framework-res → 重启
→ 重启后熄屏 → 新的 LunarCalendarView → 日期已经是新的一天。

**⚠️ 这与现象 1 是同一个机制**（App 的每日重启），只是现象 1 里你看到的是"正在重启"，
现象 2 里你看到的是"日期已经变了"。

#### 假设 B：厂商 ROM 有额外的息屏定时重绘（未证实）

`nativeSetStandbyMode` / `nativeSetAutoSuspend` 是厂商私有 native，
**其具体行为无法从 Java 反汇编得知**。有可能厂商在 kernel 侧或某个 native 服务里
做了「午夜重绘息屏图」，但**在 services.jar 和 framework dex 里都没有对应的 Java 层证据**。

要证伪/证实需要：
- 真机 logcat，看午夜时刻是否有 PowerManagerService / native 层的日志
- 或抓 native 层（`libandroid_servers.so` 的 `nativeSetStandbyMode`）

#### 假设 C：设备其实没真正进入深睡

`mStandbyMode` 只写不读的地方很多，`nativeSetStandbyMode(0)` 可能只是设置标志，
实际 suspend 由 `mHalAutoSuspendModeEnabled` 控制。若没真挂起，CPU 一直在跑，
那么任何 Handler 定时器都能在午夜刷新。

**注意 `isNomalMode()` / `isSuperModeOpen()` 这对方法名与语义相反**：
```text
isNomalMode()      = (mStandbyMode == 0)
isSuperModeOpen()  = isNomalMode()      ← 名字像"超级省电模式"，实现却是"普通模式"
```
这种命名混乱在厂商 ROM 里常见，**不能靠方法名推断语义**。

---

## 三、结论

| 问题 | 答案 | 置信度 |
|---|---|---|
| 系统有没有「按时间变化更新壁纸」机制？ | **在 services/framework 的 Java 层：没有找到** | 中（有 3.4MB 反汇编覆盖 services 全量） |
| 日期为什么会跨日变？ | **最可能是我们自己的 App 05:10 每日重启造成的** | 中高（时间线吻合，但需 logcat 证实） |
| 厂商 native 层是否有午夜重绘？ | **未知，Java 层无法判断** | 低 |

**⚠️ 必须撤回的旧结论：**
> 旧文档写"熄屏 → 过一天 → 再点亮 → 视图重建 → 日期更新" —— **撤回**。
> 正确表述："日期跨日更新，与「我们 App 的每日重启」高度相关；系统的 Java 层没有
> 提供独立的息屏定时重绘机制。"

---

## 四、对 Kindle 的价值（结论也要收紧）

**不能说"Kindle 也有类似机制"。** 只能说：

- ❌ 多看这边**没有**找到"系统时间感知重绘息屏图"的 Java 层机制 → **不能作为 Kindle 的设计参考**
- ❌ 反而提供了一个**反面参照**：Android 上这种需求是靠「App 自己定时重启」实现的，很笨
- ✅ 有用的只有一点：**Kindle 上必须实测验证** —— 部署 `bg_ss00.png` 后跨日放置，
  看系统是否保留我们的图、是否露出系统原图、是否轮换

**Kindle 验证清单（部署后）**：
```text
① 连续熄屏/点亮 5 次，确认每次都是我们那张（ShuffleSS 暗示系统可能轮换 bg_ss??.png）
② 跨日放置 ≥24h，确认没有自动换图/回退
③ lipc-get-prop com.lab126.powerd preventScreenSaver  → 能否阻止息屏图刷新
```

---

## 五、下一步验证动作（真机，一次定位）

```bash
adb logcat -c
# 熄屏，跨过午夜，次日亮屏前 dump
adb logcat -d | grep -E "PowerManagerService|ysh|zxh_power|AlarmManager|ClockReceiver|DATE_CHANGED|TIME_TICK|RecUpdater|daily update|reboot"
```

**判读表**：
| 日志现象 | 结论 |
|---|---|
| 午夜附近有 `daily update start` / `RecUpdater` / `reboot` | **假设 A** —— 是我们 App 干的，系统没有独立机制 |
| 午夜附近有 `PowerManagerService` / `ysh`（厂商电源日志）但无 RecUpdater | **假设 B** —— 厂商 native 有重绘 |
| 午夜附近什么都没有，但日期变了 | **假设 C** —— 说明日期是绘制时才读时间（那我们的"LunarCalendarView 是静态"结论要重新审视）|

---

## 六、给自身项目的直接教训

**我们之前在 `RecoveryUpdater.java` 里已经写下的注释是错的**（第 51-57 行）：

```java
// showSuspendLogo 用 mCurrentWallpaperIndex % 4 选图，且每次熄屏 index+1
```
这个没错。但我们**从未验证过"日期跨日变化"的真正来源**，
而是默认"日期是系统静态画的"。

**现在应该做的**（跟本项目直接相关）：
1. 如果 App 的 05:10 每日重启就是日期更新的原因 → **现象 1 和现象 2 是同一个问题**，
   一次修复（让重启更准/更即时）能同时解决两个观察
2. 这也解释了为什么老大觉得"闹钟到点没立刻重启"很刺眼 ——
   **因为日期确实更新了，但重启被延后了**

---

## 附：文档清单

- `OBSERVED-2026-12-28.md` —— 现象 1 的详细分析（仍然有效）+ 现象 2 的**旧错误结论**（需以本文为准）
- 本文 —— 现象 2 的修正分析
- `SYSTEM-SUSPEND-MECHANISM.md` —— 厂商 standby 层机制
- `FIX-scheduled-update-skip.md` —— 「到点不重启」的旧根因
