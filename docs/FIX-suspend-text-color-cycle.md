# 修复：息屏日期文字「灰灰灰白」周期问题

**日期**：2026-12-29
**设备**：小米多看 Pro（`virgo_perf1`），Android 8.1 / SDK 27
**状态**：✅ 已刷入实机验证，system_server 正常启动

---

## 一、现象

息屏时左上角显示的日期文字，颜色按周期变化：

```text
第 1 次息屏 → 灰
第 2 次息屏 → 灰
第 3 次息屏 → 灰
第 4 次息屏 → 纯白   ← 异常
（循环）
```

用户原话：**「灰灰灰白，周期出现」**。

关键是：**不是图片资源不一致**。四张 `photo5..8` 资源的 md5 完全相同
（详见 `SCHEME-A-UNIFIED-SLOTS.md`），差异在**系统运行时绘制的日期文字层**。

---

## 二、根因

### 2.1 调用链

```text
PowerManagerService.showSuspendLogo()
    index = mCurrentWallpaperIndex % 4          ← 4 槽位轮换
    setCalendarView(this, 0, index)

PowerManagerService.setCalendarView(int resId, int index)
    const/4 v0, #+2          ← dex 字节 12 20
    if-le v7, v0, :cond_0    ← dex 字节 37 07
      ├─ index <= 2 → blackTextView = true
      │    → 文字取资源色 0xffaaaaaa（灰）
      └─ index >  2 → blackTextView = false
           → 文字用硬编码 0xffffffff（纯白）
```

`index` 取值 0/1/2/3。第 4 次（`index == 3`）越界，走了纯白分支。
**这就是 off-by-one：判定上界应是 3，实际写成了 2。**

### 2.2 为什么不改资源就能修

两条分支的颜色来源不同：

```smali
iget-boolean v0, p0, blackTextView
if-eqz v0, :cond_2
  getResources().getColor(0x01060000)   ← true  分支：读资源 #ffaaaaaa
:cond_2
  move v0, v8                            ← false 分支：硬编码 -1 = #ffffffff
  setTextColor(v0)
```

- 深色（灰）分支来自资源 → 改资源能改它
- 浅色（白）分支是**硬编码常量 `0xffffffff`** → **改资源改不了它**

而症状恰恰出在硬编码那一侧。所以：**只能改代码**。

> ⚠️ 只查深色值会得出错误结论。两个分支都要查。

### 2.3 为什么不改 framework-res 的 `top_bg` 就能修

`SCHEME-A-UNIFIED-SLOTS.md` 记录的方案 A（14 条资源全部统一）
解决的是**插画/底图**不一致，解决不了**文字颜色**这一层 ——
文字是系统控件运行时绘的，叠在位图之上。

---

## 三、关键发现：为什么可以只改 1 个字节

### 3.1 目标方法是解释执行的

用设备自带 `oatdump` 导出出厂 ODEX：

```bash
adb shell "/system/bin/oatdump --oat-file=/system/framework/oat/arm/services.odex" \
  > /data/local/tmp/svc_oat.txt
```

```text
PowerManagerService.setCalendarView:
  code_offset = 0x0
  NO CODE!
```

`NO CODE` = 该方法**没有编译成 ARM 机器码**，由 ART 解释执行 dex 字节码。
→ **改 dex 字节码就生效，不需要重编机器码。**

### 3.2 指令编码

```text
const/4 vA, #+B  →  0x12, (B << 4) | A
```

| 目标 | 编码 |
|---|---|
| `v0, #+2` | `12 20` |
| `v0, #+3` | `12 30` |

`const/4` 是 **1 个 code unit**，改立即数不改变指令长度
→ dex 里所有偏移表 / try-catch 表保持有效。

### 3.3 为什么不用重算校验和

一般规则是改完 dex 要重算 header 的 SHA-1 + adler32。**但这里不用**：

```text
① 出厂 vdex 内 dex 的 header checksum / signature 本来就与内容不匹配
   （quickened 后的残留）
   → 设备能正常启动 ⇒ ART 并不校验它
   → 原位改 1 字节、不动 header，是安全的
```

`libart.so` 里能直接找到 ART 的两条不同消息路径：

```text
"Ignoring bad checksum (%08x, expected %08x)"   ← ART 加载 vdex 内 dex：宽容
"Bad checksum (%08x, expected %08x)"             ← dex2oat：严格
```

### 3.4 为什么 odex 和 art 都不用动

```text
services.vdex  header[0x18] = 0x1e4d05e7  ← OatDexFile checksum
services.odex  OatDexFile.checksum = 0x1e4d05e7   ← 一致

services.art  [0x10] = OAT checksum（odex 的）
services.art  [0x2c] = IMAGE FILE LOCATION OAT BEGIN（odex 的）
```

`art` 是由 `odex` 生成的 app image，记录的是 **odex 自身**的校验信息。
odex 不动 → art 不动。

```text
dex2oat-cmdline（出厂 OAT header 内保存）：
  --boot-image=.../boot.art
  --dex-file=javalib.jar
  --dex-location=/system/framework/services.jar
  --oat-file=javalib.odex
  --android-root=.../system
  --compiler-filter=speed-profile
  --profile-file=.../profile.prof
  --app-image-file=javalib.art
  --image-format=lz4
```

**结论：最终只需要替换 1 个文件**

```text
/system/framework/oat/arm/services.vdex
```

### 3.5 走过的弯路（为什么不重编）

曾试过用设备自带 `dex2oat` 重编完整三件套（odex/vdex/art）。**静态自洽，但不能用**：

```text
新编 odex：33416 个方法全部 NO CODE
出厂 odex：约 4300 个方法有机器码，29095 个 NO CODE
```

`dex2oat` 编译 `speed-profile` 时跳过了 quickened 方法，
重编结果会让 system_server **几乎全解释执行** → 严重性能退化。

> 这条路的教训：**「能生成自洽的文件」≠「能刷机」**。
> 必须额外审计编译产物的**方法代码状态分布**。

---

## 四、补丁位置

```text
文件：/system/framework/oat/arm/services.vdex
  vdex010 布局：header(28字节) + dex(7848800) + verifier_deps + quickening_info
  dex 起始偏移：0x1c (28)

  dex 内相对偏移：0x32c184   ← 指向 `12 20` 的第二字节
  vdex 内绝对偏移：0x32c1a1

  原值：12 20   (const/4 v0, #+2)
  新值：12 30   (const/4 v0, #+3)
```

补丁前后上下文：

```text
前：3f 00 00 00 12 12 12 f4 12 20 37 07 3a 00 12 00 01 01
后：3f 00 00 00 12 12 12 f4 12 30 37 07 3a 00 12 00 01 01
                              ^^^^^
                       const/4 v0,#3 | if-le v7,v0,+58
```

---

## 五、工具

```text
tools/patch_suspend_text_color.py    单字节补丁器 + 自检 + 校验
tools/build_ota_vdex.py              打包 recovery 可装的 OTA（含回滚包）
tools/recovery_run.sh                推包 → App 写 command → 进 recovery → 自动重启
```

### 用法

```bash
# 1) 拉原件
adb -s $SER pull /system/framework/oat/arm/services.vdex services.vdex

# 2) 打补丁（自带完整性检查）
python3 tools/patch_suspend_text_color.py services.vdex services.patched.vdex

# 3) 校验
python3 tools/patch_suspend_text_color.py --verify services.patched.vdex

# 4) 打成补丁包 + 回滚包
python3 tools/build_ota_vdex.py services.patched.vdex ota_patch_vdex.zip
python3 tools/build_ota_vdex.py --rollback services.vdex.orig ota_rollback_vdex.zip

# 5) 刷入
bash tools/recovery_run.sh ota_patch_vdex.zip
```

### 补丁器的完整性检查（每次都跑）

```text
✓ 文件长度不变
✓ 差异字节数: 1
✓ vdex header 未改动
✓ quickening/verifier 区未改动
```

**任何一项不过就中止，不写文件。**

---

## 六、实机验证

### 6.1 刷入结果

```text
刷入前设备 md5：
  services.vdex  88c77c4ecf0c164fc342acd58b425e25   （原版）
  services.odex  37ea0d0b7304b286427a591e11b2e4b2
  services.art   b4ffab2c07c6bfd5538129639e0e3f1f

刷入后设备 md5：
  services.vdex  8a472d51214c21ba73aaf37f83fc55b2   （补丁版）
  services.odex  37ea0d0b7304b286427a591e11b2e4b2   （未动 ✓）
  services.art   b4ffab2c07c6bfd5538129639e0e3f1f   （未动 ✓）
```

设备回读 dex 补丁点：`1230` ✓

### 6.2 系统健康

```text
system_server  PID 1903  正常存活
zygote         PID 1731  正常存活

logcat 检查：
  ✗ 无 FATAL
  ✗ 无 AndroidRuntime 崩溃
  ✗ 无 dex checksum 错误
  ✗ 无 "Failed to open dex"
  ✗ 无 VDEX/OAT 加载错误
```

### 6.3 息屏画面

```text
SurfaceFlinger 图层：
  SuspendLogo#0   ← 系统息屏叠加层
  layerStack=0  z=221000  pos=(0,0)  size=(1404,1872)
  pixelformat=RGBx_8888

抓到的真实息屏帧（screenrecord）：
  墨迹 224 万（冻结帧约 6.8 万 / 白屏约 3 万）→ 是真实画面，不是冻结帧
  左上角日期文字区：x=32~112, y=26~51
  中间调像素 252 个，最深灰阶 41
  最亮灰阶 198  ← 不是纯白 255
```

---

## 七、局限与未完成项

⚠️ **「4 次全部为灰」的逐轮像素验收未完整完成。**

- `screenrecord` 息屏后只产出 2 帧；
- 连续 4 轮录制的抽帧**像素完全一致**（墨迹都是 2242023，文字像素都是 263），
  说明抓到的不是每一轮各自的画面，**这批数据按 skill 的判据整批作废**；
- 系统日志只打 `show logo begine`，**不打印 index**，无法建立
  「帧 ↔ index」的对应关系。

**最终效果由用户肉眼确认**（2026-12-29：「确认解决问题了」）。

程序化证据只覆盖到：
- 补丁字节已落盘且生效 ✓
- system_server 正常启动、无任何加载错误 ✓
- 抓到的息屏帧中日期文字最亮灰阶 198（非纯白 255）✓

> 教训：e-ink 抓帧必须先验「墨迹有跃变」，一批帧整图墨迹相同 → 直接作废。
> 详见 `PITFALLS.md` 与 skill `eink-screen-verification`。

---

## 八、回滚

```bash
# 用回滚包
python3 tools/build_ota_vdex.py --rollback services.vdex.orig ota_rollback_vdex.zip
bash tools/recovery_run.sh ota_rollback_vdex.zip
```

备份位置（本地）：

```text
~/.hermes/mireader/backups/2026-12-29-pre-vdex-patch/
    services.vdex     88c77c4ecf0c164fc342acd58b425e25
    services.odex     37ea0d0b7304b286427a591e11b2e4b2
    services.art      b4ffab2c07c6bfd5538129639e0e3f1f
    ota_patch_vdex.zip
    ota_rollback_vdex.zip
    README.md
```

设备侧备份：OTA 脚本会先备份到 `/cache/mib/services.vdex.original`（chmod 777）。

---

## 九、参考

- `SCHEME-A-UNIFIED-SLOTS.md` —— 方案 A（14 条资源统一），与本补丁互补
- `PITFALLS.md` —— recovery 侧硬约束、e-ink 抓帧陷阱
- `SYSTEM-SUSPEND-MECHANISM.md` —— 息屏图层与机制
- skill `eink-screen-verification` —— e-ink 像素验收方法论
- skill `mireader-calendar-lock` —— 本项目主 skill
