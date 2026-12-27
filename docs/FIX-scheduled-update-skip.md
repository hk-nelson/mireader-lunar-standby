# 定时更新「到点不重启」问题修复（2026-12-27）

## 现象

在 App 里设定「每日自动更新时刻」后，到点设备**没有任何动静，不重启**。

## 现场日志

```
12-27 11:55:00.009 E ActivityManager: Sending non-protected broadcast
                        com.duokan.calendar.action.UPDATE from system uid 1000
                        pkg com.duokan.calendar
12-27 11:55:00.032 I UpdateReceiver: update triggered:
                        com.duokan.calendar.action.UPDATE last=2026-12-27
12-27 11:55:00.052 I CalUpdater: daily alarm scheduled at Mon Dec 28 11:55:00
12-27 11:55:00.053 I CalUpdater: already updated today (2026-12-27), skip
12-27 11:55:00.053 I UpdateReceiver: update result ok=true mode=reboot
```

结论：**闹钟是准点触发了**（`update triggered`），但更新流程在入口处被自己的去重判断挡掉，
所以既没生成新图也没重启。

## 根因

去重判断只有一个标记 `last_update_day`，但它被**两条路径共用**：

| 路径 | 原来写的标记 | 结果 |
|------|--------------|------|
| 手动点「立即执行重启更新」 | `last_update_day` | 当天被标记为「已更新」 |
| 定时任务（闹钟触发） | 读 `last_update_day` | 命中「今天已更新」→ skip |

也就是说：**手动更新一次，就顺带把当天定时任务也废掉了。**

复现条件：当天先手动更新过，再等定时任务到点。

## 修复

把「设备数据是否已是今天」和「今天的定时任务是否跑过」拆成两个独立标记：

```
last_update_day    = 设备上的壁纸数据是不是已经是今天的   （真实状态）
                     开机补更（BootReceiver）靠它判断要不要再跑
scheduled_run_day  = 今天的定时任务自己有没有已经跑过
                     定时任务的去重只看这个
```

代码：

- `StateStore`：新增 `markScheduledRunToday()` / `isScheduledRunToday()` /
  `scheduledRunDay()` / `setScheduledRunDay()` / `clearScheduledRunMark()`
- `CalendarUpdater`：`run(ctx, force, source)` 增加来源参数
  - `SRC_SCHEDULED`（默认，闹钟路径）→ 只跟 `scheduled_run_day` 去重
  - `SRC_MANUAL`（App 按钮路径）→ 跟 `last_update_day` 去重
- `StatusActivity` 的手动按钮改用 `SRC_MANUAL`
- `UpdateReceiver` 保持默认 `SRC_SCHEDULED`

### 附带修掉的第二个坑：标记写在 reboot 之后

`RecoveryUpdater.runFull()` 内部会触发 reboot recovery，**进程随即被杀**。
原先打算在 `doRun()` 成功返回后写定时标记 —— 那行代码根本执行不到。

现在把标记写入挪进 `runFull()` 的 reboot 前回调，和 `markUpdatedToday()` 放在一起。

并且该处改用 `commit()` 而非 `apply()`：`apply()` 是异步落盘，
在「几秒内进程被强杀」的窗口里可能来不及写完，标记丢失会导致
「同一天的定时任务被触发两次」。

## 验证（真机实测）

### 1. 定时任务准点触发并重启

设 12:05，用 `dumpsys alarm` 确认：

```
when=2026-12-27 12:05:00
window=0
```

到点后：

```
uptime → up 3 min          （设备确实重启了）
闹钟已自动重排到 2026-12-28 12:05:00
```

framework-res 内 14 项资源全部更新为当天 PNG：

```
photo5 / photo6 / photo7 / photo8
lunar_calendar_view_top_bg_1..4（各含 _charging）
全部 1404x1872，198664 bytes，md5 一致
```

### 2. 老大手动更新过的场景（核心回归）

构造状态：

```
last_update_day   = 2026-12-27   （手动更新过）
scheduled_run_day = 2026-12-26   （定时任务今天还没跑）
```

触发定时任务路径 → **设备重启了**（uptime up 0 min），未走 skip 分支。

事后状态：

```
scheduled_run_day = 2026-12-27   （定时标记正确写入）
last_update_day   = 2026-12-27
fail_count        = 0
```

## 调试入口

```bash
# 导出全部关键状态（离线也能查 logcat）
adb shell "am broadcast -f 0x20 \
  -a com.duokan.calendar.action.NOREBOOT \
  --es dumpstate 1 \
  -n com.duokan.calendar/.NorebootReceiver"

# 设定每日自动更新时刻
adb shell "am broadcast -f 0x20 \
  -a com.duokan.calendar.action.NOREBOOT \
  --es ut '12:30' \
  -n com.duokan.calendar/.NorebootReceiver"

# 切换显示模式
adb shell "am broadcast -f 0x20 \
  -a com.duokan.calendar.action.NOREBOOT \
  --es mode2 reboot|noreboot \
  -n com.duokan.calendar/.NorebootReceiver"

# 操纵定时任务标记（测试用）
adb shell "am broadcast -f 0x20 \
  -a com.duokan.calendar.action.NOREBOOT \
  --es setsched 2026-12-26   # 或 clear \
  -n com.duokan.calendar/.NorebootReceiver"
```

## 教训

任何「跨进程存活」的状态记账，都必须写在 **reboot 之前**，
并且用同步落盘（`commit()`），否则进程被杀时标记会丢。
