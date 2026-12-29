# 方案 A：统一息屏壁纸资源族（消除第4次周期性亮度差异）

日期：2026-12-28

> ## ⚠️ 本方案已被【单字节 dex 补丁】取代，勿再执行
>
> **状态（2026-12-29 更新）**：✅ 已实施并完成实机验证。
>
> ```text
> 实际采用的方案：patch services.vdex 里的 dex 字节码
>   const/4 v0, #+2  (12 20)  →  const/4 v0, #+3  (12 30)
>   使 if-le 恒成立 → index 0/1/2/3 全部走灰色分支
>
> 设备端 services.vdex md5 = 8a472d51214c21ba73aaf37f83fc55b2
> 原版（未打补丁）md5      = 88c77c4ecf0c164fc342acd58b425e25
> ```
>
> **为什么不用方案 A（替换 framework-res 里 4 张 photo）**：
>
> ```text
> ① 浅色分支的 0xffffffff 是【硬编码常量】，不是资源 → 换资源根本改不到它
> ② 改 framework-res 要动整个资源表，体积大、回退成本高、且影响面广
> ③ dex 字节码补丁只改 1 个字节，指令长度不变（所有偏移表仍有效），
>    不动 odex/art，校验链不变
> ```
>
> **本文档保留为研究记录**（机制分析过程有参考价值），
> 但第 6 节「部署步骤」**已过期，不要照做**。
> 现行工具是 `tools/patch_suspend_text_color.py` + `tools/build_ota_vdex.py`，
> 见 [`FIX-suspend-text-color-cycle.md`](FIX-suspend-text-color-cycle.md)。

---

## 1. 现象

用户观察：连续熄屏时，第 4 次左上角「系统日期」看起来比前 3 次更亮，周期性出现。

## 2. 机制（用 dexdump 原始输出核对，非猜测）

### 2.1 四槽位轮换

`PowerManagerService.showSuspendLogo()`（code `0x32c540`）：

```
0011: sget  v0, mCurrentWallpaperIndex:I
0013: rem-int/lit8 v2, v0, #int 4      ← % 4
0015: sget  v0, mCurrentWallpaperIndex:I
0017: add-int/lit8 v0, v0, #int 1      ← 每次 +1
0019: sput  v0, mCurrentWallpaperIndex:I
001b: packed-switch v2, payload@007e
001e: move  v0, v6                     ← v6 = 0（default 分支）
001f: invoke-direct {v7, v0, v2}, setCalendarView:(II)V
```

packed-switch payload（`0x32c64c`，ident=0x0100，size=4，first_key=0）：

| index | 目标 insn | const 资源 | 资源名 |
|---|---|---|---|
| 0 | 006d | `0x0108061b` | `drawable/photo8` |
| 1 | 0071 | `0x01080614` | `drawable/photo5` |
| 2 | 0075 | `0x01080617` | `drawable/photo6` |
| 3 | 0079 | `0x0108061a` | `drawable/photo7` |

> ⚠️ 早期用自写解码器时把第 4 个 case 误判为不存在。**dexdump 原始字节才是准的**。

### 2.2 日期层的底图随 index 变化

`setCalendarView(v0=resId, v1=index)` 把 index 传给 `LunarCalendarView`，
后者 `getTitleBgResource()` 按 index 返回：

| index | 底图资源 |
|---|---|
| 0 | `lunar_calendar_view_top_bg_1`（+ `_charging`） |
| 1 | `lunar_calendar_view_top_bg_2`（+ `_charging`） |
| 2 | `lunar_calendar_view_top_bg_3`（+ `_charging`） |
| 3 | `lunar_calendar_view_top_bg_4`（+ `_charging`） |

### 2.3 息屏图层的真实结构

（`docs/SYSTEM-SUSPEND-MECHANISM.md` 已记录，此处为归纳）

```
LunarCalendarView
└── RelativeLayout
    ├── background = lunar_calendar_view_top_bg_N   ← 整屏底图（1404×1872, alpha 255）
    ├── ImageView    = photo5 / photo6 / photo7 / photo8  ← FIT_XY
    ├── TextView     = "28"             color=ffffffff
    └── TextView     = "2026 年 12 月"  color=ffffffff
```

**结论：第 4 次的差异来自两处** ——
1. ImageView 用的插画不同（photo7）；
2. 日期层底图不同（top_bg_4）。

文字颜色**不随 index 变化**（`getView` 里是固定常量，
`initView` 中无按 index 分支的 `setTextColor`），所以差异只在底图。

## 3. ★ 关键发现：之前只替换了 4 张 photo，top_bg 从未替换

逐字节 diff（`framework-res.original.apk` vs 各工作副本）：

```
work-12-26    : 4 项不同  ← 只有 photo5..8
current-dev   : 8 项不同  ← 4 photo + 4 个 META-INF 签名文件
```

`lunar_calendar_view_top_bg_1..4` 在**所有**已部署过的 APK 里
md5 都与原厂完全相同 —— 从来没被改过。

而 `RecoveryUpdater.java` 源码里的 `EXTRA_TARGETS` 早就列了 top_bg，
编译产物里也有这 10 个字符串 —— 说明**设备端 App 的更新链没真正跑成功**
（或设备上那份 framework-res 是 App 更新前的旧版）。
**这需要实机确认**，见第 6 节。

## 4. 方案 A 的做法

把这 14 个条目全部替换成**同一张**日历图：

```text
photo5.png  photo6.png  photo7.png  photo8.png
photo5_charging.png  photo6_charging.png
lunar_calendar_view_top_bg_1..4.png
lunar_calendar_view_top_bg_1..4_charging.png
```

因为 top_bg 与 photo 会**叠加显示**，填同一张图 → FIT_XY 后像素完全相同
→ 叠加结果 == 单张图，**无重影、无摩尔纹**。

效果：4 个槽位的背景与日期层底图**像素级一致** → 周期性亮度差异消除。

## 5. 已完成（静态，全部真实执行过）

### 5.1 产物

```text
~/.hermes/mireader/work/schemeA/
├── cal_2026-12-28.png           # 日历图 1404×1872 灰度，日期区底色=12
├── framework-res_schemeA.apk    # 替换 14 项后的 APK
├── fr_schemeA_signed.apk        # platform 签名
└── install_schemeA.zip          # recovery 安装包
```

### 5.2 静态校验结果（全部通过）

```text
resources.arsc 字节级未改动
  stock 25409540 bytes  md5=7def7a3c6a6da16e0e36e34369f5e5b7
  new   25409540 bytes  md5=7def7a3c6a6da16e0e36e34369f5e5b7   ✅

aapt2 dump resources 完整 dump md5
  stock = new = 4fca79d4704870e08735b16249a6cdfe               ✅
  （与 PRO_NOTES 记录的原厂不变量一致）

差异条目 = 恰好 14 项，全部为同一张 PNG
  md5 = 88f6a3647a71d2a0faf5d370850b564b                        ✅

4 槽位合成结果像素级一致
  index 0/1/2/3 合成 md5 全 = 5a2d699c56f3986e                ✅

platform 证书 SHA-256
  c8:a2:e9:bc:cf:59:7c:2f:b6:dc:66:be:e2:93:fc:13:f2:fc:47:
  ec:77:bc:6b:0d:52:c1:1f:51:19:2a:b8                            ✅（与记录一致）

recovery 包内 new_fr.apk md5 = 签名件 md5 = 827e304fd8b130df81d45f6535b06bb5  ✅
```

### 5.3 脚本

```text
~/.hermes/scripts/mireader/patch_scheme_a.py     # 14 项替换（完整路径键，不误选 _land）
~/.hermes/mireader/scripts/deploy_schemeA.sh     # 部署 / verify / rollback
~/.hermes/mireader/scripts/verify_schemeA.sh     # 连续4次熄屏抓帧
~/.hermes/mireader/scripts/compare_slots.py      # 程序化比对（已自测通过）
```

`compare_slots.py` 自测：全同 → rc=0 判 ✅；第4轮造差异 → rc=2 判 ★，
并能量化（平均差/最大差/不同像素数/百分比）。

## 6. 待办（设备连接后）

> ⚠️ **本节已过期，勿照做。**
> 灰度补丁已于 2026-12-29 刷入并完成实机验证（设备端 md5 `8a472d51…`）。
> 本节列的是方案 A（换 framework-res）的部署步骤，已被单字节 dex 补丁取代。
> 需要重新部署请用 `tools/rollback.sh patch` 或 `tools/patch_suspend_text_color.py`。

1. `bash ~/.hermes/mireader/scripts/deploy_schemeA.sh`
   → recovery 安装，自动重启回 Android（约 70~90 秒）
2. `bash ~/.hermes/mireader/scripts/deploy_schemeA.sh verify`
   → 校验设备内 framework-res md5 == `827e304fd8b130df81d45f6535b06bb5`
3. `bash ~/.hermes/mireader/scripts/verify_schemeA.sh`
   → 4 连拍 + 像素比对，看是否 4 次完全一致
4. **顺带查清**：设备上 framework-res 的 md5 是多少？
   - 若 == `827e304f...` → 本次部署成功
   - 若 == 某个「只改了 4 张 photo」的旧值 → 说明 App 的每日更新链
     一直在用旧逻辑，**需要同步修 App**（否则明天 05:10 会打回原状）
5. 充电态验证：插电时第 4 次是否也一致（`_charging` 变体已一并替换）
6. 回滚：`bash ~/.hermes/mireader/scripts/deploy_schemeA.sh rollback`

## 7. 资源选择的关键前提（已核实）

设备实际配置：`sw748dp / 300dpi`（logcat 实测
`sw748dp w748dp h912dp 300dpi`），1404×1872 屏。

- 生效资源桶 = `drawable-sw748dp-hdpi-v13` —— **我们的替换桶正确**
- `photo7` / `photo8` 只在 sw748dp 桶存在，不存在「漏替换别的桶」的问题

## 8. 踩坑记录

- **dexdump 会在这段 packed-switch 上错位**（把第 4 个 case 显示成乱码）。
  自写解码器也可能因寄存器半字节编码出错。**最终以 dexdump 原始字节为准**。
- `patch_framework_res.py` 的 `find_entries` 用 `endswith(f"/{name}.png")`，
  对 `photo5` 会命中 `photo5_land.png`；方案 A 改用完整路径键规避。
- `compare_slots.py` 里 `re` 必须在模块顶层 import（函数内用了 `re.match`）。
- e-ink 熄屏后 `screencap` 只有全黑帧；必须用 `screenrecord` 抽帧。
- 熄屏要用 `input keyevent 26`（数字码），`KEYCODE_POWER` 在这台设备上无效。
