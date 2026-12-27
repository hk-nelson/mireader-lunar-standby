# 免重启路线的跨天更新（2026-12-27 第二轮研究）

> 目的：把免重启路线从「显示等价」推进到「能自己跨天更新」。
> 结论：**已实现并通过真机验收**（含跨天抓帧视觉确认）。

---

## 一、动因：原来的设计有单点依赖

免重启路线最初的设计是「常驻服务自己 poll 跨天」：

```text
进程活着 → poll（每 30s）→ isStandbyContentToday() == false → primeContent() 生成新图
```

问题在于 `poll` 是 `Handler.postDelayed`，**住在进程内存里**：

```text
进程被系统回收
  → poll 消失，当天图不再更新
  → START_STICKY 请求 AMS 重建进程
  → 但新进程是后台的 → AMS 拒绝后台启动 Service（本 ROM，system uid 也无豁免）
  → 服务起不来，息屏壁纸永久停更
```

这跟「开机自启失败」是同一堵墙。

---

## 二、改动：免重启模式也排每日精确闹钟

复用方案 A 已经验证过的定时基础设施，**终点不同**：

```text
方案 A：AlarmManager → UpdateReceiver → CalendarUpdater.run()
        → 生成 PNG → patch framework-res → recovery → 重启

免重启：AlarmManager → UpdateReceiver → NorebootUpdater.run()
        → 生成 PNG → 写 standby_bg.png → reload 悬浮层
        （设备不重启）
```

`UpdateReceiver` 本来就按 `display_mode` 分派，所以骨架是现成的，缺的是「免重启模式不排闹钟」这条人为限制。

### 改动清单

| 文件 | 改动 |
|---|---|
| `CalendarUpdater.applyScheduleForMode()` | 两种模式**都**排闹钟（原来免重启模式取消闹钟） |
| `CalendarUpdater.rearmNextDay()` | 去掉免重启模式的提前 return |
| `BootReceiver` | 免重启分支也调 `scheduleDaily()`（设备重启后 AlarmManager 闹钟会被清空） |
| `CalendarApp.onCreate()` | 免重启模式也补排闹钟（进程被杀后 AlarmManager 闹钟会一并被取消） |
| `NorebootUpdater.run()` | 判重改用 `standby_content_day`，不再用 `last_update_day` |
| `NorebootUpdater.run()` | 不再写 `last_update_day` |

常驻服务的 poll 跨天检测**保留**，作为第二条兜底路径。

### 为什么必须拆开记账

`last_update_day` 的语义是「**设备上的方案 A 壁纸数据**是否已是今天」。
免重启链从不改 framework-res，两条链共用这个标记会互相污染：

```text
在重启模式更新过 → last_update_day = 今天
  → 切到免重启 → 闹钟触发 → 判「今天已更新」→ skip → 图不生成   ❌

免重启模式写了 last_update_day = 今天
  → 切回重启模式 → 定时任务判「今天已更新」→ skip → 不刷方案 A   ❌
```

免重启链用自己的 `standby_content_day`（「免重启用的那张图是不是今天的」）。

---

## 三、验收记录（真机）

### 3.1 闹钟触发不重启

```text
14:03:00  UpdateReceiver: update triggered
14:03:00  CalUpdater: daily alarm scheduled at Mon Dec 28 14:03:00（重排成功）
14:03:01  NorebootUpdater: png written: standby_bg.png 198664 bytes
14:03:01  CalUpdater: 常驻服务已拉起（startForegroundServiceAsUser）
14:03:01  StandbyCalendar: 收到重载信号 → 重载已有图
14:03:01  UpdateReceiver: update result ok=true mode=noreboot
```

`/proc/uptime` 确认设备未重启。

### 3.2 冷启动（进程已死）

```text
am force-stop com.duokan.calendar        → pid 为空，包 stopped=true
am broadcast -f 0x20 -a ...action.UPDATE  （模拟闹钟冷唤醒）
  → Start proc 2948:com.duokan.calendar/1000 for broadcast .../UpdateReceiver
  → CalendarApp.onCreate → 补排闹钟 ✅
  → StandbyCalendar: Service 启动 → 已切换为前台服务 → 悬浮层已建立 ✅
```

**这是本次最有价值的一条发现**：在刚被拉起、**没有任何前台 Activity** 的进程里，
`startForegroundServiceAsUser` 成功了。

原因：Android 的后台执行限制对「**正在处理广播**」的 App 有临时豁免窗口。
这解释了为什么「开机广播」不行（开机广播里启 Activity 撞墙）而「闹钟广播」行。

### 3.3 跨天（真实跨天验证）

无 root 改不了 RTC，改用**时区**制造跨天（本地日期从 12-27 变成 12-26）：

```text
setprop persist.sys.timezone Etc/GMT+11   → 设备日期 2026-12-26
```

> 注意：改时区**不会**影响已运行进程里的 `SimpleDateFormat`（JVM 默认时区在进程启动时固定），
> 所以必须让进程重建才能观察到跨天。这也正好符合真实场景（跨天时进程多半已经重启过）。

```text
am force-stop com.duokan.calendar        → 进程死
am broadcast -f 0x20 -a ...action.UPDATE  → 冷启动

12-26 19:07:35  UpdateReceiver: update triggered
12-26 19:07:35  NorebootUpdater: === noreboot update start 2026-12-26 ===
12-26 19:07:36  NorebootUpdater: png written: standby_bg.png 204610 bytes
12-26 19:07:36  NorebootUpdater: reload signal sent
12-26 19:07:37  StandbyCalendar: 今日内容已生成 204610 bytes
                standby_day = 2026-12-26 ✅
```

图大小 `198664 → 204610 bytes`，说明**真的生成了新日期的图**，不是复用旧文件。

### 3.4 息屏显示跟着跨天（真实暗帧视觉确认）

```text
capture_standby.sh /tmp/xt26 → 18 帧，mean=26.76
vision 读帧结果：日期 26；月历中高亮 26 号；农历冬月十八
```

息屏画面显示的是 **12-26** 的日历。

### 3.5 方案 A 未被破坏

切回 reboot 模式后，闹钟触发 → recovery 安装 → 重启：

```text
12-27 14:12:17  recovery: Recovery image already installed
（重启后）
framework-res md5 = eb1c43834382cf23d07760feda7d0f15   ← 与原版一致
scheduled_run_day = 2026-12-27   ← 定时任务标记正确更新
```

---

## 四、跨天更新的完整保障网

现在免重启路线的跨天更新有**三条独立触发路径**，任一生效即可：

```text
① 闹钟路径（不依赖进程存活）
   AlarmManager → UpdateReceiver → NorebootUpdater.run() → 图 + reload

② 进程启动路径
   进程启动 → CalendarApp.onCreate → 服务 onCreate → primeContent()
   （只要进程被拉起来，跨天图就会自动生成）

③ 熄屏前路径（兜底）
   onPrepareSleep → isStandbyContentToday() == false → primeContent()

常驻 poll（第四条，亮屏期间每 30 秒检查）
```

触发源覆盖：
- 系统重启 → BootReceiver
- 进程被杀 → 闹钟到点拉起
- 进程被杀但设备没重启 → Application.onCreate 补排闹钟后拉起

---

## 五、遗留

| 项 | 状态 |
|---|---|
| 真正的自然跨天（0 点自动翻篇） | 未做 —— 用时区跨天做了等效验证，逻辑路径相同 |
| 服务被杀（不 force-stop）后的恢复 | 未单独验证 —— shell 无权杀 system uid 进程；force-stop 路径已验证 |
| 系统壁纸轮换（photo5..8） | 未复现 |
| 横屏 `photo5_land` / `photo6_land` | 未覆盖 |
