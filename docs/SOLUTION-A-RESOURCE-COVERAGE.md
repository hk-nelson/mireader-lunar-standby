# 方案 A：统一覆盖息屏壁纸资源族

日期：2026-12-27
状态：**已刷入设备，用户实机目视验收通过**

---

## 1. 问题：「米白版」息屏壁纸

用户反馈息屏壁纸有时是我们生成的黑底农历图，有时是原厂的米白底图。
旧重启链只改写了 4 个资源条目：

```text
res/drawable-sw748dp-hdpi-v13/photo5.png
res/drawable-sw748dp-hdpi-v13/photo6.png
res/drawable-sw748dp-hdpi-v13/photo7.png
res/drawable-sw748dp-hdpi-v13/photo8.png
```

但系统息屏合成链实际会用到更多资源。

---

## 2. 根因：系统息屏图层的真实结构

运行时反射 dump（`LcvProbe`，`android.widget.LunarCalendarView`）实证：

```text
LunarCalendarView
└── RelativeLayout
    ├── background = lunar_calendar_view_top_bg_N
    │                ← 原厂米白整屏图，1404×1872，alpha 255
    ├── ImageView    = photo5 / photo6 / photo7
    │                ← BitmapDrawable，scaleType = FIT_XY
    ├── TextView     = "27"              textSize=90  color=ffffffff
    └── TextView     = "2026 年 12 月"   textSize=45  color=ffffffff
```

要点：

- `LunarCalendarView` 自身的 `background` 为 null；
- 整屏背景由**内部 ImageView 的 BitmapDrawable** 承载；
- 容器 `RelativeLayout` 另有**另一张整屏背景**（`lunar_calendar_view_top_bg_*`）；
- `showSuspendLogo()` 每次息屏会递增壁纸索引 `mCurrentWallpaperIndex % 4`，
  存在一个分支传 `resId=0` —— 此时 ImageView 无图，只剩 `top_bg` 背景可见。

所以「米白版」= 系统走到了 `top_bg`（或 `_charging`）这些**没被改写**的原厂资源。

充电态还会让系统日期文字变淡：

```text
charging=false → ffffffff
charging=true  → ffaaaaaa
```

---

## 3. 方案 A：统一覆盖 14 个条目

所有下列资源全部写入**同一张**我们的黑底农历图（198664 bytes）：

```text
photo5.png
photo6.png
photo7.png
photo8.png
photo5_charging.png
photo6_charging.png
lunar_calendar_view_top_bg_1.png
lunar_calendar_view_top_bg_2.png
lunar_calendar_view_top_bg_3.png
lunar_calendar_view_top_bg_4.png
lunar_calendar_view_top_bg_1_charging.png
lunar_calendar_view_top_bg_2_charging.png
lunar_calendar_view_top_bg_3_charging.png
lunar_calendar_view_top_bg_4_charging.png
```

### 为什么两层同图不会重影

RelativeLayout 的 background 被系统解码为 **1755×2340**（1404×1872 × 1.25，hdpi→300dpi），
ImageView 是 FIT_XY 拉伸。两层若采样倍率不同会错位。

**实机验证**（在设备上真实构造 `LunarCalendarView` 并渲染）：

```text
background 1404×1872 + ImageView 同图：
  月历区暗像素 931697 = 931697
  月历区中间灰 19534 = 19534
  差异 0.27%，仅系统日期文字抗锯齿区

background 1755×2340 + ImageView 同图：
  结果完全一致（同上）
```

结论：两层内容相同 → 叠加后像素级无重影。

---

## 4. 实机结果

```text
刷机前 framework-res md5：3b84267f4668653c1fcda8d9a9202443
刷机后 framework-res md5：264df2fa0233b9016ce195509abf41f0
```

刷机后校验：

```text
14 个目标条目全部 == 我们的日历图（md5 a26a9de5）
resources.arsc 与刷机前一致（未损坏资源表）
```

用户实机目视验收：**「现在都是我们想用的熄屏壁纸了」**

---

## 5. 可恢复性（四层）

| 层 | 位置 | 说明 |
|---|---|---|
| ① 设备自动备份 | `/cache/mib/framework-res.original.apk` | OTA 脚本 Step2 生成，chmod 777，已实测取回验证 |
| ② 电脑端「刷机前可用状态」 | `~/.hermes/mireader/backups/2026-12-27-pre_topbg/framework-res.current.apk` | md5 3b84267f… |
| ③ 电脑端真原厂 | `~/.hermes/mireader/stock/framework-res.original.apk` | 另有副本 |
| ④ 一键回退脚本 | `~/.hermes/mireader/scripts/rollback_fr.sh` | 电脑端签名+打包+recovery，**完全不依赖设备 App** |

> ⚠️ **备份必须写在 `/cache/mib/`，不能写 `/cache/recovery/mib/`** ——
> Android 启动后 `/cache/recovery` 会被清空重建，写那儿的备份会真的丢。
> 但 OTA 包里的新 framework-res **必须从 `/cache/recovery/mib/new_fr.apk` 读**，
> 因为那是 App（uid1000）能写的唯一位置，`/cache/mib` 是 root 目录 App 写不了。
>
> 刷机后 `/cache/recovery/mib/` 里只剩字体和当天 PNG 是**正常现象**，
> 那不是备份位置。备份在 `/cache/mib/`。

### 回退方法

```bash
# 回退到「2026-12-27 方案 A 之前」的可用状态
bash ~/.hermes/mireader/scripts/rollback_fr.sh

# 回退到任意指定版本
bash ~/.hermes/mireader/scripts/rollback_fr.sh /path/to/framework-res.apk
```

底层复用：

```text
~/.hermes/scripts/mireader/build_replace_fr2.py   ← recovery 安装包打包+签名
~/.hermes/scripts/recovery_run.sh                 ← 自动进 recovery 安装并重启回系统
```

回退包已做完整空跑演练（签名成功 + 打包成功 + 依赖齐全）。

---

## 6. 注意事项

- 设备是 production build、**无 root**，`/system` 不可直接写；
  所有 framework-res 改写必须走 recovery。
- 资源桶是 `sw748dp`（1404px ÷ 300dpi × 160 = 748dp），写错桶无效。
- `resources.arsc` 必须保持不变，只替换 PNG 字节。
- OTA 脚本已升级为 v4：备份 + 打印 md5 + chmod 777 便于取回。
