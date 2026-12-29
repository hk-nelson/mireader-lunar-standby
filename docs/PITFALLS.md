# 踩过的坑（移植前必读）

这些是本项目实测踩出来的，每一条都有具体的症状和修法。

---

## 1. `Paint.setColor(245)` 不是灰度，是 ARGB

**症状**：整张图全黑，但 Bitmap/Canvas 本身正常（加一条 `0xFFFFFFFF` 的白线可见）。

**原因**：Android 的 `Paint.setColor(int)` 收的是完整 ARGB。
你传 `245` = `0x000000F5` → alpha=245、RGB 全 0 → 几乎全黑。

**修法**：

```java
static int argb(int gray) {
    return 0xFF000000 | (gray << 16) | (gray << 8) | gray;
}
```

**教训**：画墨水屏风格的黑底白字图，颜色必须显式构造不透明 ARGB，
不要直接把「灰度值」丢给 `setColor`。

---

## 2. 蔡勒公式写错 → 星期整列错一天

**症状**：2026-03-01 显示在「周六」列，但那天真实是**周日**。

**原因**：蔡勒公式的偏移量搞反了，或者用了变体公式。

**正确实现**：

```java
private static int zeller(int y, int m, int d) {
    if (m < 3) { m += 12; y--; }
    int K = y % 100;
    int J = y / 100;
    return (d + (13 * (m + 1)) / 5 + K + K / 4 + J / 4 + 5 * J) % 7;
    // 返回 h：0=周六, 1=周日, 2=周一, ... 6=周五
}

static int weekdayMon0(int y, int m, int d) { return (zeller(y, m, d) + 5) % 7; }  // 0=周一
static int dayOfWeek(int y, int m, int d)   { return (zeller(y, m, d) + 1) % 7; }  // 0=周日
```

**同时要注意**（很多人想当然）：

```python
import calendar
calendar.Calendar(firstweekday=0)   # 0 是 MONDAY，不是周日！
```

Python 的 `firstweekday=0` = 周一开头。写完务必拿 `datetime.date.weekday()` 对一遍。

**自查方法**（1990–2050 全量验证）：

```python
bad = 0
d = datetime.date(1990, 1, 1)
while d < datetime.date(2050, 1, 1):
    if d.weekday() != weekday_mon0(d.year, d.month, d.day):
        bad += 1
    d += datetime.timedelta(days=1)
print("mismatch:", bad)   # 必须是 0
```

---

## 3. 月份网格周数公式错 → 只画 2 行

**症状**：12 月的日历只画出 2 行日期（应该是 5 行）。

**原因**：周数算错。

**修法**（周一开头）：

```java
int weeks = (firstDowMon0 + daysInMonth + 6) / 7;
```

其中 `firstDowMon0 = weekdayMon0(y, m, 1)`。

**自查**：数一下 2026-12 有几行、2026-03 有几行、2026-02 有几行，
跟打印出来的 `weeks` 对上。

---

## 4. 文本基线：不要用 `fm.ascent`

**症状**：整张图所有文字比预期位置低 10~22px，块与块之间的间距全乱。

**原因**：`Paint.FontMetrics.getAscent()` 是字体度量里的 ascent，
不是实际墨迹的顶部。不同字体的 ascent 和墨迹顶差一截。

**修法**：用 `getTextBounds` 取实际墨迹框。

```java
Rect bb = new Rect();
fp.getTextBounds(s, 0, s.length(), bb);
int baseline = Math.round(by * sy - bb.top);
```

**API 27 注意**：必须传 `Rect` 参数。
`getTextBounds(String, int, int)` 是 API 29 才加的重载，编译不过。

---

## 5. 描边矩形：下边框会被画布裁掉

**症状**：底部进度条看起来「没画完」——只有上边框和填充，下边框不见了。

**原因**：进度条用 `strokeRect` / `rectangle(outline=)` 画整条边框。
基准系里 `barY + barH` 超过 `1024`（含 `DY` 偏移后同样成立），
**超出画布的部分直接被裁掉**。

v7 的错：`barY = 986 + DY`，pro 模式 `DY=30` → 下边框落在 1032 > 1024。
缩放到 1404×1872 后，下边框在画布 y≈1887，画布高只有 1872 → **裁掉**。

实机表现：只剩 y=1857 的上边框 + 一段填充，看起来像一条没画完的横线。

**修法**：给底部元素留安全边距。

```text
基准系：barY + barH ≤ 1024    ← 硬约束
v8：   barY = 968 + DY = 998  → 底边 1014，下方留 16px
```

**验证方法**（别靠肉眼看图）：

```python
A = np.array(Image.open(png).convert('L'))
H, W = A.shape
# 找底部最后一条连续 >1000px 的亮行，往下看有没有完整下边框
# 若长横线紧贴 H-1，说明被裁了
```

> 双实现还有一处固有的 2px 差异：Java `drawRect` 描边**居中**在坐标上
> （strokeWidth/2 向外溢出），Python `rectangle(outline=)` **向内**。
> 这是历史一致的已知差异，不是缺陷。

---

## 6. Python 侧：基准坐标与画布像素不能混用

**症状**：宜忌那行文字被缩得特别小（字号缩过头）。

**原因**：这个渲染器有两套坐标系：

```text
基准坐标系 758×1024    ← 版面坐标都用这个
画布坐标系 1404×1872   ← 实际绘制的像素
```

`dr.textlength()` 返回的是**画布像素**，但拿去跟**基准坐标**的 limit 比较，
当然对不上 → 一直缩字号。

**修法**：加一个换算。

```python
def textlength_base(self, s, font=None):
    scale = getattr(font, "_mireader_scale", 1.0)
    w = self.dr.textlength(s, font=font)
    return w / (scale if scale > 1.0 else 1.0)
```

---

## 7. Python 侧：`fit()` 降字号时必须保持 scale

**症状**：和第 5 条一起出现——文字小到不像话。

**原因**：降字号时重建字体，忘了带上原来的 scale。

```python
# 错：font() 默认 scale=1.0，字号缩到基准值，在画布上小一半多
f = font(size, bold=True)

# 对：保持同一个 scale
f = _make_font(size, bold=True, scale=scale)
```

---

## 8. ZipPatcher：STORED 条目必须预置 size/crc

**症状**：`java.util.zip.ZipException: STORED entry missing size for entry`

**原因**：写 STORED 条目时没设 `file_size` / `compress_size` / `CRC`。

**修法**：

```java
zi.file_size = len(data);
zi.compress_size = len(data);
zi.CRC = crc32(data);
```

**顺带**：framework-res 里绝大多数条目都是 STORED（method=0），
71.8MB 的 APK 在设备上替换 4 个条目约 **4.5 秒**。

---

## 9. App 能写哪些路径（system UID 也不行）

实测（Android 8.1，`android.uid.system`）：

```text
WRITE OK   /cache/recovery/_t.txt
WRITE OK   /cache/recovery/mib/_t.txt      ← 可建多级子目录
WRITE OK   /cache/_t.txt
WRITE FAIL /cache/mib/_t.txt                ← root 建的旧目录，不可写
WRITE FAIL /data/local/tmp
WRITE FAIL /data/mogu
```

→ **所有中间文件放 `/cache/recovery/mib/`**，不要用 `/cache/mib`。

---

## 10. 「今天已更新」标记必须在 reboot 之前写

**症状**：设备每次开机都重新装一次，陷入重启循环。

**原因**：reboot 之后进程立刻被杀，写在 reboot 之后的标记根本落不了盘。

**修法**：

```java
RecoveryUpdater.runFull(ctx, true, () -> {
    StateStore.markUpdatedToday(ctx);   // 必须在 reboot 前
});
```

配合 `fail_count`：连续失败 3 次当天不再自动重试，防止 recovery 装失败时无限重启。

---

## 11. `reboot` 的 API 用法（Android 8.1）

**Android 8.1 的 `IPowerManager` 只有三参重载**：

```java
reboot(boolean confirm, String reason, boolean wait)
```

**没有** `reboot(String, String, String)`（那是 Android 9+）。

```java
Class<?> smc = Class.forName("android.os.ServiceManager");
Object sm = smc.getMethod("getService", String.class).invoke(null, "power");
Class<?> stub = Class.forName("android.os.IPowerManager$Stub");
Object ipm = stub.getMethod("asInterface", android.os.IBinder.class).invoke(null, sm);
Method reboot = null;
for (Method m : ipm.getClass().getMethods()) {
    if (m.name.equals("reboot") && m.getParameterTypes().length == 3) {
        reboot = m; break;
    }
}
reboot.invoke(ipm, false, "recovery", false);
```

降级方案依次是：隐藏 API `PowerManager.reboot(String)` →
`sys.powerctl` 属性。

> ★ 2026-12-27 更新：原来还有第四级 `com.mgs.sysexec`
> （厂商工具 App 跑 `/system/bin/reboot recovery`），已移除。
> sysexec 是设备自带 App，不是我们装的，不该被依赖（现已卸载）。
> 现在三级全失败时，由电脑端 `adb reboot recovery` 兜底。

---

## 12. 谁来写 /cache/recovery/command

```text
shell / adb（uid 2000）  →  /cache/recovery  Permission denied
uid 1000（system App）   →  可以写
```

所以**任何需要进 recovery 的操作，都必须由设备上一个 uid1000 的 App 来写 command**。

原先借的是厂商工具 `com.mgs.sysexec`，现已卸载。
现由我们自己的 `com.duokan.calendar` 承担 —— 它本来就是
`android.uid.system` + `android.permission.RECOVERY`：

```text
电脑端 adb push 包.zip → /sdcard/_recovery_pkg.zip
电脑端 am broadcast → com.duokan.calendar/.InstallPkgReceiver
        extra path = /sdcard/_recovery_pkg.zip
        extra reboot = false（只备好 command，不自己重启）
App    拷贝 → /cache/recovery/update.zip
App    写 /cache/recovery/command = --update_package=/cache/recovery/update.zip
App    写 /sdcard/_recovery_ready.txt 作为「已备好」标记
电脑端 adb reboot recovery
recovery 自动安装 → 完成 → 自动重启回 Android
```

`InstallPkgReceiver` 也支持 `extra reboot=true`（默认），
由 App 自己触发重启（走 IPowerManager 三级降级）。

---

## 12. recovery 侧约束

```text
- recovery 启动时 /system、/vendor 都未挂载
- /system/bin/toybox 在 /system 未挂载时不存在
  → run_program: execv failed: No such file or directory
- run_program 不经过 shell
  → > 重定向、&&、管道全失效，只能用 cp/chmod/mkdir
- package_extract_file 可写 /system、/cache，不能直接写分区
- /vendor 挂 rw 后 cp 仍失败；写 /system 可行
- 结尾必须 unmount("/system")
- mount() 可能返回空字符串，不能 assert
```

**关键 trick**：不要在 recovery 里生成文件，而是让 Android 侧把文件准备好，
recovery 只做 `cp`。这样 recovery 脚本能简单到不出错。

---

## 13. 判据：必须看真实息屏帧

在息屏状态下 `screencap` 只能拿到**全黑 framebuffer**（e-ink 限制），
但 `adb pull /system/framework/framework-res.apk` 把资源拉出来看是可以的。

```bash
adb pull /system/framework/framework-res.apk /tmp/fr.apk
unzip -p /tmp/fr.apk res/drawable-sw748dp-hdpi-v13/photo5.png > /tmp/p5.png
```

**曾经的误判**：手动 `AssetManager.addOverlayPath()` 读到米白底的图，
以为 overlay 生效了。那只是手动加载了 APK 内容，不代表 system_server 会用。

---

## 14. 两条已排除的路线（别再浪费时间）

### 动态 RRO overlay

```text
resource 0x01080000 drawable/alert_dark_frame PUBLIC
resource 0x01080614 drawable/photo5                  ← 非 PUBLIC
```

`photo5..8` 是 **private 资源**，Android 8.1 的 RRO 只能覆盖 public 资源。
overlay 装得上、enable 得了、idmap 也重建了，但 **system_server 根本不用它**。

### 厂商「自定义息屏图」接口

厂商 UI 有「本地壁纸路径」入口，但链路是断的：

```text
App → IPowerManager.setCustomerWallPaper(path)
    → PowerManagerService.setMoguCustomerWallPaper(path)
      → MoguWallPaper.setWallPaperProp(path)
        → 只写属性 persist.sys.mogu.wallpaper
        → 结束（没人读）
```

实测 `MoguWallPaper.setCustomWallPaper()` 返回 **false**，`/data/mogu` 不可写。

### ~~framework `setCalendarView()` / `LunarCalendarView`~~ ★ 这条结论已被推翻

> ⚠️ **2026-12-29 更正**：原判断「`setCalendarView()` 是死代码（四个正常轮换分支都绕过它）」**是错的**。
> 用设备自带 `oatdump` 导出出厂 ODEX 后能找到**真实的 `invoke-direct` 调用点**：
>
> ```text
> PowerManagerService.showSuspendLogo()
>     index = mCurrentWallpaperIndex % 4
>     → invoke-direct {this, v0(=0), v1(=index)}, setCalendarView
> ```
>
> 它不是死代码，而是**「灰灰灰白」周期问题的根因所在**（off-by-one）。
> 详见 [FIX-suspend-text-color-cycle.md](FIX-suspend-text-color-cycle.md)。
>
> **教训**：用 `dexdump`/反编译判断「是否被调用」容易漏判 —— quickened dex
> 的指令流不完整。**判断可达性要靠 `oatdump` 扫 `invoke-*` 引用**，
> 或者直接实机验证。

`LunarCalendarView` 输出的是**多看熊猫启动页海报**、不是月历 —— 这部分仍然成立。

### ★★ 判断「某段代码是否真的没被调用」，别只靠反编译

```text
✗ jadx / dexdump 读 quickened dex 会漏指令 → 可能误判为「死代码」
✓ oatdump 扫 invoke-direct / invoke-virtual 引用 → 才靠谱
✓ 最强：实机验证
```

设备自带工具：

```bash
adb shell "/system/bin/oatdump --oat-file=/system/framework/oat/arm/services.odex" \
  > /data/local/tmp/svc_oat.txt
# 再 grep 方法名与调用点
```

> 本次就是因为只看反编译输出，误判了 `setCalendarView()` 是死代码，
> 白白绕了一整圈「资源层能不能改」的弯路。

---

## 15. 双实现一致性怎么验证

Python 和 Java 两套渲染器要保持一致，**不要靠肉眼看**。

用**行投影**程序化比对：

```python
mask = gray > 140
prof = mask.sum(axis=1)      # 每行的亮像素数
# 连续非零行合成「块」，比较块数与每块起始行
```

实测结果：

```text
日期          Python  Java   结果
2026-12-26    25 块   25 块   最大位移 1px
2026-03-01    27 块   27 块   最大位移 1px
```

---

## 16. 字体：Android 8.1 只吃 CFF/OTF

用 fontTools 把 PingFang 转 TrueType 会失败（`ModuleNotFoundError: No module named 'cu2qu'`）。
Android 8.1 能直接用 CFF/OTF 子集，导出时**保留 OTF 格式**即可。

---

## 17. 宜忌口径

`lunar_python` 的 `getDayYi()` 必须用**节气月干支 + 日干支**查表，
不能用普通的「农历月干支」—— 两者在节气的那个月里是不同的。

另外，注意**只取前 4 项**（`yi[:4]` / `ji[:4]`），整份列表塞进版面会挤爆。

---

## 18. 完整农历格式

`lunar_python` 的 `getDayInChinese()` 在跨月时会返回缩写的「十廿九」。
要显示完整的「十月廿九」，必须**显式拼接月份名**。

---

## 19. ★ `setInexactRepeating` 在 Android 8.1 上会被加 18 小时窗口

**症状**：闹钟名义时间是 `05:10`，但实际**永远不触发**（等一天也可能不触发）。

`dumpsys alarm` 看真相：

```text
tag=*walarm*:com.duokan.calendar.action.UPDATE
type=0 when=2026-12-27 05:10:00
window=+18h0m0s0ms          ← 关键
repeatInterval=86400000
```

Android 8.1 允许系统为了省电给 inexact 闹钟加最多 18 小时的窗口。
所以 `05:10` 只是**名义**触发时间，实际最早可能到 `23:10` 之后。

**修法**：改用精确闹钟。

```java
// 错
alarm.setInexactRepeating(AlarmManager.RTC_WAKEUP, t, 86400000L, pi);

// 对
alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi);
```

改完 `window=0`，实测误差 30ms 内触发。

**注意**：`setExactAndAllowWhileIdle` 是**单次**闹钟，没有重复语义。
必须自己在每次触发完成后重排下一天：

```java
// UpdateReceiver 里，更新流程走完之后
CalendarUpdater.rearmNextDay(appCtx);
```

而且**设备重启后 AlarmManager 里的闹钟会全部清空**，
所以「reboot 之前排好下一天」和「开机后重排」两处都要有。

---

## 20. ★ Service 被 AMS 静默跳过：`am startservice` 报 "Not found" 是假象

**症状**：

```bash
adb shell am startservice -n com.duokan.calendar/.StandbyCalendarService
# Error: Not found; no service started
```

但组件明明在 APK 里（`aapt dump xmltree` 看得到），Manifest 也声明了。

**根因**：进程当时处于 **cached / empty** 状态（AMS 判定为可回收的空闲进程）。
这种状态下 AMS 会跳过 Service 创建，而 `am` 把「没找到组件」和「被拒绝创建」
混成同一个错误信息。

**诊断方法**：先把进程提到前台再启动。

```bash
adb shell am start -n com.duokan.calendar/.StatusActivity
adb shell am startservice -n com.duokan.calendar/.StandbyCalendarService
# → 这时候就正常了
```

用 `dumpsys activity processes` 可以看到：

```text
cached=true empty=true      ← 冷进程的典型特征
```

**修法**：用 `startForegroundService` + `startForeground`。

```java
if (Build.VERSION.SDK_INT >= 26) {
    ctx.startForegroundService(intent);
} else {
    ctx.startService(intent);
}
```

---

## 21. ★ Android 8.0+ 前台服务通知必须挂 NotificationChannel

**症状**：调用 `startForeground()` 后进程立刻被杀：

```text
am_crash: Bad notification for startForeground:
RuntimeException: invalid channel for service notification:
    Notification(channel=null ...)
```

连带症状：`am broadcast` 报 `Unable to launch app ... process is bad`。

**原因**：Android 8.0 起，前台服务通知必须指定 `NotificationChannel`。
用旧构造函数 `new Notification.Builder(this)` 建出来的通知 channel 为 null。

**修法**：

```java
NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
if (Build.VERSION.SDK_INT >= 26) {
    NotificationChannel ch = new NotificationChannel(
            "calendar_standby", "日历息屏", NotificationManager.IMPORTANCE_LOW);
    ch.setShowBadge(false);
    nm.createNotificationChannel(ch);
    b.setChannelId("calendar_standby");     // 必须
}
b.setSmallIcon(android.R.drawable.ic_menu_my_calendar);
nm.notify(ID, b.build());
```

顺带：`android.R.drawable.ic_menu_calendar` **不存在**，
这个 SDK 里只有 `ic_menu_my_calendar`。

---

## 22. ★ BootReceiver 需要 `directBootAware="true"`

**症状**：设备重启后，App 根本没收到 `BOOT_COMPLETED`，闹钟没重排。

Android 8.1 的 direct boot 阶段用户凭据还没解锁，App 在
`LOCKED_BOOT_COMPLETED` 时收到的广播会被投递到 **direct boot aware** 的组件。
没声明的话，广播直接被丢掉。

**修法**：

```xml
<receiver
    android:name=".BootReceiver"
    android:enabled="true"
    android:directBootAware="true"
    android:exported="true">
    <intent-filter>
        <action android:name="android.intent.action.LOCKED_BOOT_COMPLETED" />
        <action android:name="android.intent.action.BOOT_COMPLETED" />
    </intent-filter>
</receiver>
```

实测两个 action 都能进 `BootReceiver`，闹钟成功重排。

---

## 23. ★ 验证「到点是否真的更新了」不能只看日志

**陷阱**：`StateStore` 有「今天已更新」幂等标记。
不清掉它，到点会走 skip 分支，日志显示一切正常，但**其实什么都没做**。

而且即使清掉了，如果当天图已经生成过，**md5 也不会变**
（幂等更新，内容相同）——只看 md5 前后对比会误判。

**正确验证方法**（三步）：

```text
1. 先把壁纸刷成别的日期（昨天），记录 md5
2. 清「今天已更新」标记
3. 等到点触发，看 md5 是否变回今天的值
```

刷指定日期的图：

```bash
adb shell am broadcast -a com.duokan.calendar.action.SET_TIME \
  --ez set_date true --ei year 2026 --ei month 12 --ei day 26 \
  -n com.duokan.calendar/.SetTimeReceiver
```

实测证据（2026-12-27）：

```text
触发前（12-26 的图）  9c03560a30879ba10ac8727618070c45
触发后（12-27 的图）  3b84267f4668653c1fcda8d9a9202443
```

---

## 24. 装包后包处于 stopped 状态，广播会静默失败

**症状**：`adb install -r` 之后立刻发广播，没任何日志、进程也不起来。

**原因**：`adb install` 会把包标记为 stopped，AMS 拒绝向 stopped 包投递
广播，直到有组件被显式启动。

**绕过**：先启动一次 Activity。

```bash
adb shell am start -n com.duokan.calendar/.StatusActivity
```

（`am start` 本身能成功，因为它是显式启动组件，属于「解除 stopped」的操作。）

---

## 25. 开机后 AMS 拒绝后台启动 Service（system uid 也一样）

**症状**：开机后免重启链不生效，日志只有

```text
BootReceiver: 常驻服务已请求拉起
BootReceiver: ★ 警告：startForegroundService 后服务仍未出现在运行列表
```

调用本身没报错（`startForegroundServiceAsUser` 返回 true），
但 AMS 根本没建 ServiceRecord。

**原因**：Android 8.0 起的**后台执行限制** ——
App 没有前台 Activity 时，AMS 不允许它在后台启动 Service。
**system uid（`android.uid.system`）在这个 ROM 上没有豁免**（实测确认）。

实测对照（同一进程、同一调用方式）：

| 场景 | 结果 |
|---|---|
| 开机进程 + 只发广播 | ❌ 服务起不来 |
| 开机进程 + 先起一个 Activity 再发广播 | ✅ 服务正常起来 |
| force-stop 后 + 只发广播 | ✅ 服务正常起来 |

**已排除的原因**（都试过，现象不变）：

- `startForegroundServiceAsUser` 调用方式写错
- `android:persistent="true"` 属性
- application 级 `android:directBootAware="true"`
- 窗口 flag / refreshMode / type 等显示参数（这些只影响内容，不影响服务能否创建）

**解法**：用透明 Activity 把进程提到前台，见 `BootActivator`。

**关键细节**：

1. **必须在 `onResume` 里启动服务，不能在 `onCreate` 里。**
   `onCreate` 时 Activity 已被 AMS 创建但还没被标记为 resumed/前台，
   `startForegroundServiceAsUser` 依然起不来。
2. **只在 `BOOT_COMPLETED` 时拉服务，不在 `LOCKED_BOOT_COMPLETED` 时拉。**
   direct boot 阶段不能启动 Activity，激活路径走不通。
3. `bindService(BIND_AUTO_CREATE)` 作为兜底 —— AMS 侧一定会创建 Service。
4. `BootReceiver` 里 `startActivity` 会打
   `ContextImpl: Calling a method in the system process without a qualified user`
   警告 —— **不影响功能**，实测服务正常起来。

详细过程见 [`NOREBOOT-ROUTE.md`](NOREBOOT-ROUTE.md) 第五节。

---

## 26. reload 信号把刚生成的新图覆盖掉了

**症状**：用 `--es gen 2026-12-28` 换图后，息屏画面还是当天的图。

**原因**：`NorebootUpdater` 已经把新图写进 `standby_bg.png` 并发出 reload 信号，
但 `StandbyCalendarService` 收到 reload 后会调 `primeContent()` 重新生成「当天」的图，
**把刚写好的新图覆盖掉**。

**修法**：生成和加载拆开。

```text
primeContent()  = 生成（可能覆盖）+ 加载
loadContent()   = 只加载已有文件
```

reload 路径只调 `loadContent()`。

**验证**：换 12-28 图后，12-28 源图 vs 息屏帧差异 4.282%，
12-27 源图 vs 息屏帧差异 6.023% → 换图生效。

---

## 27. 两条更新链共用记账标记会互相污染

**症状**：切到免重启模式后，闹钟到点但图不更新（日志 `already updated today, skip`）。

**原因**：`last_update_day` 的语义是「**设备上的方案 A 壁纸数据**是否已是今天」。
免重启链和重启链共用它：

```text
在重启模式更新过 → last_update_day = 今天
  → 切到免重启 → 闹钟触发 → 判「今天已更新」→ skip → 图不生成
```

反方向也成立：免重启链写了 `last_update_day`，
切回重启模式后定时任务会误判「今天已更新」→ 不再刷方案 A。

**解法**：两条链各用各的标记。

```text
last_update_day     → 重启链（方案 A，framework-res 是否已是今天）
standby_content_day → 免重启链（那张 PNG 是否已是今天的）
```

免重启链**不再写** `last_update_day`（它从不改 framework-res，写了就是假记账）。

---

## 28. ~~免重启模式也必须排每日闹钟~~（已作废，2026-12-29 推翻）

> **状态**：本条结论**已作废**，不要照着做。
>
> 作废原因：这条结论建立在**旧免重启悬浮层路线**上 ——
> 那条路线靠 App 自建悬浮层，跨天更新只能由 App 侧的定时机制驱动，
> 所以推导出「免重启也得排闹钟，否则进程一死就断更」。
>
> 但旧路线已**彻底删除**，主线改走**路线丙**（LSPosed hook 系统原生
> `LunarCalendarView`）。路线丙的跨天更新由**模块自己在系统链内**完成
> （模块在午夜附近重建画面并触发唤醒→息屏），
> **完全不依赖本 App 的闹钟或进程存活**。
>
> 老大明确要求：「免重启模式跟闹钟无关」。
>
> **现在的正确设计**：
>
> ```text
> 重启模式   → 排重启闹钟 → UpdateReceiver → recovery + 重启
> 免重启模式 → 不排闹钟（并取消已排的）→ 跨天由路线丙模块负责
> ```
>
> 实现要点（`CalendarUpdater.applyScheduleForMode`）：
>
> ```java
> if (StateStore.isNorebootMode(ctx)) {
>     cancelDaily(ctx);     // 切到免重启必须把闹钟真的停掉
> } else {
>     scheduleDaily(ctx);
> }
> ```
>
> **别再把闹钟当免重启的兜底** —— 免重启模式排了闹钟，
> 每次触发都要 root 拷贝一次；设备未 Root 时全是白跑白刷日志，
> 还会被系统反复拉起进程，徒增功耗。
>
> **保留的价值**：记录「为什么曾经这么设计」，
> 以及那个仍然有效的发现 ———
> Android 的后台执行限制对「**正在处理广播**」的 App 有临时豁免窗口，
> 所以在闹钟广播拉起的冷进程里，`startForegroundServiceAsUser` 能成功。

---

## 29. 改时区可以制造跨天，但不影响已运行进程

无 root 改不了 RTC（`date 122803002026.00` 报 Permission denied，`su` 不存在）。
可以用时区制造跨天：

```bash
adb shell setprop persist.sys.timezone Etc/GMT+11   # 本地日期回退一天
adb shell setprop persist.sys.timezone Asia/Shanghai  # 还原
```

**但**：改时区**不会**影响已运行进程里的 `SimpleDateFormat` ——
JVM 的默认时区在进程启动时就固定了。
所以要观察到跨天，必须让进程重建（`am force-stop` 后再拉起）。

这反而符合真实场景：跨天时进程多半已经重启过。

**另一个坑**：`am force-stop` 会把包置为 `stopped=true`，
此时普通广播收不到，必须带 `FLAG_INCLUDE_STOPPED_PACKAGES`（`-f 0x20`）。

---

## 30. bindService 不解绑 → stopService 失效 → 悬浮层盖住方案 A 的图

**现象**：从免重启切回重启模式时，日志明明打了「常驻服务已停止」，
但 `dumpsys activity services` 里 `ServiceRecord` 还在，
`dumpsys window windows` 里 `CalendarOverlay` 窗口仍 `isOnScreen=true`。

**后果**：我们的悬浮层不撤，会**盖住方案 A 的图**
（方案 A 的图是系统 `SuspendLogo` 窗口画的）。

**根因**：`BootActivator` 用 `bindService(BIND_AUTO_CREATE)` 兜底，
但从不 `unbindService`。AMS 认为服务仍有绑定关系，
`stopService()` 只是「请求」销毁，AMS 不销毁。

**修法（两处都要）**：

```text
① BootActivator：服务建立后主动 unbindService
   （绑定只用于确保 AMS 建出 ServiceRecord）

② 新增显式「停用」信号
   StandbyCalendarService.ACTION_DISABLE
     → 服务收到后主动撤掉悬浮层 → stopForeground(true) → stopSelf()
   外层统一入口 CalendarUpdater.stopStandbyService(ctx)
     → 先发 DISABLE_STANDBY 信号 → 再补一次 stopService 兜底
```

**不能只靠 `stopService()`，也不等 `onDestroy`** —— 显式撤窗口最可靠。

---

## 31. 抓真实息屏暗帧的三个坑

### 坑 1：熄屏要用 `input keyevent 26`，不能用 `KEYCODE_POWER`

实测这台设备上 `input keyevent KEYCODE_POWER` 按了没反应
（`dumpsys power` 的 `mWakefulness` 仍是 `Awake`），
数字码 `26` 才真的熄屏。

**熄屏没生效 → e-ink 不刷新 → screenrecord 录不到新帧
→ 抽出来全是熄屏前的亮屏帧（mean≈235）。**

脚本里加一句检查，别白跑一趟：

```bash
WL=$(adb shell "dumpsys power" | grep -o 'mWakefulness=[A-Za-z]*' | head -1)
[ "$WL" != "mWakefulness=Asleep" ] && echo "!! 熄屏未生效，抽出来的会是亮屏帧"
```

### 坑 2：e-ink 时序很难命中，必须多次重试

熄屏那一瞬间 e-ink 才产生新帧，之后画面静止、编码器不再输出帧。
所以要循环「录制 → 熄屏 → 抽帧 → 检查 mean<100」。

正式工具：`tools/grab_dark_frame.py`（自动重试 + 自动挑最暗帧）。

### 坑 3：只能抓到 App 悬浮层模式的暗帧

**方案 A 模式下系统的 `SuspendLogo` 内容不进 screenrecord 的合成输出**，
反复重试也抓不到（实测 4 次全失败）。

这**不代表方案 A 有问题** —— 方案 A 的真实息屏效果需另行验证：

```text
framework-res 资源比对 + dumpsys 图层确认 + 用户肉眼验收
```

抓不到帧是这个 ROM 的合成路径特性，不是故障。

---

## 21. ★★ 改 `system_server` 的 dex：先问「能不能只改 1 个字节」

改 `/system/framework/oat/arm/services.*` 时，**第一反应往往是「重编整个文件」**。
在 Android 8.1 上这通常是错的做法。

### 判断三连（按顺序问）

```text
① 目标方法在出厂 ODEX 里是不是 NO CODE？
   → 是：ART 解释执行 dex 字节码 → 改 dex 即生效，不用碰机器码
   → 否：改了 dex 但机器码还在 → 补丁不生效，必须重编

② dex 头 checksum / signature 本来就匹配吗？
   → 不匹配（quickened 残留）且设备能正常跑 → ART 不校验
     → 原位改字节，不用重算 SHA-1/adler32
   → 匹配 → 必须重算，否则 dex2oat 报 "Bad checksum"

③ 谁记录了校验值？
   → oatdump 看 OatDexFile.checksum；对比 art 里的字段
   → 目标文件不动 → 依赖它的文件也不用动
```

本机（virgo_perf1 / Android 8.1）三条全中，最终只换了 **1 个文件、1 个字节**：

```text
/system/framework/oat/arm/services.vdex   ← 只改这个
/system/framework/oat/arm/services.odex   ← 原封不动
/system/framework/oat/arm/services.art    ← 原封不动
```

### ★★「静态自洽」不等于「能刷机」

用设备 `dex2oat` 重编三件套，checksum 链全对、ART 也能正常打开 —— 但：

```text
新编 odex：33416 个方法全部 NO CODE
出厂 odex：约 4300 个方法有机器码，29095 个 NO CODE
```

刷进去会让 system_server **几乎全解释执行**。

**审计编译产物必看指标**：方法代码状态分布（有多少 `NO CODE`），
而不只是校验和是否闭合。

> 顺带说明：`dex2oat` 编译 quickened dex 会刷一堆
> `Verification error ... opcode only expected at runtime` —— **是警告，编译仍成功**。
> 但产物可能因此退化成全解释执行。

### ★ ART 的校验和策略：看 libart.so 的消息字符串

```bash
adb pull /system/lib/libart.so /tmp/libart.so
strings /tmp/libart.so | grep -i checksum
```

实测输出（Android 8.1）：

```text
"Ignoring bad checksum (%08x, expected %08x)"   ← ART 加载 vdex 内 dex：宽容
"Bad checksum (%08x, expected %08x)"             ← dex2oat：严格
```

**两条路径不同**。别把 dex2oat 的严格假设套到 ART 运行时上。

### ★ 改 vdex 时的完整性自检（每次必跑）

```text
✓ 文件长度不变
✓ 差异字节数 == 预期值（这里是 1）
✓ vdex header 未改动
✓ quickening / verifier_deps 区未改动
```

任一项不过 → **中止，不写文件**。

### ★ 刷 system_server 文件前的备份要求

```text
① 本地留原件（单文件级，不是整分区）—— md5 记进 README
② OTA 脚本内先备份到 /cache/mib/（持久 ext4，不是重启即清的 tmpfs）
③ 准备反向回滚包（同脚本改几行即可）
④ 刷完立刻验：system_server 存活 + 无 FATAL + 无 checksum 错误
```


---

## 32. ★★★ 别急着改 dex：先查「有没有同设备同固件的先例」

> 记录日期：2026-12-29

这轮最贵的教训：**我在 dex 里钻了两天，而答案早就公开在 GitHub 上。**

### 我自己钻的弯路

```text
✗ 以为「插新代码要重编 framework odex → 全量 NO CODE → 性能崩」
✗ 以为「免重启只能改 framework 源码」
✗ 以为「必须自己写 dexdump/parser 才能读懂 dex」
  → 实际自建 DEX parser 花了 5 轮才把 proto 参数类型解析对
```

### 应该先做的三件事

```text
① 关键词搜 GitHub：<项目名> <型号代号>
   关键词用代号最准 —— "virgo-perf1" 直接命中三个高质量仓库
② 搜同型号的固件号："20220615-182206" 直接命中同固件项目
③ 用证书指纹做交叉验证（见下）
```

三步全做完再动手写代码。这次三个仓库全部命中同设备同固件。

### 交叉验证手法：证书指纹 + 公钥比对

```text
$ openssl x509 -in device-ota.pem -noout -fingerprint -sha256
$ openssl x509 -in device-ota.pem -pubkey -noout > dev_pub.pem
$ openssl pkey -in public-aosp-testkey.pem -pubout > tk_pub.pem
$ cmp dev_pub.pem tk_pub.pem
```

→ 证明「他刷得动的包，我们这台也刷得动」。
比读一堆教程文字有效得多，**这是可移植性的硬指标**。

### 结论要分层写

第三方项目说「已实机验证」，只对他的设备成立。
必须逐条拆成：

```text
设备/固件/签名是否与我们一致   ← 这一步做完才叫「先例」
他们的实现是否依赖我们没有的东西
他们没做的事（他们也要重启 / 需要特定资源名）← 别忽略
```

本次就抓到一个关键差异：
`Eason-Xi/MiBook` 同样换了息屏图，但**每次换图都要重启**。
只看他 README 的「功能」会误以为他解决了免重启。
**必须读他的「已知限制」段落。**

### ★ 官方文档说的「做不到」可能只是「没做」

`Rin010` 的 README 写「每次换图都要重启」，
但同一作者的 `Eason-Xi` 项目和 `Rin010` 自己的 LSPosed 模块都做到了免重启。
→ **限制是实现选择，不是平台限制。**


---

### ★ 回退脚本必须先验证路径和设备，再谈别的

2026-12-29 写 `tools/rollback.sh` 时连续踩了三个坑，**都是「脚本写完看着没问题、实际一跑就废」**：

```text
坑 1  相对路径层级算错
      以为 tools/../.. = ~/.hermes/mireader
      实际发布仓在 ~/.hermes/mireader/publish/<repo>/tools/
      → 上三级才是 mireader
      症状：所有备份路径都指向不存在的位置，
            [ -f "$V_APK" ] 判空 → 脚本一路报错退出
      ★ 修法：不要手写 ../..，自动向上探测带 backups/ 的祖先目录

坑 2  引用了不存在的脚本路径
      写了 ${MIREADER_HOME}/scripts/recovery_run.sh
      实际 recovery_run.sh 在 ~/.hermes/scripts/（不是 mireader/scripts/）
      症状：到「刷 vdex」那一步才炸，前面 App 都装完了
      ★ 修法：同目录优先 + 多级兜底 + 找不到就早失败

坑 3  环境变量指定的设备不验证在线
      MIREADER_SER 是上一个会话留下的（指向另一台设备）
      脚本直接信任它 → 对一台不存在的设备发命令
      症状：check 显示「设备: xxx」但所有读取都是空，
            看起来像「设备没装 App」，其实是设备根本没连
      ★ 修法：环境变量也要先 adb -s <ser> get-state 验证为 device
```

**教训**：

```text
① 脚本类交付物必须【实跑】验证，不能只做语法检查
   bash -n 只保证能解析，不保证路径对
② 相对路径在「目录层级会变」的仓库里是隐患 → 自动探测
③ 任何外部输入（环境变量、配置文件、用户输入）都要先验证再信任
④ 失败要发生在【最早】一步，不能走到一半才炸
```

顺带：用假 `adb` 脚本（模拟设备在线）做分支测试，
比等真机插线快得多，也覆盖了「设备不在线」这类路径。

---

## 33. ★★★ 「报告成功但实际没做」—— 回退脚本的三种假象

2026-12-29 晚实机验收 `tools/rollback.sh`，**三个分支全都报告成功，实际一个都没生效**：

```text
坑 1  pm clear 对 system uid 应用是假成功
      App 跑在 android.uid.system，
      `pm clear com.duokan.calendar` 返回 "Success"，
      但 shared_prefs 一个字节都没清
      症状：脚本说「已清空」，再查状态还是「照片第 2 张」
      ★ 修法：清状态必须走 App 自己的 reset_all 广播，
              并【回读实际状态】确认，不能信广播返回值

坑 2  判据太松 = 假阳性
      回读时只判 mode=reboot 就报「已清空」，
      但 reboot 本来就是默认值，压根不能证明清过
      症状：第一次跑就说成功，状态其实没变
      ★ 修法：判据必须同时覆盖多个字段
              （wallpaper=calendar 且 photo=0 且 last=(none)）

坑 3  logcat 抓到旧行
      grep -m1 'current settings' 抓到的是上一轮残留
      症状：明明已经清了，脚本说没清
      ★ 修法：查询前先 logcat -c 清缓冲，再发广播，再读
```

**教训**：

```text
★★ ① 「操作成功」必须由【独立回读】证明，不能由操作本身的返回值证明
   —— 广播发出去了 ≠ 状态改了
   —— pm clear 说 Success ≠ 文件真被删了
★★ ② 判据要能区分「本来就是这样」和「被改成了这样」
   —— 拿默认值当成功判据 = 永远成功 = 永远测不出东西
★★ ③ 日志/缓存类输入，先清后读，否则读到的是历史
```

顺带记一个 Android 特性：**system uid 的 App 读不到自己的 shared_prefs**
（shell 无权、`run-as` 也不行），状态读取只能走 App 自己的查询广播。

---

## 34. ★★★ 水平容器里 `weight` 吃的是宽度，不是高度

2026-12-29 老大反馈「目前没看到预览图」。查下来是**从来没显示过**，不是显示异常：

```java
holder.setOrientation(LinearLayout.HORIZONTAL);          // 水平
box LayoutParams = (宽 = 280dp, 高 = 0, weight = 1);
```

水平 LinearLayout 里，`weight` 分配的是**主轴方向的剩余空间 = 宽度**。
高度写死 `0` → box 高度真 0 → **整个 box 从未被布局，从未画出**。

```text
症状三重奏（缺一不可）：
  ① uiautomator dump 里 holder 下【无任何子节点】
  ② 截图对应区域【整片纯白】，连 box 自己的背景色都没有
  ③ 文件确实存在（/sdcard/mireader_standby_preview.png，102KB）
```

修法一行：`holder.setOrientation(LinearLayout.VERTICAL)`，
让 weight=1 回到「占满剩余高度」的语义。

**教训**：

```text
★★★ ① weight 的语义随容器 orientation 变，写之前先确认主轴方向
   —— 竖直容器 weight=高度，水平容器 weight=宽度
   —— 「高 0 + weight 1」这种写法只在竖直容器里成立
★★ ② 视图「没显示」先分清三种情况：
      没布局（bounds 为 0 / dump 无节点）
      布局了但没内容（bounds 正常，像素全白）
      布局了有内容但看不见（颜色/层级问题）
   —— 判据：dump 看有没有节点，像素看有没有颜色，两个都要
★★ ③ 纯背景色 + 固定像素宽高的容器，一旦尺寸算错就是「完全隐形」，
   没有报错、没有日志、界面只是「空着」
   —— 这种地方必须写静态回归锁住 orientation 和 LayoutParams
```

---

## 35. ★★ 「主次按钮」不是审美问题，是语义问题

2026-12-29 白底改版时顺手发现一个真问题：

```text
改版前：
  [生成预览]  = 主按钮（黑底白字）   ← 视觉最突出
  [立即重启]  = 次按钮（描边）       ← 视觉最弱

但真正达成用户目标的是「立即重启」——
只有它会让息屏画面真正生效；
「生成预览」只是把图写到 /sdcard 供查看，不碰系统、不重启。

主次颠倒 = 用户按视觉重点点了「生成预览」，
         然后发现息屏画面根本没变 → 白折腾一次。
```

**教训**：

```text
★★ ① 主按钮必须对应「用户的目标」，不是对应「实现上更简单/更常用」的那个
★★ ② 按钮主次颠倒不会报错、不会崩，只是让用户白跑一趟 ——
   这种问题只能靠【对照功能语义】发现，测试用例测不出来
★★ ③ 同一类按钮（同一页面、同一组）的视觉层级必须一致，
   并用静态回归锁住（谁 primaryButton、谁 ghostButton）
```

---

## 36. ★★ 已知问题也要记录决策

2026-12-29 老大确认「照片模式左上角日期不可见不用管」。

不修 ≠ 不记。记下来的理由：

```text
① 后来人（或未来的我）看到会以为是新 bug，重新排查一遍浪费时间
② 「不修」是一个【决策】，不是「没发现」—— 两者含义完全不同
③ 将来要修的话，需要走 framework-res 补丁 + recovery，
   成本不低，得知道当初为什么选择不修
```

记录格式：

```text
【已知问题 · 不修】现象 + 范围 + 根因 + 决定 + 若要修的代价
```

---

## 37. ★★ e-ink 屏上「暗底」不等于「省电」

2026-12-29 UI 从暗底改白底时，之前的判断是「暗底和 ROM 息屏界面同源」。

改白底后重新核实：

```text
电子墨水屏靠正负电荷显示内容，
暗底需要整屏反相刷新（刷白），功耗和刷新延迟都更高；
白底黑字才是最省电、最清晰、最少残影的形态。
Android 官方 Settings 也是以浅色为默认。

→ 「跟 ROM 同源」是审美理由，不是技术理由。
  技术上白底更优。
```

**教训**：

```text
★★ ① 设计决策要分清【审美理由】和【技术理由】，
   两者冲突时，技术优先 —— 并把理由改写进代码注释
★★ ② e-ink 专用设备上，通用 Android 设计规范（浅色优先）反而更合适；
   不要因为「息屏界面是深色的」就推断设置页也该深色
★★ ③ 反相（黑底白字）在 e-ink 上是稀缺资源，
   全页只留给真正的主操作 —— 大面积纯黑拖慢翻页刷新
```
