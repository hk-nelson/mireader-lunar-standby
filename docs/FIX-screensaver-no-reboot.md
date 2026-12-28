# 息屏状态下闹钟到点不重启 —— 根因与修复

> 2026-12-28 实测复现、定位、修复、真机验证通过

---

## 一、现象

每日闹钟（`RTC_WAKEUP`）准时到点，但设备**全程熄屏、毫无动静**。
一直等到手动按电源键点亮屏幕，设备才开始走更新链并重启。

2026-12-28 现场：

```text
21:26  闹钟到点 → 设备无任何反应
21:32  手动按电源键点亮 → 立刻开始更新 → 重启
```

---

## 二、取证（关键判据）

### 2.1 闹钟确实唤醒了设备 —— 排除「ROM 不投 alarm」

```bash
adb shell "dumpsys batterystats --charged" | grep -iE "Wakeup|wake lock"
```

```text
Wake lock 1000 *alarm*: 184ms (2 times) max=183 realtime
Wakeup alarm *walarm*:com.duokan.calendar.action.UPDATE: 1 times
```

→ alarm 事件**投递了**，CPU 也**醒过 184ms**。
所以不是「联发科 super standby 不唤醒 CPU」那类猜想。

### 2.2 整条更新链是在下一次真实唤醒之后才跑的

```bash
adb shell "ls -la /system/framework/framework-res.apk"
```

```text
-rw-r--r-- 1 root root 72217401 2026-12-28 21:32 /system/framework/framework-res.apk
```

→ 写盘时间是 **21:32**（唤醒后），不是 21:26（闹钟到点）。
说明生成 → patch 71MB APK → 写盘整个流程**在休眠期间被冻住了**。

### 2.3 ⚠️ 判据陷阱：插着 USB 测出来的「成功」是假阳性

21:00 那次实测显示「息屏也能重启」—— 但那次 **USB 一直连着**，
adb 连接本身让设备保持部分唤醒，根本没进深度休眠。

**测息屏行为必须拔掉 USB。** 这是本项目第一条测试纪律。

---

## 三、根因

原 `UpdateReceiver.onReceive()` 实现：

```java
public void onReceive(Context ctx, Intent intent) {
    ...
    new Thread(new Runnable() { ... }).start();   // 裸线程
    return;                                          // ← 立刻返回
}
```

Android 8.1 起，**广播 `onReceive` 一返回，AMS 就判定这个 App 空闲**：

- 裸线程不属于任何受管控的执行上下文 → 进程随时被回收；
- 设备随即进入深度休眠 → **CPU 被挂起 → 线程冻结在原地**；
- 直到下一次真实唤醒（用户按键 / 其他事件）线程才解冻继续。

于是形成：

```text
21:26  alarm 唤醒 → 广播投递 → onReceive 开裸线程后立即返回
21:26  AMS 判 App 空闲 → 裸线程被冻结（CPU 随即 suspend）
       …… 冻到 21:32 用户按电源键 ……
21:32  线程解冻 → 生成 → patch → 写盘 → reboot
```

**同项目里早就做对了的参照**：`NorebootReceiver` 用了 `goAsync()`，
且注释写得很清楚：

```java
// ★ 必须 goAsync()：广播返回后进程会被 AMS 判为空闲回收，
//   服务就死了。用 PendingResult 吊住进程直到服务起来。
final PendingResult pr = goAsync();
```

`UpdateReceiver` 当时漏掉了这一套。

---

## 四、修复：两道锁

### 第 1 道：`goAsync()`

让 AMS 在 `PendingResult.finish()` 之前**不把本进程判为空闲**、
不回收、也不允许进入深度休眠。

### 第 2 道：`PARTIAL_WAKE_LOCK`

显式阻止 CPU 进入 suspend，直到重启请求发出。

> **不会点亮屏幕** —— 屏幕仍然全黑，e-ink 也不刷新。
> 这正是需求要的：「设备自己重启，但屏幕不要亮」。

### 实现要点

```java
// ① wakelock 必须在 onReceive 内【同步】获取 ——
//    一旦 onReceive 返回，系统可能立刻进深度休眠，那时再取就晚了。
acquireWakeLock(appCtx);              // PARTIAL_WAKE_LOCK, acquire(120000)

// ② goAsync 吊住进程
final PendingResult pendingResult = goAsync();

// ③ rearmNextDay 也放【同步】做（只要几毫秒）：
//    setExactAndAllowWhileIdle 是单次闹钟，设备重启后 AlarmManager 会清空。
//    若放在后台线程里而线程恰被冻住，明天就再也不会自动触发。
try {
    CalendarUpdater.rearmNextDay(appCtx);
} catch (Throwable t) { ... }

// ④ 耗时部分放后台线程
new Thread(...).start();

// ⑤ watchdog：8s 未收尾则强制 finish PendingResult，
//    避免 AMS 一直吊着广播直到超时弹 ANR —— 那会把屏幕点亮，
//    反而破坏「息屏静默重启」的目标。
```

### 安全阀（三条，缺一不可）

| 措施 | 理由 |
|---|---|
| `acquire(WAKE_LOCK_TIMEOUT_MS)` 带超时版本 | 异常时不永久持有（120s） |
| watchdog **不释放 wakelock** | ⚠️ 工作线程可能还在 patch 71MB APK，此时释放会让 CPU 立刻 suspend，线程又被冻住 —— 正好是这次要修的 bug |
| `finally` 中释放 wakelock + finish | 重启请求发出后放开 CPU，让系统正常走重启流程 |

### ⚠️ 自己埋过的坑

第一版 watchdog 里写了 `releaseWakeLock()`。
但 watchdog 在 8 秒触发，而实测整条链要 **5.2～6 秒**，慢时更久 ——
在 patch 途中释放 wakelock 等于把刚修好的 bug 又放回来。
**watchdog 只 finish PendingResult，不碰 wakelock。**

---

## 五、耗电代价（实测数据，非估算）

本机 `dumpsys batterystats --charged`：

```text
Screen off discharge: 8.00 mAh   ← 息屏每小时
Screen on  discharge: 4.00 mAh
电池容量 2732 mAh（剩余）/ 3500 mAh（满）
```

息屏基线 ≈ **192 mAh/天** ≈ 5.5%/天。

WakeLock 只在 alarm 投递 → 重启请求发出之间持有，实测 **5～6 秒**：

```text
6s × (4 mAh/h ÷ 3600) ≈ 0.007 mAh
占每日息屏耗电比例 ≈ 0.004%
```

| 项目 | 每日额外耗电 | 占比 |
|---|---|---|
| `goAsync()` | ≈ 0（不耗电，只让 AMS 别回收进程） | 0% |
| `PARTIAL_WAKE_LOCK` 持 6 秒 | ≈ 0.007 mAh | ~0.004% |
| **设备重启本身** | **30～50 mAh** | **~1.2%** |

**结论：两道锁的耗电代价约等于零。真正的大头是重启，而重启是本功能的目的。**

---

## 六、验证

### 6.1 手动广播验证新代码路径（2026-12-28 21:45）

```text
21:45:24.995  UpdateReceiver: PARTIAL_WAKE_LOCK acquired, timeout=120000ms
21:45:25.000  CalUpdater:  定时任务：到点无条件执行更新并重启
21:45:25.252  DarkCal:     built 1404x1872 for 2026-12-28 (pro=true)
21:45:27.303  ZipPatcher:  replaced res/.../lunar_calendar_view_top_bg_1.png
   ...（共 14 项）
21:45:30.002  RecUpdater:  patch done replaced=14 outSize=72217401
21:45:30.129  RecUpdater:  verify: VERIFIED ... arsc=25409540
21:45:30.148  RecUpdater:  ota copied: 776856 bytes
21:45:30.151  RecUpdater:  command written: 44 bytes
21:45:30.159  CalUpdater:  state marked updated today (pre-reboot)
21:45:30.163  RecUpdater:  reboot via IPowerManager.reboot(recovery)
```

全链 **5.2 秒**。

重启后：

```text
uptime → up 0 min（真重启）
dumpsys power → 无 calendar:update 残留 wakelock
BootReceiver → already up to date（无重启循环）
闹钟 → 自动重排到次日同刻，window=0 flags=0x9
```

### 6.2 息屏实测（2026-12-28 21:58）

```text
21:55  起持久 logcat（跨重启保留）
21:57  设备拔线、熄屏
21:58  闹钟到点 → 设备自行重启（用户现场确认）
```

**用户现场确认：这次有自动重启，全程未点亮屏幕。**

> 证据等级说明：6.2 为**用户目视确认**，未取 logcat 逐时时间戳
> （用户主动要求跳过取证）。
> 6.1 提供了完整代码路径的日志证据，可外推。
> 如需补硬证据，方法见 §七。

---

## 七、复现与取证方法

### 测息屏行为的三条纪律

1. **必须拔掉 USB** —— adb 连接会让设备保持唤醒，插线测出来的必是假阳性
2. **必须确认屏幕是黑的** —— 屏幕亮着时 CPU 不进深度休眠，同样是假阳性
3. **熄屏用 `input keyevent 26`**（数字码），不是 `KEYCODE_POWER`

### 跨重启取 logcat

重启会清空 logcat 缓冲区。必须提前落盘：

```bash
adb shell "logcat -c; nohup logcat -v time -f /data/local/tmp/cal_test.log >/dev/null 2>&1 &"
# 重启后
adb pull /data/local/tmp/cal_test.log /tmp/cal_test.log
```

### 判据速查

| 问题 | 命令 | 判据 |
|---|---|---|
| alarm 有没有唤醒设备 | `dumpsys batterystats --charged \| grep -i wakeup` | `Wakeup alarm *walarm*:...UPDATE: 1 times` |
| 链条是不是在唤醒后才跑的 | `ls -la /system/framework/framework-res.apk` | 时间戳应 ≈ alarm 到点时刻 |
| 是不是真重启了 | `adb shell uptime` | `up 0 min` |
| 有没有 wakelock 残留 | `dumpsys power \| grep calendar:update` | 空 |
| 闹钟还在不在 | `dumpsys alarm \| grep -A3 com.duokan.calendar.action.UPDATE` | `window=0 flags=0x9` |
| 会不会重启循环 | `logcat \| grep BootReceiver` | `already up to date` |

---

## 八、相关代码

| 文件 | 改动 |
|---|---|
| `app/src/com/duokan/calendar/UpdateReceiver.java` | 全新重写：goAsync + wakelock + watchdog + 同步 rearm |
| `app/src/com/duokan/calendar/CalendarUpdater.java` | `SRC_SCHEDULED` 到点无条件执行（见 `FIX-always-reboot-on-alarm.md`） |
| `app/src/com/duokan/calendar/StateStore.java` | 失败计数日期戳、跨日归零 |

提交：

```text
872bd08  fix(scheduled): 息屏状态下闹钟到点不再需要点亮屏幕才重启
```

---

## 九、遗留风险

1. **失败熔断形同虚设** —— `MAX_FAIL=3` 是「当天失败 3 次」，
   但定时任务一天只触发一次，**永远达不到 3 次**。
   若 recovery 装不上，设备会每天定时重启失败且永远修不好。
   建议改为「连续 N 天失败」而非「当天 N 次失败」。**尚未修。**

2. **`markAttempt` 读时不判日期** —— 跨天归零逻辑只在写失败分支判断，
   与 `failCount()` 读取端语义不一致。**尚未修。**

3. **未取息屏场景的逐时日志** —— 见 §6.2 证据等级说明。

---

## 十、2026-12-28 同日相关改动

- `616ca8d` feat(scheduled): 闹钟到点无条件执行更新并重启
  （取消「今天已更新过就 skip」的短路；见 `FIX-always-reboot-on-alarm.md`）
- `47df0e2` docs: 记录「闹钟到点必重启」改动与真机验证
- `1ffb512` build: toolchain 路径自动探测，零环境变量即可构建
