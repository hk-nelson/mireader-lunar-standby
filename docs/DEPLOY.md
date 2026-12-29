# 部署与排错

## 部署步骤

### 0. 前置检查

```bash
adb devices                              # 设备已连接
adb shell getprop ro.product.device      # 应为 virgo-perf1
adb shell getprop ro.build.version.sdk   # 应为 27
```

### 1. 备份原厂 framework-res（**必做**）

```bash
adb pull /system/framework/framework-res.apk ./framework-res.original.apk
```

改写后设备会失去 OTA 升级能力（recovery 校验分区签名），
没有备份就回不去了。

### 2. 准备工具链

```bash
bash tools/fetch_toolchain.sh
```

### 3. 准备密钥

见 [SIGNING.md](SIGNING.md)。

### 4. 生成 OTA 包

```bash
export MIREADER_UPDATE_BINARY=./update-binary
export MIREADER_DEVICE_CERT=/path/to/device.pem
export MIREADER_DEVICE_KEY=/path/to/device-key.pem

python3 tools/build_ota.py app/assets/ota_update.zip
```

### 5. 构建 App

```bash
./build.sh /path/to/platform.p12
```

### 6. 安装

```bash
adb install -r build/calendar-lock.apk
```

安装成功后确认 UID：

```bash
adb shell dumpsys package com.duokan.calendar | grep -E "userId|sharedUser"
# userId=1000
# sharedUser=SharedUserSetting{... android.uid.system/1000}
```

### 7. 触发一次（验证链路）

**方式 A：状态面板（推荐，无需 adb）**

在设备上打开「熄屏壁纸」App，点「立即更新（会重启设备）」。

**方式 B：adb 广播（需 App 编译时把 `UpdateReceiver` 改成 `android:exported="true"`）**

公开版默认 `exported="false"`（安全默认），AlarmManager 走的是
显式 Intent + PendingIntent，**不受影响**。
要临时用 adb 强制触发，把 Manifest 里 `UpdateReceiver` 的 `exported`
改成 `true` 重新打包，或直接用方式 A。

```bash
adb logcat -c
adb shell am broadcast \
  -a com.duokan.calendar.action.UPDATE \
  --ez force true \
  -n com.duokan.calendar/.UpdateReceiver
```

看日志：

```bash
adb logcat -d | grep -E "CalUpdater|RecUpdater|UpdateReceiver"
```

预期：

```text
I UpdateReceiver: update triggered: com.duokan.calendar.action.UPDATE
I RecUpdater:     png size=204529
I RecUpdater:     patch done replaced=4 outSize=72194812
I RecUpdater:     verify: VERIFIED arsc=... photo5.png=204529 ...
I RecUpdater:     ota copied: 1281137 bytes
I RecUpdater:     command written: 43 bytes
I CalUpdater:     state marked updated today (pre-reboot)
I RecUpdater:     reboot to recovery requested
```

设备会重启。约 90 秒后回来。

### 8. 验证

```bash
adb shell md5sum /system/framework/framework-res.apk
```

然后把图拉出来看：

```bash
adb pull /system/framework/framework-res.apk /tmp/fr.apk
unzip -p /tmp/fr.apk res/drawable-sw748dp-hdpi-v13/photo5.png > /tmp/p5.png
open /tmp/p5.png
```

---

## 确认闹钟已排好

```bash
adb shell dumpsys alarm | grep -A3 duokan
```

预期：

```text
tag=*walarm*:com.duokan.calendar.action.UPDATE
  when=2026-12-27 05:33:00
  window=0                    ← 必须是 0
  repeatInterval=0            ← 0 是对的：精确闹钟是单次的，靠 UpdateReceiver 重排
```

**`window` 必须是 0。** 如果看到 `window=+18h0m0s0ms`，
说明用的是 `setInexactRepeating`，闹钟**不会准时触发**。
详见 [PITFALLS.md 第 19 节](PITFALLS.md#19-setinexactrepeating-在-android-81-上会被加-18-小时窗口)。

改每日更新时刻：

```bash
adb shell am broadcast -a com.duokan.calendar.action.SET_TIME \
  --ei hour 6 --ei minute 10 -n com.duokan.calendar/.SetTimeReceiver
```

或直接在设备上打开「熄屏壁纸」App，点底部的时刻按钮。

---

## 状态面板

App 有个状态页，可以直接看：

```bash
adb shell am start -n com.duokan.calendar/.StatusActivity
```

显示：今天日期、上次更新日、失败计数、每日更新时间，
外加「立即生成一次息屏图（不重启）」「立即执行重启更新（会重启设备）」
两个按钮，以及**「每日自动更新时刻」**的选择器（点击即改，改完当场生效）。

---

## 排错

### App 装不上 / 签名不匹配

```text
INSTALL_FAILED_UPDATE_INCOMPATIBLE
INSTALL_PARSE_FAILED_SHARED_USER_INCOMPATIBLE
```

→ 签名不是 platform key。系统框架是 platform key 签的，签名必须一致。

### App 装了但没有 system 权限

```bash
adb shell dumpsys package com.duokan.calendar | grep userId
# 不是 1000 就是没签对
```

### 广播没反应

```bash
adb logcat -d | grep UpdateReceiver
```

没有日志 → 广播没送到。可能原因：
- `UpdateReceiver` 的 `android:exported` 被改成 false 了
- APK 没重新安装
- **刚 `adb install` 过**：包处于 stopped 状态，AMS 拒绝投递广播。
  先 `adb shell am start -n com.duokan.calendar/.StatusActivity` 解开。

### 闹钟到点不触发

```bash
adb shell dumpsys alarm | grep -A4 duokan.calendar.action.UPDATE
```

| 现象 | 原因 | 修法 |
|---|---|---|
| `window=+18h0m0s0ms` | 用了 `setInexactRepeating` | 换 `setExactAndAllowWhileIdle` |
| `window=0` 但没触发 | 到点时没清「今天已更新」标记 | 走 skip 分支了，属正常 |
| 没有 alarm 记录 | 设备重启后闹钟被清空 | `BootReceiver` 需 `directBootAware="true"` |

### 进程被杀 / `process is bad`

```text
Unable to launch app ... process is bad
```

→ 前台服务通知缺 `NotificationChannel`，`startForeground()` 抛异常导致进程崩溃。
详见 [PITFALLS.md 第 21 节](PITFALLS.md#21-android-80-前台服务通知必须挂-notificationchannel)。

### `am startservice` 报 "Not found"

**这通常是假象**，不代表组件不存在。进程处于 cached/empty 状态时
AMS 会跳过 Service 创建，而 `am` 把「被拒绝」和「找不到」混成同一个错误。

```bash
adb shell am start -n com.duokan.calendar/.StatusActivity   # 先提到前台
adb shell am startservice -n com.duokan.calendar/.StandbyCalendarService
```

修法见 [PITFALLS.md 第 20 节](PITFALLS.md#20-service-被-ams-静默跳过am-startservice-报-not-found-是假象)。

### 生成 PNG 失败

```bash
adb logcat -d | grep -E "AndroidPainter|ProLayout"
```

常见：字体加载失败。字体落盘位置 `/cache/recovery/mib/` 不可写时，
会退回 app 私有目录（`ctx.getCacheDir()`）。

### patch 失败

```bash
adb logcat -d | grep RecUpdater
```

`verify failed` → 4 个条目没都替换上，检查 `ZipPatcher` 的 TARGETS 路径
是否与你的机型资源目录一致。

### 装上了但息屏没变

```bash
# 1. 确认资源确实换了
adb pull /system/framework/framework-res.apk /tmp/fr.apk
unzip -p /tmp/fr.apk res/drawable-sw748dp-hdpi-v13/photo5.png | md5sum
# 对比 App 生成的 PNG 的 md5

# 2. 确认走的是这张图
#    系统息屏轮换 photo5..8，看是否命中
```

另外：息屏时 `screencap` 只能拿到全黑 framebuffer（e-ink 限制），
**不能靠截图判断**，只能拉资源文件比对。

### 每天重复更新 / 无限重启

```bash
adb shell dumpsys package com.duokan.calendar | grep -i flags
```

看 `StateStore` 的失败计数（状态面板里有）。
连续失败 3 次当天不会再自动重试。

---

## 回滚

### 只回滚 framework-res

```bash
adb push framework-res.original.apk /cache/recovery/mib/new_fr.apk
# 然后用同样的 OTA 流程装回去
```

或者直接走 Mac 端脚本（需插 USB）。

### 全部卸载

```bash
adb uninstall com.duokan.calendar
adb shell settings delete global sys.boot_completed  # 不需要
```

### 恢复原厂

```bash
bash ~/.hermes/scripts/mireader_restore_stock.sh
```

---

## 日常注意事项

```text
- 每天定时时刻附近设备在重启（约 90 秒），别在这时按电源键
- 息屏时 screencap 只能拿到全黑图，判断效果要拉资源文件
- 关掉开发者模式不影响自动更新（App 走的是系统权限 + AlarmManager）
```
