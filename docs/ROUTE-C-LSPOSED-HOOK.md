# 路线丙：LSPosed Hook 原生息屏链 —— 可行性报告与落地方案

> 记录日期：2026-12-29
> 设备：小米多看电纸书 Pro 一代 / `virgo-perf1` / Android 8.1 (API 27) / 1404×1872
> 固件：`OPM1.171019.026.20220615-182206 test-keys`
> 结论：**路线丙技术上成立，且有同设备同固件的第三方实机先例。**
> 但它**不是零成本方案** —— 唯一前置条件是设备取得 Root。
>
> **2026-12-29 决策**：老大取消固件升级方向，**路线丙为唯一主路线**。

---

## 〇、一句话结论

```text
旧免重启路线（App 悬浮层）  →  已判定失败，两条平行显示链
路线丙（hook 系统 LunarCalendarView） →  可行，有先例，换图免重启
前置条件：Root（Magisk patch 自己的 boot）→ LSPosed → hook 模块
```

**路线丙可以替代旧免重启路线**，并且附带解决「灰灰灰白」周期问题。

---

## 一、为什么必须换路线：旧路线的失败机理

旧免重启路线用 App 自建独立 Surface（type=2010, title=SuspendLogo）贴图。

失败根因（用户真机试用确认）：

```text
App 悬浮层 Surface  ─┐
                      ├─ 两张平行 Surface，谁在上谁可见
系统 SuspendLogo 窗口 ─┘
```

两条链互不相干，App 悬浮层不参与系统 `SuspendLogo` 的合成与 E Ink 提交流程，
所以「显示不等价」，且叠加层随熄屏次数增加会「彻底没了」。

**路线丙的核心价值**：不再另建显示链，而是**接管系统自己那条链**，
让 `SuspendLogo` 窗口里的 `LunarCalendarView` 真正显示我们想要的图。

---

## 二、路线丙的三个技术支柱（全部已核实）

### 支柱 1：系统原生链的入口点 —— `LunarCalendarView`

从本机 `boot-framework.vdex`（dex[1]，offset `0x8e5140`，8,351,732 字节）解析：

```text
android.widget.LunarCalendarView:
  <init>(Landroid/content/Context;)          -> V
  <init>(Landroid/content/Context;, Z)       -> V
  <init>(Landroid/content/Context;, Z, I)    -> V
  <init>(Landroid/content/Context;, Z, I, Z) -> V     ← 四参构造
  init() / initView(Context) / initView2(Context)
  getTitleBgResource(I) -> I
  setOrientation(I) / addView(View) / onFinishInflate()
```

解析工具：`/tmp/svcd/lunar_sig3.py`（自建 DEX proto 解析器）。
交叉验证方式：`dexdump` 因 quickened DEX 头 checksum 不符拒绝该文件，
改用自建解析器直接读 `proto_ids` 表，参数类型逐个还原到 `Landroid/content/Context;` 等完整类型串。

**与第三方模块的 hook 参数表完全一致** —— 对方 hook 的是
`(Context.class, boolean.class, int.class, boolean.class)`，
对应本机 `<init>(Context, Z, I, Z)`。签名对得上，说明对方的适配可迁移。

### 支柱 2：`showSuspendLogo()` 走的就是这条路

本机 `services` DEX（`/tmp/svcolddex/classes0.dex`，7,848,800 字节）解析：

```text
PowerManagerService.showSuspendLogo()
  ├─ showCustomWallPaper()          → 本机恒 false（const/4 v0, #+0; return v0）
  ├─ index = mCurrentWallpaperIndex % 4
  ├─ packed-switch(index) → photo5 / photo6 / photo7 / photo8
  └─ setCalendarView(this, 0, index) → 创建 LunarCalendarView
```

**含义**：系统本来就是「用 `LunarCalendarView` 显示一张图 + 叠一层日期文字」。
路线丙不改变这个结构，只把「用哪张图」从编译期资源 ID 换成运行时文件。

### 支柱 3：Mogu 机制在 framework 里完整存在，但被阉割

`MoguWallPaper` 在 framework dex[1] 中方法集完整：

```text
setCustomWallPaper / getWallPaperPathProp / setWallPaperPath
setWallPaperProp / prepareStageDir / copyFile / clearCutomerWallPaper(?)
```

相关常量字符串：

```text
"persist.sys.mogu.wallpaper"      ← 属性键
"data/mogu/"                       ← 存放路径
"linfeifei_moguwallpaper"
"MoguWallPaper setCustomWallPaper path ->"
```

**但**：`fw_callers.py` 全量扫描 framework dex 的 method_ids，
**`MoguWallPaper` 全部方法在 framework 内零调用者**。

→ 结论：厂商写好了「用户自定义息屏壁纸」的机制，但**调用被摘掉了**，
`showCustomWallPaper()` 是个恒 false 的桩。这是全系阉割，不是本机独有。

---

## 三、第三方先例（同一台设备 · 同一固件）

### 先例 A：`Eason-Xi/MiBook` —— Root 化（前置条件）

实测设备记录：

```text
型号      MiDuoKanReaderPro / virgo-perf1
固件      MiReaderPro 1.1.15.220615
build     20220615-182206              ← 与本机一致
OTA 证书  SHA-256 A4:0D:A8:0A:59:D1:70:CA:A9:50:CF:15:C1:8C:45:4D:47:
          A3:9B:26:98:9D:8B:64:0E:CD:74:5B:A7:1B:F5:DC
```

**证书交叉验证（本机独立复核）**：

```text
$ openssl x509 -in deps/device-ota.pem -noout -fingerprint -sha256
SHA256 Fingerprint=A4:0D:A8:0A:...:5B:A7:1B:F5:DC      ← 与先例记录逐字符一致

$ cmp <(openssl x509 -in device-ota.pem -pubkey -noout) \
       <(openssl pkey -in public-aosp-testkey.pem -pubout)
（一致）                                              ← 公钥 = 公开 AOSP testkey
```

→ 本机与先例者是**同一台设备、同一固件、同一套 AOSP 测试密钥**。

其成果：

```text
✓ Magisk 31.1，用「官方工具 patch 自己的 boot.original.img」（非刷他人镜像）
✓ 经原厂 Recovery sideload 写入 boot
✓ Magisk 模块覆盖 /vendor/overlay/MiBookScreensaver.apk 实现自定义息屏图
✗ 缺点：每次换图都要重启
```

### 先例 B：`Rin010/epd-wallpaper-hook` —— 免重启（本路线的成品）

```text
✓ LSPosed 模块，作用域 = Android Framework（system_server）
✓ hook 点：android.widget.LunarCalendarView 构造函数
    beforeHookedMethod : 改写第 3 个参数（resId）
    afterHookedMethod  : 遍历 View 树找 ImageView
                        → setImageBitmap(自己 decode 的 Bitmap)
                        → 或 setDateVisibility(root, bg, GONE) 关掉系统日期层
✓ 图片运行时路径：/data/system/epd-wallpaper/images/
    写入方：App 通过 root 原子同步
    属主：system:system，权限 0640，SELinux 标签正确
✓ 读取方：Hook 在 system_server 内直接读文件
    （不经 Binder、不经 ContentProvider）
✓ 免重启刷新：hook PowerManagerService.wakeUpInternal，
    自建 AlarmManager 闹钟 → 走完整「唤醒 → 绘制 → 息屏」循环
✓ 实机验证：1404×1872 / Android 8.1
```

其源码中与我们直接相关的两段：

```java
// 1) 构造时改 resId
int resourceId = context.getResources().getIdentifier(
        selection.resourceName, "drawable", "android");
if (resourceId != 0) { param.args[2] = resourceId; }

// 2) 构造后换 Bitmap
private static boolean applyCustomImage(ImageView imageView, Selection selection) {
    Bitmap bitmap = decodeForDisplay(selection.image, imageView.getResources());
    if (bitmap == null) return false;
    imageView.setScaleType(ImageView.ScaleType.FIT_XY);
    imageView.setImageBitmap(bitmap);
    return true;
}
```

### 先例 C：`richducks/xiaomi-epd106a-live-calendar` —— hook system_server 的可行性佐证

同设备同固件，LSPosed + Zygisk hook `system_server`，
hook `PhoneWindowManager.powerPress(long, boolean, int)`，
在 Android Framework 作用域内替换电源键行为，实机验证通过。

→ **证明 Android 8.1 / API 27 上 LSPosed hook system_server 在本机可行。**

---

## 四、路线丙的落地方案

### 4.1 分层设计

```text
┌─ App（org.duokan.calendar）─────────────────────────┐
│  每日闹钟 → 生成 1404×1872 农历 PNG（含农历文字）        │
│           → root 写入 /data/system/epd-wallpaper/images/│
│           → 通知 system_server 走一次唤醒→息屏循环       │
└────────────────────────────────────────────────────────┘
                          ↓
┌─ LSPosed 模块（system_server 内）────────────────────┐
│  hook LunarCalendarView.<init>                        │
│    after : ImageView.setImageBitmap(运行时 PNG)         │
│            系统日期 TextView → GONE（日期已在 PNG 内）   │
└────────────────────────────────────────────────────────┘
                          ↓
┌─ 系统原链（不变）───────────────────────────────────┐
│  SuspendLogo 窗口 → LunarCalendarView → E Ink 提交      │
└────────────────────────────────────────────────────────┘
```

### 4.2 为什么把系统日期层设为 GONE

我们的农历 PNG 本身已经画了农历与日期文字（`render_lunar_standby.py` 现成能力）。
若不关掉系统日期层，会出现「我们的日期 + 系统日期」两层叠加。

关掉之后有两个额外好处：

```text
✓ 「灰灰灰白」周期问题自动消失（系统日期层根本不显示）
✓ 保留已刷入的 services.vdex 单字节补丁作为双保险
```

### 4.3 前置条件：Root

Root 是本路线**唯一**的真实门槛。三个可行路径：

| 路径 | 做法 | 免重启 | 风险 | 结论 |
|---|---|---|---|---|
| **R-1 Magisk** | 用官方工具 patch 自己的 `boot.original.img`，原厂 Recovery sideload 写入 | ✅ | 写 boot，变砖风险 | **推荐**，先例 A 同固件验证 |
| R-2 直接改 overlay | root 后改 `/system/vendor/overlay/framework-res__auto_generated_rro.apk` | ❌ 换图要重启 | 低（改 system 文件） | 兜底 |
| R-3 升级固件 | 刷 1.1.17+ 官方壁纸功能 | ✅ 官方支持 | **覆盖整个 /system** | 见 §六 |

Root 流程要点（先例 A 完整可复现，本机已具备前置资产）：

```text
✓ boot.original.img / recovery.original.img 备份齐全（各 32 MiB）
✓ AOSP 公开 testkey 公钥与本机证书一致
✓ 原厂 Recovery sideload 通道本轮已实机验证（刷 services.vdex 补丁用的就是它）
✓ Magisk 官方 boot_patch.sh 可直接用（ARMv7，armeabi-v7a）

关键参数（先例 A 实测配置，不要照搬到其他型号）：
  BOOTMODE=true ASH_STANDALONE=1 KEEPVERITY=true KEEPFORCEENCRYPT=true
  PATCHVBMETAFLAG=false RECOVERYMODE=false PREINITDEVICE=cache
```

**恢复保障（必须先做）**：把「含原始 boot.img 的签名恢复包」放进 `/data` 持久分区。
理由：本机**无音量键 → 无物理 recovery 入口**，只能 `adb reboot recovery`。
adb 一旦失效（未授权 / 主机换系统 / 私钥丢失），就再也没有回退通道。
先例 A 明确记录了这类真实故障（`EPD106` 仓库）。

### 4.4 免重启刷新机制

复用先例 B 的做法，但**我们要的语义更简单**：

```text
每日 00:00（设备端自足，不依赖电脑）
  → 闹钟唤醒 → App 生成新 PNG → root 写入运行时目录
  → system_server 收到通知 → 执行一次完整「唤醒 → 息屏」循环
  → LunarCalendarView 重新构造 → setImageBitmap(新 PNG)
  → E Ink 刷新
```

**关键点**：我们的 hook 只需在**每次 `LunarCalendarView` 被构造时**读一次文件。
所以「换图」不依赖任何常驻进程，只依赖一次正常的息屏循环。
这与旧路线的根本差别：旧路线要求 App 进程活着且悬浮层还在。

**待实现**：先例 B 的 `DailyLockRefresh` 有完整状态机
（`PHASE_IDLE / PREPARING / WAKING / SLEEPING / RESTORING`），
且要处理前光档位临时保存/恢复、CPU WakeLock、20 秒会话超时、
5 秒最终息屏超时。这是**本路线最复杂的部分**，不能照抄，要按我们的场景简化。

---

## 五、准备度审计

### 已核实（附证据）

```text
✓ hook 目标类与签名在本机 dex 中存在，四参构造与第三方模块 hook 参数表一致
   证据：/tmp/svcd/lunar_sig3.py 输出；boot-framework.vdex dex[1] @0x8e5140
✓ showSuspendLogo() 的真实调用链与分支（自建 DEX 解析器 + oatdump 双证）
✓ MoguWallPaper 方法集完整但 framework 内零调用者 → 确认是阉割
✓ 设备无 AVB / 无 dm-verity / bootloader 未锁 / test-keys
✓ 本机与先例 A 为同一设备同固件同证书（AOSP testkey 公钥逐字节一致）
✓ 本机已有 boot/recovery 完整备份（各 32 MiB）
✓ 原厂 Recovery sideload 通道本轮已实机验证
✓ 本机已有 services.vdex 单字节灰度补丁（已刷入，设备稳定）
✓ 本机已有 render_lunar_standby.py（农历 PNG 生成能力）
```

### 未核实（缺口）

```text
? 本机 boot.img 的实际分区状态是否与先例 A 一致（需实机读）
? Magisk 31.1 patch 本机 boot 是否一次成功（需实机）
? LSPosed 在本机 Android 8.1 + Zygisk 上的稳定性（需实机）
? showSuspendLogo() 实际实例化的是哪个 <init> 重载
  → 直接决定 hook 哪个构造器。这是必须实机确认的第一个点
? system_server 读 /data/system/... 的 SELinux 策略是否需要额外放行
? 每日唤醒→息屏循环在 E Ink 上的实际表现（刷新波形、耗电）
? 息屏画面的程序化取证（见下）
```

### 已作废

```text
✗ 「插新代码要重编 framework odex → 全量 NO CODE」
  → 路线丙用 LSPosed 运行时 hook，dex / odex / vdex 完全不动
  → 已刷入的 services.vdex 补丁不受影响
✗ 「墨案系统刷机包可解」→ 那是 6 寸 Pro2 / EPD106A，分辨率与型号不符
✗ 先前四轮程序化抓帧数据（帧像素重复、第 4 轮 0 bytes）→ 仍作废
✗ 旧「setCalendarView() 是死代码」结论 → 已被推翻（不是死代码）
✗ 旧「getWallpaperBitmap 无调用者」结论 → 仍成立
✗ 固件升级方向 → 2026-12-29 老大决定取消，不再投入
```

### 取证缺口（方法论问题，必须解决）

息屏画面的程序化取证**至今没有有效方案**：

```text
✗ adb screencap 息屏时只得到全黑合成结果
✗ /dev/graphics/fb0 → Permission denied
✗ screenrecord 抽帧 → 重复帧 / 空文件
✓ 唯一有效：单帧抓到黑底息屏内容，日期区最亮灰阶 198（非纯白 255）
```

**先例 A 的教训值得直接采纳**：
> 「休眠截图为黑屏，不能作为实体墨水屏显示内容的证据。」
> 「不能再次以 setter 返回值或属性读回代替显示验证。」

→ **验收标准只能是用户肉眼确认实体屏幕**。
程序化验收在当前权限下不可得，这一点必须如实标注，不能包装成「已程序化验证」。

---

## 六、固件升级路线 —— **已取消（2026-12-29 老大决定）**

> **决策记录**：老大明确指示「取消固件升级方向，专攻路线丙」。
> 本节保留，理由是当初的评估过程有参考价值，
> 且未来若有人（包括我自己）重提升级，这里已经写清了为什么不做。

### 6.1 当初为什么评估过升级

```text
「图片存储至 Wallpaper 文件夹内」→ 系统设置里选「锁屏壁纸」
知乎/什么值得买/B站 多方一致描述，限 1.1.17+（及更新）
作者 2024-08 留言：「最新的 1.1.17 我试了一下，确实用不了（root 方案），
  不过也没啥 root 的必要了，这个版本可以直接换锁屏画面了（虽然只能固定一张）」
```

→ 升级是**官方支持的免 root 换图**路径。

### 6.2 但成本与不确定性都高

```text
✗ 找不到可靠的公开固件包
  → 墨案刷机包（百度网盘）里附带的「小米多看系统」是 6 寸一代
  → 1.1.17+ / 20231122-151132 的包只在第三方仓库记录里出现过，未找到可下载源
✗ 升级覆盖整个 /system 分区
  → 已刷入的 services.vdex 灰度补丁丢失
  → 已改的 framework-res 农历补丁丢失
  → 墨案刷机包是整包烧录（PhoenixSuit），非增量 OTA
✗ showCustomWallPaper() 恒 false 可能是全系阉割
  → 升级不保证让 Mogu 分支复活
✗ 「只能固定一张」= 无轮换，与我们的每日农历更新诉求不同
```

### 6.3 结论：取消，不再作为情报源投入

当初留的「把固件当情报源」这条路也一并取消 —— 不再搜索、不再下载、不再比对。

```text
理由：
① 升级覆盖整个 /system → 灰度补丁 + framework-res 农历补丁全丢，
   是确定成本
② 收益不确定：showCustomWallPaper() 恒 false 可能是全系阉割，
   升级不保证让 Mogu 分支复活
③ 官方壁纸功能「只能固定一张」= 无轮换，与每日农历更新诉求不同
④ 找不到可靠公开固件包
→ 结论：不刷、不比、不投人力。
   老大若将来主动提供固件包，届时再议，不主动找。
```

---

## 七、执行顺序

```text
阶段 0（无风险，本机即可做）
  ├─ 确认 <init> 重载：showSuspendLogo() 实际调用哪个构造器
  ├─ 写 hook 模块骨架（构造器 + ImageView 查找 + setImageBitmap + 日期层 GONE）
  └─ 写运行时目录同步逻辑（root 写入 + SELinux 标签）

阶段 1（前置，有变砖风险）
  ├─ 先做恢复保障：原始 boot 签名恢复包 → /data 持久分区
  ├─ Magisk patch 本机 boot → sideload → 验证 root
  └─ 装 LSPosed（Zygisk），验证能开机、能进系统

阶段 2（核心）
  ├─ 装 hook 模块，作用域 = Android Framework
  ├─ 验证：锁屏息屏显示我们的 PNG，日期层不叠加
  └─ 验证：手动换一张图 → 走一次唤醒→息屏 → 图变了，全程未重启

阶段 3（收口）
  ├─ 每日闹钟 → 生成 PNG → 写入 → 唤醒→息屏循环
  └─ 肉眼验收 + 耗电观察
```

> **固件升级阶段已删除** —— 老大 2026-12-29 决定取消该方向。

---

## 八、与旧方案的关系

```text
方案 A（patch framework-res + 每日重启）  →  保留，仍是 fallback
路线丙（LSPosed hook）                     →  【唯一主路线】
App 悬浮层免重启                            →  已废弃，不再投入
固件升级                                    →  【已取消，不再投入】
```

方案 A 与路线丙**不互斥**：
方案 A 改的是资源（系统启动时选哪张图），路线丙 hook 的是渲染时机。
两者可以共存：hook 成功则用路线丙；hook 失效则回落到方案 A 的资源。

---

## 九、关键风险清单

| 风险 | 等级 | 说明 | 缓解 |
|---|---|---|---|
| 刷 boot 变砖 | 高 | 无物理 recovery 入口 | 先备恢复包到 /data；保留原始 boot |
| LSPosed 导致 system_server 崩溃 | 高 | system_server 崩溃 = 无限重启 | 先验证开机；模块可随时停用 |
| 每日唤醒息屏耗电 | 中 | 墨水屏按需刷新，每次刷新有功耗 | 每天只一次；观察电量 |
| E Ink 刷新波形不匹配 | 中 | 自定义 PNG 尺寸/深度不匹配可能花屏 | 尺寸固定 1404×1872、16 级灰度索引 PNG |
| 日期层叠加 | 低 | 可通过 GONE 解决 | 已纳入设计 |
| 息屏取证 | — | 程序化不可得 | 只认肉眼确认 |

---

## 十、参考资料

```text
Eason-Xi/MiBook            https://github.com/Eason-Xi/MiBook
  docs/ROOT.md             Magisk patch 自己的 boot 完整流程
  docs/SCREENSAVER.md      Magisk 模块覆盖息屏图 + 明确记录「换图要重启」
  macos/SCREENSAVER-FIRMWARE.md  独立用 oatdump 得出 showCustomWallPaper 恒 false

Rin010/epd-wallpaper-hook  https://github.com/Rin010/epd-wallpaper-hook
  EpdWallpaperHook.java    LunarCalendarView 构造器 hook（核心参考）
  DailyLockRefresh.java    每日唤醒→息屏状态机
  SystemWallpaperStore.java  /data/system/epd-wallpaper 目录与权限

richducks/xiaomi-epd106a-live-calendar
  https://github.com/richducks/xiaomi-epd106a-live-calendar
  docs/INSTALL.md          LSPosed 作用域与 Recovery 救援要求

习泯小点  https://ximin.top/blog/140.html
  息屏图修改原理：/system/vendor/overlay/framework-res__auto_generated_rro.apk
  drawable-sw748dp-hdpi-v13/photo*.png ← Pro 版尺寸目录

XLZT2333/EPD106  https://github.com/XLZT2333/EPD106
  本机型号/无 AVB/无 dm-verity/bootloader 未锁 + 无音量键无 recovery 入口的故障实录
```

## 十一、本文档的边界

```text
✓ 已核实：dex 解析结论、调用链、第三方先例的设备/固件/证书一致性
✗ 未核实：任何需要实机的环节（Root 成功率、hook 生效、显示效果）
✗ 取证限制：息屏画面程序化验证在当前权限下不可得
→ 本文任何一处都不得被引用为「已验证可显示」
```
