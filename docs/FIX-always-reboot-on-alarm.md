# 闹钟到点必重启（2026-12-28）

## 需求

> 「只要闹钟到点，就必须重启，不管之前有没有更新。」

每日闹钟的意义是**每天保证一次重启刷新息屏壁纸**，不是「有更新才重启」。

## 问题复现

2026-12-28 20:25 真机实测，闹钟准时送达但什么都没做：

```text
20:25:01.149 I/UpdateReceiver: update triggered: com.duokan.calendar.action.UPDATE
20:25:01.158 I/CalUpdater: daily alarm scheduled at Tue Dec 29 20:25:00
20:25:01.160 I/CalUpdater: 定时任务今天已跑过（2026-12-28），skip
20:25:01.160 I/UpdateReceiver: update result ok=true mode=reboot
```

`skip` 之后没有 `=== daily update start ===`，没有生成，没有 patch，没有重启。

### 根因

2026-12-27 的修复（`FIX-scheduled-update-skip.md`）把去重标记拆成两个：

| 标记 | 语义 | 写入方 |
|---|---|---|
| `last_update_day` | 设备上的壁纸数据是不是已经是今天的 | 手动更新、开机补更、每日定时 |
| `scheduled_run_day` | 今天的定时任务自己跑没跑过 | 每日定时 |

但**定时任务路径仍保留「当天跑过就 skip」的语义**。于是当天任何一次更新
（手动按钮 / 开机补更 / 失败重试）都会把当天的闹钟废掉。

这不是新 bug，是上次修复没覆盖到的场景 —— 上次解决的是「手动更新废掉定时任务」，
用新标记 `scheduled_run_day` 隔离；但当天**手动更新**本身也会写
`scheduled_run_day` 吗？不会。真正的问题是 20:02 我手动更新过一次，
`markScheduledRunToday` 没被调用，可 `scheduled_run_day` 的值仍是
2026-12-28 —— 因为 00:10 的定时任务那天已经跑过了。

结论：**「一天只跑一次」这个语义本身与需求冲突**，必须去掉。

## 改动

### `CalendarUpdater.run()`

```java
if (source == SRC_SCHEDULED) {
    // 到点必执行，只保留失败熔断
    if (!force && failCircuitOpen(ctx)) { ... return true; }
    Log.i(TAG, "定时任务：到点无条件执行更新并重启 ...");
} else if (!force) {
    // 手动触发：保持原语义
    if (StateStore.isUpdatedToday(ctx)) { ...skip... }
}
```

- `SRC_SCHEDULED`（闹钟 / 开机补更）：不再看任何「今天已跑过」标记
- `SRC_MANUAL`（App 按钮 / 调试广播）：保持原语义，避免点一次按钮平白多重启

### 失败熔断（新增）

没有熔断的话，recovery 装不上这类系统性问题会导致设备**每天定时重启失败**，
耗电且永远修不好。

```java
private static boolean failCircuitOpen(Context ctx) {
    return StateStore.failCount(ctx) >= StateStore.MAX_FAIL;   // MAX_FAIL = 3
}
```

### `StateStore` 失败计数加日期戳（关键）

`failCount` 原本只在**成功**时清零。若今天失败 3 次触发熔断，
明天 `failCount` 仍是 3 → 熔断永久生效 → **闹钟再也不重启**。

新增 `fail_day`：

```java
public static int failCount(Context ctx) {
    String day = sp.getString(KEY_FAIL_DAY, "");
    if (!today().equals(day)) return 0;   // 跨天自动归零
    return sp.getInt(KEY_FAIL_COUNT, 0);
}
```

`markAttempt(false)` 同样在跨天时从 0 起算。

### 显式 source 参数

`UpdateReceiver` / `BootReceiver` / `SetTimeReceiver` 三处调用点全部显式传 source，
避免以后新加调用点时误用默认值。

## 实测验证（真机 2026-12-28）

### ① 手动广播（今天已更新的状态下）

```
20:53:35 === daily update start 2026-12-28 source=scheduled ===
20:53:36 DarkCal: built 1404x1872 for 2026-12-28 (pro=true)
20:53:38 ZipPatcher: replaced × 14
20:53:40 patch done replaced=14 outSize=72217401
20:53:41 verify: VERIFIED（14 项逐项列出）
20:53:41 reboot via IPowerManager.reboot(recovery)
20:53:41 === daily update done, ok=true ===
```

**没有 skip**。旧逻辑在这个状态下会打印「定时任务今天已跑过，skip」。

### ② 息屏闹钟到点（决定性验证）

```
20:59:25  设备熄屏，mWakefulness=Dozing
20:59:25  dumpsys alarm: when=2026-12-28 21:00:00, window=0, flags=0x9
21:00     /system/framework/framework-res.apk 写盘（recovery 安装完成）
21:01:25  uptime 0 min   ← 设备真的重启了
```

重启后：

```
21:01:08 CalUpdater: daily alarm scheduled at Tue Dec 29 21:00:00
21:01:08 BootReceiver: already up to date
```

- 次日闹钟自动重排 ✓
- **开机不重复重启** ✓（`shouldAutoRun` 判 `isUpdatedToday` → 不补更）

### ③ 回归：手动触发仍走去重

`SRC_MANUAL` 逻辑未变，今天已更新时点按钮仍会 skip。

## 遗留

- 闹钟已改回 **00:10**（`when=2026-12-29 00:10:00, window=0, flags=0x9`）
- 明早 00:10 是第一次「跨天 + 新逻辑」的完整验证，可对照本文档的时间线核对
