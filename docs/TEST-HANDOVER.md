# 实机实测 —— 交接说明

> 时间：2026-12-29 白天准备完毕，晚上设备接回后直接跑。
> 状态：**代码、构建、静态检查、回退资产、自动化脚本全部就绪**，只差真机。

---

## 一、晚上设备接回来，我第一句话该说什么

你只要说：

```text
设备接好了
```

我就会跑这一条：

```bash
cd ~/.hermes/mireader/publish/mireader-lunar-standby
bash tools/run_acceptance.sh preflight
```

它会一次性检查完：设备在线、型号对不对、回退资产齐不齐、**灰度补丁在不在**、
三个静态检查过不过、APK 版本和签名对不对。全绿才往下走。

---

## 二、完整实测流程（一条命令）

```bash
bash tools/run_acceptance.sh
```

按顺序跑 9 个步骤：

| 步骤 | 做什么 | 需要你看屏 | 会不会重启设备 |
|---|---|---|---|
| preflight | 前置检查（设备/资产/补丁/静态/版本） | — | 否 |
| s1 | 安装 App + 解 stopped 状态 | — | **不应该重启**（本次修的 BUG） |
| s2 | 界面核对 + 预览联动 | ✅ | 否 |
| s3 | 生成预览 | ✅ | **不应该重启**（这是核心区别） |
| s4 | 立即重启 → 真生效 | ✅ | **会重启**（约 90~300 秒） |
| s5 | 闹钟链 | — | 会重启 |
| s6 | 照片壁纸 | ✅ | 会重启 |
| s7 | 回退演练 | — | 否 |
| s8 | 汇总出报告 | — | 否 |

**每一步都把证据落到** `/tmp/mireader_acceptance/<步骤名>/`，最后自动生成
`/tmp/mireader_acceptance/REPORT.txt`。

**任何一步失败就停**，不会自动往下跑（避免连锁误操作）。

---

## 三、可以单跑某几步

```bash
bash tools/run_acceptance.sh s4        # 只跑第 4 步
bash tools/run_acceptance.sh s3 s4     # 跑 3、4
bash tools/run_acceptance.sh preflight # 只做前置检查
```

设备中断了、想从某一步接着跑，用这个。

---

## 四、晚上要注意的几件事

### ① 装之前先确认灰度补丁在不在

```bash
bash tools/rollback.sh check
```

看 `services.vdex` 那行：

```text
已打补丁（md5 8a472d51214c21ba73aaf37f83fc55b2）  → 正常
原版 / 未知                                    → 先 ./tools/rollback.sh patch
```

**为什么重要**：补丁不在的话，息屏日期文字会按「灰灰灰白」周期变，
跟本次改动混在一起就分不清是谁的问题了。

### ② 装完之后先 `am start` 一次

脚本 s1 已经自动做了。但如果你手动装：

```bash
adb install -r build/calendar-lock.apk
adb shell am start -n com.duokan.calendar/.StatusActivity
```

刚 `adb install` 完的包处于 **stopped 状态**，AMS 不给它投递广播。
不 `am start` 一次，闹钟和所有广播都会静默失败 —— 表现为「App 好像没反应」。

### ③ s4 之前把 logcat 挂上

脚本会自动做：

```bash
adb shell "logcat -c"
adb shell "nohup logcat -v time -f /data/local/tmp/acc.log >/dev/null 2>&1 &"
```

**必须这样**，因为设备重启会清空 logcat 缓冲区。重启后再 pull 就只有重启后的日志，
看不到 reboot 请求那段。

### ④ 测息屏到点触发，要拔 USB

这是 skill 里记的硬规矩：

```text
1. 必须【拔掉 USB】—— adb 连接会让设备保持唤醒，插线测出来必是假阳性
2. 必须确认【屏幕是黑的】—— 屏幕亮着时 CPU 不进深度休眠，同样是假阳性
3. 熄屏用 input keyevent 26（数字码），不是 KEYCODE_POWER
```

但这轮的主线是「手动 + 闹钟链路正确性」，**不是**息屏深度休眠测试。
息屏到点那条要单独测（拔线、等一整天），不在这轮的范围内。

### ⑤ 别在实测中跑 `rollback.sh full` 和 `patch`

```text
apk    安全 —— 只换 App
state  安全 —— 清 App 状态
full   ⚠️ 会抹掉灰度补丁
patch  ⚠️ 会动系统分区、进 recovery
```

日常出问题用 `apk` 或 `state` 就够。这轮实测不需要 `full`/`patch`。

---

## 五、这轮要重点验的 11 个点

对应本轮修的 BUG。脚本 s2~s7 会逐项覆盖：

| # | 验证点 | 在哪验 |
|---|---|---|
| 1 | 手动预览不污染免重启链 | s3 + s5 |
| 2 | 生成新图后预览立刻刷新 | s2、s3 |
| 3 | 预览跟着切壁纸/换照片变 | s2 |
| 4 | 装 APK **不**触发自动重启 | s1 |
| 5 | 闹钟到点无条件执行 | s5 |
| 6 | 改设置立刻生效（不读旧值） | s2、s5 |
| 7 | EXIF 方向正确 | s6 |
| 8 | 开机不崩溃 | s5（BOOT_COMPLETED） |
| 9 | reboot 失败不当成功 | s4（查 logcat 有无 "reboot request FAILED"） |
| 10 | 回退装的是最新版本 | s7 |
| 11 | 脚本不报错 | 全程 |

---

## 六、准备好的东西清单

### 自动化脚本（新增）

```text
tools/run_acceptance.sh        实测主驱动，9 步，证据落盘，失败即停
tools/verify_apk_meta.sh      APK 版本/签名/label 核对
tools/verify_preview_gray.py  预览图尺寸 + 16 级灰阶校验
```

三个都已用**假 adb** 跑过分支（设备在线/离线/未授权三种状态），
不需要真机就能验证逻辑。假 adb 在 `/tmp/fakeadb/`。

### 回归检查（已有 + 新增）

```text
tools/verify_bugfix_20261229.py    25/25   ← 本轮新增
tools/verify_ui_scheme_b.py        45/45
tools/verify_wallpaper_switch.py   15/15
```

### 文档

```text
docs/TEST-CHECKLIST.md    人工版实测清单（每步含预期结果 + 失败处置）
docs/TEST-CHECKLIST.md 是「人看的」，run_acceptance.sh 是「机器跑的」，
                          两者内容一致，互为对照。
```

### 产物

```text
build/calendar-lock.apk           正式版 APK
  包名  com.duokan.calendar
  版本  1.0.0 / 10000
  签名  c8a2e9bc…（与设备上一致，可覆盖安装）
```

### 回退资产（一个没动）

```text
backups/2026-12-29-pre-vdex-patch/
  services.vdex            原版
  services.odex / .art     原版
  ota_patch_vdex.zip       补丁包（可重刷）
  ota_rollback_vdex.zip    回滚包
backups/2026-12-29-v1.0.0-baseline/
  calendar-lock-v1.0.0.apk  旧基线（兜底用，不含本轮修复）
```

**回退优先用仓库当前构建产物**（`build/calendar-lock.apk`），
旧基线只作兜底 —— 回退等于把 BUG 装回去，这点已修。

---

## 七、当前代码状态

```text
仓库    ~/.hermes/mireader/publish/mireader-lunar-standby
分支    main
提交    2786cf4  fix: 全面审计修复 11 项 BUG + 实测清单
远端    已推送，SHA 一致
工作区  干净

release/v1.0.0      2392d3b（冻结，未动）
route-c/lsposed-hook 1e684a1（隔离，未动）
tag v1.0.0          84fdd13（未动）
```

灰度补丁、回退资产、正式版分支、tag —— **本轮一个都没碰**。

---

## 八、如果晚上出问题怎么办

### App 装不上

```text
INSTALL_FAILED_UPDATE_INCOMPATIBLE
  → 签名不一致。用 bash tools/rollback.sh apk 走同一条路径
  → 或先 pm uninstall 再装（会丢设置，先确认）

INSTALL_FAILED_SHARED_USER_INCOMPATIBLE
  → system uid 冲突。先 adb shell pm uninstall com.duokan.calendar
  → 再装。这会清掉闹钟和设置。
```

### 设备不认电脑

```bash
adb kill-server && adb start-server
# 手机上确认「始终允许这台电脑进行调试」
```

### 卡在 recovery

```bash
adb shell ls /cache/recovery/
# 看 log 目录有没有报错
# 退出 recovery：adb reboot
```

### 实在不行

```bash
bash tools/rollback.sh full   # ⚠️ 会抹掉灰度补丁，需要输入 yes
bash tools/rollback.sh patch  # 再刷回来
```

**最坏情况**：设备变砖 → 用 `backups/2026-12-29-pre-vdex-patch/` 里的
原版 vdex/odex/art 走 recovery sideload 刷回。原件齐全。

---

## 九、我这边的准备工作已经做完的部分

```text
✅ 代码审计（UI/双路径/状态存储/预览链/回退链）
✅ 11 项 BUG 修复
✅ 构建 + 签名 + 版本号核对
✅ 三套回归检查（25 + 45 + 15 项全过）
✅ 脱敏扫描（无本机路径/序列号/私钥）
✅ 乱码扫描（全仓干净）
✅ 实测驱动脚本（假 adb 三态验证过）
✅ 人工版实测清单
✅ 全部提交推送
✅ skill 更新（经验已固化）
```

**只差真机。** 晚上设备接回来，说一句「设备接好了」就行。
