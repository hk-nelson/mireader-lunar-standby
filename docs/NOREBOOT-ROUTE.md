# 免重启路线（NOREBOOT）— 已判定失败

> 记录日期：2026-12-27
> 状态：❌ **已判定失败，不建议使用。** 本文档保留作为反面参考与失败分析记录。
> 失败原因（用户真机试用）：App 悬浮层是覆盖在系统壁纸之上的独立 Surface，
> 与系统 `SuspendLogo` 窗口是两条平行显示链 —— 显示不等价，且「熄屏几次就彻底没了」。
> 后续免重启**不得再使用 App 悬浮层**，必须走系统自己的取图通道。
> 机制梳理、堵点与后续方向见 [`SYSTEM-SUSPEND-MECHANISM.md`](SYSTEM-SUSPEND-MECHANISM.md)。
>
> 以下为路线实现与验收过程的原始记录，**其中「正式可选模式」「与方案 A 一致」
> 等定位已作废**，保留仅为还原当时的判断依据。

---

## 一、两条路线的分工

| | 方案 A（REBOOT，正式生产 · **默认**） | 免重启（NOREBOOT，已失败） |
|---|---|---|
| 图怎么进系统 | patch `framework-res.apk` 的 14 项资源 | App 自建独立 Surface，加载 PNG |
| 生效方式 | recovery 安装 → 重启 | App 直接贴图，熄屏即显示 |
| 每日更新 | 精确闹钟 → recovery → 重启 | 精确闹钟 → 生成 PNG → 重载悬浮层 |
| 开关 | `display_mode = reboot`（**默认**） | `display_mode = noreboot` |
| 验收状态 | ✅ 用户已确认真实息屏视觉 | ❌ 真机试用发现显示差异 + 稳定性问题 |

两条路线**互斥**，由 App 里的「显示模式」开关切换（`StatusActivity`）。

**两种模式都排每日精确闹钟**（不依赖进程存活）：
- reboot → 闹钟 → recovery → 重启
- noreboot → 闹钟 → 生成 PNG → reload 悬浮层 → 不重启

两条链的记账**完全隔离**，互不污染（详见 [`NOREBOOT-CROSSDAY.md`](NOREBOOT-CROSSDAY.md)）：

```text
reboot 链：   last_update_day / scheduled_run_day
noreboot 链： standby_content_day
```

---

## 二、免重启路线的显示链

```text
StandbyCalendarService（前台服务）
  → 独立 Surface，type=2010，title=SuspendLogo
  → LunarStandbyView
      ├─ 外层：MATCH_PARENT × MATCH_PARENT
      ├─ 背景：PNG 按系统同款密度解码（1404×1872 → 1755×2340）→ ImageView FIT_XY
      └─ 内部：系统原生 android.widget.LunarCalendarView（反射构造）
  → 熄屏时进入真实 e-ink 刷新链（GC16 波形）
```

### 为什么内部要用系统的 LunarCalendarView

系统息屏时，日期文字层是 `LunarCalendarView` 自己画的（不是图片的一部分）。
免重启路线如果自己画文字，颜色、字号、位置都会对不上；
直接反射构造系统那个类，才能让日期层与方案 A 同源。

**构造签名（真机反射实测）**：

```text
LunarCalendarView(Context, boolean p2, int resId, boolean p4)
```

参数语义实测矩阵（`LcvMatrixReceiver` 探针，设备在 USB 充电时）：

| p2 | p4 | blackTextView | mCharging | 文字色 |
|---|---|---|---|---|
| false | false | false | false | `ffffffff` (255) |
| false | **true** | true | false | `ffaaaaaa` (170) |
| true | false | false | true | `ffffffff` (255) |
| true | **true** | true | true | `ffaaaaaa` (170) |

**要点**：
- `p2` → 内部字段 `mCharging`（决定用 `photo5` 还是 `photo5_charging`）
- `p4` → 内部字段 `blackTextView`，**文字颜色只由 p4 决定**
- 这个 ROM 里 `p4=true` 反而更暗（170 < 255），别被字段名误导，以实测为准

系统真实息屏帧的日期区 `max=173 ≈ 170 (0xAA)`，说明系统 `showSuspendLogo()` 传的是 `p4=true`。
我们原来硬编码 `p4=false` → 文字是纯白 255 → 日期区明显偏亮。

**修正后实测**：日期区差异 1.402% → 0.2268%；整体 0.578% → 0.4016%。

---

## 三、显示等价性验证

### 方法

真实暗帧抓取（e-ink 熄屏后 `screencap` 只有全黑，必须走 `screenrecord`）：
见 `tools/capture_standby.sh`。

对比脚本做逐像素 + 分区统计。

### 结果（2026-12-27）

同内容（2026-12-27）下的两两对比：

| 对比 | 差异 |
|---|---|
| 系统 vs 系统（同模式重复抓帧） | 0.6214% |
| 免重启 vs 免重启（同模式重复抓帧） | 0.6392% / 0.6743% / 0.5908% |
| **系统 vs 免重启（跨模式）** | 0.4016% / 0.6095% / 0.6420% / 0.4861% / 0.5837% / 0.6194% |

跨模式平均 **0.557%**，同模式噪声平均 **0.635%**。

**结论**：当前观测到的差异**不大于同模式重复抓帧的差异**，
即现有证据支持「软件内容已基本一致，剩余差异来自 e-ink 面板重复刷新的固有抖动」。

> ⚠️ 这个结论的**边界**：噪声基线只有 2~3 次重复采样，样本量小；
> 同日同内容的严格配对实验（方案 A 也换成 12-28 图再对比）尚未做完。
> 所以准确表述是「软件层面未见系统性差异」，不是「像素级完全一致」。

### 补充验证

- App 生成的 PNG 与 framework-res 里的 `photo5.png` **字节级相同**（md5 一致）
- 系统日期层由 App 正常绘制：
  隐藏 App 内部 TextView 后，日期区完全为 10（无文字），
  证明日期文字**不是**系统层透出来的，而是 App 自己画的
- App 透明空层时全屏 mean=0.00（无内容），说明**不透明 App 层决定共存时的可见结果**

---

## 四、换图链（免重启的核心能力）

### 曾踩的坑：reload 把新图覆盖了

`NorebootUpdater` 已经把新图写进 `standby_bg.png` 并发出 reload 信号，
但 `StandbyCalendarService` 收到 reload 后会重新调 `primeContent()` 生成「当天」的图，
**把刚写好的新图覆盖掉** —— 换图链因此失效。

**修法**：把生成和加载拆开：

```text
primeContent()  = 生成（可能覆盖）+ 加载
loadContent()   = 只加载已有文件
```

reload 路径只调 `loadContent()`。

### 换图验证（2026-12-27）

用 `--es gen 2026-12-28` 生成指定日期的图：

```text
12-28 源图 vs 息屏帧 = 4.282%
12-27 源图 vs 息屏帧 = 6.023%
```

息屏帧明显更接近 12-28 图 → **换图生效**。

### 调试广播入口

```bash
# 生成指定日期的图并重载
am broadcast -f 0x20 \
  -a com.duokan.calendar.action.NOREBOOT \
  --es gen 2026-12-28 \
  -n com.duokan.calendar/.NorebootReceiver

# 输出关键状态
am broadcast -f 0x20 \
  -a com.duokan.calendar.action.NOREBOOT \
  --es dumpstate 1 \
  -n com.duokan.calendar/.NorebootReceiver

# 设定/清除「定时任务完成日」
am broadcast -f 0x20 \
  -a com.duokan.calendar.action.NOREBOOT \
  --es setsched 2026-12-27 \
  -n com.duokan.calendar/.NorebootReceiver

# 切换显示模式
am broadcast -f 0x20 \
  -a com.duokan.calendar.action.NOREBOOT \
  --es mode2 reboot|noreboot \
  -n com.duokan.calendar/.NorebootReceiver

# 只做生成 + patch + 校验，不触发 reboot（刷机前验证 14 项替换成功）
am broadcast -f 0x20 \
  -a com.duokan.calendar.action.NOREBOOT \
  --es mode patchonly \
  -n com.duokan.calendar/.NorebootReceiver
```

> ⚠️ **研究期诊断入口已在正式化时清除**。
> 下面这些 mode 已从代码中删除，不要再尝试：
> `modesvc`（启动方式对照）、`probe`、`renderZero`、`simA`、`simA2`、
> `reset`、`ab` / `aboff`、`tc0`、`title:`、`compose`、`match`、
> `full` / `mogu`（官方动态壁纸路线，ROM 未接线）、`standby`。
> 对应的 6 个探针 Receiver 和 `LcvProbe` 类也已删除。
>
> 保留的运维入口：`mode2` / `gen` / `dumpstate` / `setsched` / `ut` / `patchonly`，
> 以及显示参数 `cfg` / `sysdecode` / `nodecode` / `rm*`。

---

## 五、开机自启（踩坑最多的一块）

### 现象

开机后免重启链不生效：

```text
BootReceiver: boot: android.intent.action.LOCKED_BOOT_COMPLETED mode=noreboot
BootReceiver: 常驻服务已请求拉起
BootReceiver: ★ 警告：startForegroundService 后服务仍未出现在运行列表
```

### 已排除的原因

1. **不是 API 用错** —— 隔离验证（`--es only 3` 只调 `startForegroundServiceAsUser`）
   在普通场景下服务能正常起来，说明调用方式本身没问题
2. **不是 `android:persistent="true"` 的问题** —— 去掉后现象不变
3. **不是 `directBootAware` 的问题** —— 加/去 application 级 `directBootAware` 现象不变
4. **不是 flag/refreshMode/窗口参数问题** —— 这些只影响显示内容，不影响服务能否创建

### 真正的机制

Android 8.0 起的**后台执行限制**：App 没有前台 Activity 时，AMS 不允许它在后台启动 Service。
**system uid 在这个 ROM 上没有豁免**（实测确认）。

实测对照（同一台设备、同一进程、同一调用方式）：

| 场景 | 结果 |
|---|---|
| 开机进程 + 只发广播 | ❌ 服务起不来 |
| 开机进程 + 先起一个 Activity 再发广播 | ✅ 服务正常起来 |
| force-stop 后 + 只发广播 | ✅ 服务正常起来 |

### 解法

`BootActivator`（透明 Activity）：

```text
BOOT_COMPLETED
  → BootReceiver
    → startActivity(BootActivator)   ← 透明、无标题、不进最近任务
      → onResume()
          → startForegroundServiceAsUser()   ← 正常启动
          → bindService(BIND_AUTO_CREATE)    ← 兜底
          → 8 秒后 finish() 退到后台
```

**关键细节**：

1. **必须在 `onResume` 里启动服务，不能在 `onCreate` 里。**
   实测：在 `onCreate` 里调 `startForegroundServiceAsUser` 依然起不来
   （Activity 已被 AMS 创建，但还没被标记为 resumed / 前台）；挪到 `onResume` 后正常。
2. **只在 `BOOT_COMPLETED` 时拉服务，不在 `LOCKED_BOOT_COMPLETED` 时拉。**
   `LOCKED_BOOT_COMPLETED` 属于 direct boot 阶段，此时不能启动 Activity，
   「透明 Activity 激活」这条路走不通。
3. `bindService` 是兜底 —— AMS 侧一定会创建 Service，不受后台启动限制影响。
4. `BootReceiver` 里的 `startActivity` 会打 `ContextImpl: Calling a method in the system
   process without a qualified user` 警告 —— **这个警告不影响功能**，实测服务正常起来。

### 真机验收记录

```text
12-27 13:52:53  Start proc 2264:com.duokan.calendar/1000 for broadcast .../BootReceiver
12-27 13:53:32  BootReceiver: boot: android.intent.action.BOOT_COMPLETED mode=noreboot
12-27 13:53:32  ActivityManager: START u0 {cmp=com.duokan.calendar/.BootActivator}
12-27 13:53:33  StandbyCalendar: 悬浮层已建立（type=2010, title=SuspendLogo, 系统原生日期层）
12-27 13:53:33  LunarStandby: LunarCalendarView: charging=true blackTextView=true
12-27 13:53:34  StandbyCalendar: 今日内容已生成 .../standby_bg.png 198664 bytes
12-27 13:53:35  StandbyCalendar: 系统同款解码: 1755x2340 (densityDpi=300)
```

`dumpsys activity services` 确认：

```text
* ServiceRecord{... com.duokan.calendar/.StandbyCalendarService}
  isForeground=true foregroundId=3233
```

开机后抓真实息屏暗帧：`mean=26.64`，视觉确认是完整的 2026-12-27 日历。

---

## 五之二、模式切换时的 bindService 坑（2026-12-27 正式化时发现）

### 现象

从免重启切回重启模式时：

```text
日志：常驻服务已停止
实际：dumpsys 里 ServiceRecord 还在
      CalendarOverlay 窗口仍 isOnScreen=true
```

**这会盖住方案 A 的图** —— 方案 A 的图由系统 `SuspendLogo` 窗口绘制，
我们的悬浮层不撤就会叠在它上面。

### 根因

`BootActivator` 用 `bindService(BIND_AUTO_CREATE)` 做兜底，
但**从不 `unbindService`**。

AMS 认为服务仍有绑定关系 → `stopService()` 只是「请求」销毁，
AMS 不销毁 → 窗口继续存在。

### 修法（两处）

1. `BootActivator`：服务建立后主动 `unbindService`
   （绑定只用于确保 AMS 建出 `ServiceRecord`）

2. 新增显式「停用」信号：
   ```text
   StandbyCalendarService.ACTION_DISABLE
     → 服务收到后主动撤掉悬浮层
     → stopForeground(true)
     → stopSelf()
   ```
   外层统一入口 `CalendarUpdater.stopStandbyService(ctx)`：
   ```text
   先发 DISABLE_STANDBY 信号 → 再补一次 stopService 兜底
   ```

   不能只靠 `stopService()`，也不等 `onDestroy` —— 显式撤窗口最可靠。

### 回归实测

```text
切到免重启：服务数=1，CalendarOverlay 窗口存在
切回重启：  服务数=0，CalendarOverlay 窗口已移除
            息屏图层恢复为：
              ImageWallpaper → StatusBar → SuspendLogo
```

---

## 五之三、真实暗帧抓取工具的坑

`tools/capture_standby.sh` 早期版本有两个问题，正式化时修掉：

1. **熄屏用 `input keyevent 26`（数字码），不用 `KEYCODE_POWER` 名字。**
   实测这台设备上 `KEYCODE_POWER` 按了没反应（`mWakefulness` 仍是 `Awake`），
   `26` 才真的熄屏。熄屏没生效 → e-ink 不刷新 → 抓到的全是亮屏帧（mean≈235）。

2. **e-ink 时序很难命中，必须多次重试。**
   熄屏那一次 e-ink 才产生新帧，之后画面静止、编码器不再输出帧。
   所以要「录制 → 熄屏 → 抽帧 → 检查 mean<100」循环重试。

正式工具：`tools/grab_dark_frame.py`（自动重试 + 自动挑最暗帧 + 保存代表帧）。

### ⚠️ 抓帧能力有边界

`grab_dark_frame.py` **只能抓到 App 悬浮层模式（免重启路线）的暗帧**。

方案 A 模式下系统的 `SuspendLogo` 内容不进 screenrecord 的合成输出，
反复重试也抓不到（实测 4 次全部失败）。

**这不代表方案 A 有问题** —— 方案 A 的真实息屏效果需另行验证：

```text
framework-res 资源比对 + dumpsys 图层确认 + 用户肉眼验收
```

抓不到帧是这个 ROM 的合成路径特性，不是故障。

---

## 六、仍待完成 / 已知边界

| 项 | 状态 | 说明 |
|---|---|---|
| 真实自然跨天更新 | ✅ 已验证 | 用时区跨天做等效验证（12-26 图生成 + 息屏视觉确认），详见 [`NOREBOOT-CROSSDAY.md`](NOREBOOT-CROSSDAY.md) |
| 同日同内容严格配对对比 | ⏳ 未做 | 需让方案 A 也换成 12-28 图再逐像素比 |
| 系统壁纸轮换（photo5..8 索引） | ❌ 未复现 | 系统按 `mCurrentWallpaperIndex` 轮换 4 组，App 目前固定 `ANY_PHOTO_RES` |
| 横屏资源 `photo5_land` / `photo6_land` | ❌ 未覆盖 | 不在 14 项范围内 |
| `LunarCalendarView` 完整方法体 | ❌ 无法反编译 | `/tmp/fwdex/classes1.dex` 有 DEX 校验问题 |
| 系统低内存回收前台服务 | ⏳ 未测到真实样本 | shell 无权杀 system uid 进程；`force-stop` 路径已验证可恢复 |

---

## 六之二、正式化验收记录（2026-12-27）

免重启列为可选模式前，跑了一遍完整双模式回归：

```text
【免重启模式】
  切模式         → 服务数=1，悬浮层窗口存在
  真实息屏暗帧   → mean=26.64
                   视觉：27 号 / 高亮 27 / 冬月十九
  每日闹钟到点   → 15:33:00 UpdateReceiver 触发
                   → 生成图 → reload 成功
                   → 次日闹钟自动重排
                   → uptime 未归零（确认没有重启）

【模式切换】
  切回 reboot    → 服务数=0，CalendarOverlay 窗口已移除
                   息屏图层恢复 ImageWallpaper → StatusBar → SuspendLogo

【方案 A 回归】
  reboot 闹钟到点 → recovery 安装 → 设备真实重启（uptime 归零）
                   → framework-res md5 与基线一致
                     eb1c43834382cf23d07760feda7d0f15
                   → 次日闹钟在位
                   → 免重启服务未启动
```

设备交付状态：

```text
display_mode      = reboot（默认）
update_time       = 6:20
scheduled_run_day = (none)
standby_day       = 2026-12-27
时区              = Asia/Shanghai
```

---

## 七、免重启链 vs 方案 A 的取舍

**方案 A 更稳**：走系统自己的加载路径，没有额外的后台启动限制、
没有系统壁纸轮换的偏差、没有「App 被杀 → 息屏无内容」的风险。

**免重启链的价值**：不重启、当天可换图、调试方便。
适合需要临时试验不同息屏图、或不接受每天重启一次的场景。

两种模式都已是**正式可用**状态，默认走方案 A（`display_mode` 默认 `reboot`）。
用户可在 App 的「显示模式」里自行切换。
