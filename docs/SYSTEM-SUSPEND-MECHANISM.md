# 多看系统息屏壁纸机制梳理（2026-12-27）

> 依据：`system_server` DEX 反汇编（`sv_dump.txt`）+ `framework-res.apk` 资源表实读
> + 运行时反射 dump。设备已拔，本文为离线复核结论。

---

## 一、系统怎么画息屏壁纸

### 1.1 完整调用链（从 system_server 反汇编还原）

```text
PowerManagerService.goToSleepNoUpdateLocked()   ← 熄屏入口
  └ mStandbyMode = 1                              （进入待机组）
  └ 投递延时任务 → -wrap40：
        if (isSuperModeOpen())  →  isNomalMode()  →  (mStandbyMode == 0)
             showSuspendLogo()
  └ 唤醒时 wakeUpNoUpdateLocked() → mStandbyMode = 0
```

### 1.2 `showSuspendLogo()` 的取图逻辑（核心）

```java
private void showSuspendLogo() {
    if (showCustomWallPaper()) return;          // ★ 恒 false，见 1.4
    int idx = mCurrentWallpaperIndex % 4;        // 轮换索引
    mCurrentWallpaperIndex++;                   // ★ 只增，不持久化
    switch (idx) {
        case 0: resId = 0x01080614; break;      // drawable/photo5
        case 1: resId = 0x01080617; break;      // drawable/photo6
        case 2: resId = 0x0108061a; break;      // drawable/photo7
        case 3: resId = 0;            break;      // ★ 无图
    }
    setCalendarView(resId, idx);
    // 然后：new WindowManager.LayoutParams(TYPE_SUSPEND=2006, ...)
    //       WindowManager.addView(view, "SuspendLogo")
}
```

### 1.3 `setCalendarView(resId, idx)` 的分支

```java
private void setCalendarView(int resId, int index) {   // 源码行 1711–1723
    if (index <= 2) {                                  // ★ idx==3 不建日历视图
        LunarCalendarView v = new LunarCalendarView(this, false, resId, charging);
        v.setLayoutParams(new ViewGroup.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        ...
    }
    ...
}
```

### 1.4 厂商「自定义息屏图」通道是死的

```text
App → IPowerManager.setCustomerWallPaper(path)          → 返回 true
   → PowerManagerService.setMoguCustomerWallPaper(path)
     → MoguWallPaper.setWallPaperProp(path)              → 只写属性
       → persist.sys.mogu.wallpaper                     → 无人读取

PowerManagerService.showCustomWallPaper():
    0000: const/4 v0, #int 0
    0001: return v0
    ★ 方法体只有这两条指令，恒返回 false
```

ROM 里 `MoguWallPaper` 只出现 1 次（写属性那处），
`mogu.wallpaper` 在 framework dex 里 0 次。**这版固件的厂商自定义息屏图功能是残废的。**

### 1.5 `LunarCalendarView` 的真实结构（运行时反射 dump）

```text
android.widget.LunarCalendarView (extends LinearLayout)
└── RelativeLayout
    ├── background = lunar_calendar_view_top_bg_N   ← 米白整屏图（1404×1872）
    │                系统解码成 1755×2340（hdpi→300dpi，×1.25）
    ├── ImageView    = photo5 / photo6 / photo7      ← BitmapDrawable，scaleType=FIT_XY
    ├── TextView     = "27"              textSize=90  color 由 blackTextView 决定
    └── TextView     = "2026 年 12 月"   textSize=45
```

构造签名（实测）：

```text
LunarCalendarView(Context, boolean p2, int resId, boolean p4)
    p2 → mCharging      （选 photo5 还是 photo5_charging）
    p4 → blackTextView  （p4=false → ffffffff；p4=true → ffaaaaaa）
```

### 1.6 原厂 8 张图的分工（实读 stock framework-res）

```text
top_bg_1..4   米白整屏底图（蒲公英 / 飞鸟 / 松树雪 / 熊猫）
              ★ 是「亮屏壁纸」，息屏时被 LunarCalendarView 当 background 铺底

photo5  RGB  黑底 + 蒲公英 + 文字
photo6  RGB  黑底 + 螺旋书廊
photo7  RGB  黑底 + 行星宇宙
photo8  L    黑底 + 文字「凡是过往，皆为序章」

photo5_land / photo6_land / photo2..4_land  ← 横屏用（1872×1404）
```

**结论：系统息屏是「米白底图 + 半透明黑底插画 + 系统日期文字」三层叠加。**

### 1.7 WMS 对 SuspendLogo 窗口有专门分支

`WindowManagerService.addWindow()` 里：

```text
if (windowTitle.equals("SuspendLogo") && attrs.type == 2006) {
    updateFocusedWindowLocked(false, false);
    computeImeTarget(true);
    assignWindowLayers(false);            // ★ 重新分配图层
    setInputFocusLw(mCurrentFocus, false);
    updateInputWindowsLw();
    updateOrientationFromAppTokensLocked(false, ...);
    sendNewConfiguration(...);
}
```

**这是系统给「息屏图」开的后门：只有 title=="SuspendLogo" 且 type==2006 的窗口
才会被特殊对待（重排图层、清焦点、锁输入）。**
普通 App 窗口（哪怕 type=2010）走不到这个分支。

---

## 二、方案 A（重启）与系统怎么配合

```text
App 生成当天 PNG（1404×1872）
  ↓ 纯 Java 流式 ZIP 替换，改写 framework-res.apk 内 14 项资源
res/drawable-sw748dp-hdpi-v13/
  photo5 / photo6 / photo7 / photo8
  photo5_charging / photo6_charging
  lunar_calendar_view_top_bg_1..4
  lunar_calendar_view_top_bg_1..4_charging
  ↓ 拷 OTA 包 → /cache/recovery/update.zip → 写 /cache/recovery/command
  ↓ reboot recovery → recovery 安装 → 自动重启回 Android
  ↓
system_server 冷启动，重新加载 framework-res.apk
  ↓
showSuspendLogo() → setCalendarView(0x01080614, idx)
  ↓
系统用「我们写进去的资源」建 LunarCalendarView
  ↓
窗口 title="SuspendLogo" type=2006 → 命中 WMS 特殊分支
  ↓
e-ink 整屏刷新，显示我们的图 + 系统日期文字
```

**配合关系一句话：方案 A 不与系统争窗口，它就是给系统「喂资源」。**
系统照常走自己的链路，只是资源内容被我们换了，所以显示效果与原厂完全同构。

**这就是为什么方案 A 的视觉零差异、也为什么它必须重启** ——
framework-res.apk 是 system 分区静态文件，AssetManager 在 system_server 启动时加载一次。

---

## 三、免重启（新方案）可行路径与堵点

> 前提：不再使用 App 自绘悬浮层，必须走系统自己的取图通道。

### 路径 A：让系统进程重新加载 framework-res（不重启）

**思路**：改写 framework-res.apk 后，让 system_server 的 AssetManager 重新指向它。

**堵点**：

```text
① system_server 的 AssetManager 在 zygote fork 时就已建立，
   framework-res.apk 通过「asset path」加载，重载 API 不对外暴露。
② ResourcesManager.updateResourcesForPath() 是 Android 9+ 才有的，
   本 ROM（8.1）没有 —— 实测 sv_dump 里该方法出现 0 次。
③ 即使有办法让 system_server 重新读资源，
   仍然要先能写 /system/framework/framework-res.apk
   → 该路径只有 recovery 挂载后能写 → 还是要重启。
```

**结论：此路在本 ROM 不通。**

### 路径 B：RRO（Runtime Resource Overlay）覆盖 photo5

**思路**：装一个 overlay APK，把 `drawable/photo5` 指向我们的图。

**堵点（已实测）**：

```text
① photo5 (0x01080614) 在 resources.arsc 里【没有 PUBLIC 标记】
   对照：alert_dark_frame (0x01080000) 是 PUBLIC
   → Android 8.1 的 RRO 只能覆盖 public 资源
② 装得上、enable 得了、idmap 也重建了，但 system_server 根本不用它
   （历史误判：手动 AssetManager.addOverlayPath() 读到内容，
     以为 overlay 生效了 —— 那只是手动加载，不代表 system_server 会用）
③ 要把 photo5 改成 PUBLIC，必须改 resources.arsc
   → resources.arsc 在 framework-res.apk 里 → 又要 recovery + 重启
```

**结论：此路在本 ROM 不通。**

### 路径 C：厂商「自定义息屏图」官方通道

**堵点**：`showCustomWallPaper()` 方法体只有 `const/4 v0,0; return v0`，恒 false。
链路 `setCustomerWallPaper → setMoguCustomerWallPaper → setWallPaperProp` 只写属性，
无人读取。

**结论：此 ROM 该功能被阉割，此路不通。**

### 路径 D：改 system_server 代码，让 showSuspendLogo 读我们的文件

**思路**：patch `services.jar`，把 `setCalendarView` 里的 resId 常量改成指向
一个 App 可写路径的动态资源。

**堵点**：

```text
① 改 services.jar → 写 /system/framework/services.jar → recovery + 重启
② 签名校验：services.jar 由 platform key 签名，改了要重新签名，
   还要匹配 vdex/odex（Android 8.1 有 vdex）
③ 改 system_server 崩溃 = 设备变砖，风险远高于方案 A
```

**结论：可行但需要重启，且风险极高，不建议。**

### 路径 E：★ 唯一有希望的免重启路径 —— 让「系统自己的窗口」显示我们的图

**关键洞察**：系统取图的两条路都是「拿一个 resId」：

```text
showSuspendLogo → setCalendarView(resId, idx)
                     └ new LunarCalendarView(this, false, resId, charging)
                          └ 内部必然 setImageResource(resId) / getDrawable(resId)
```

`resId` 是硬编码常量。但 **LunarCalendarView 是系统 widget，它用的是
system_server 的 Resources**。所以问题变成：

```text
能不能让 system_server 的 Resources.getDrawable(0x01080614)
返回我们的 PNG，而不改 framework-res.apk？
```

**子路径 E1：把我们的图塞进 system_server 已经加载的 AssetManager 路径**

```text
AssetManager 有 public API：addAssetPath() / setAssetPaths()
★ 但 App 调的是「自己的」AssetManager，不是 system_server 的。
  system_server 的 AssetManager 是 native 层单例，跨进程改不了。
```

**子路径 E2：换掉 photo5 的实际字节 —— 但资源表在只读分区**

```text
★ 已排除：写 /system 需要 recovery。
★ 已排除：/data 无法被 system_server 读取（SELinux + uid 隔离）。
```

**子路径 E3：借系统已有的「可换资源」机制**

```text
候选机制（需逐一实测）：
  ① WallpaperManagerService 的 setWallpaper()  —— 这是【亮屏壁纸】，
     息屏链路不读它（实测息屏帧与亮屏壁纸无关）
  ② 厂商 setCustomerWallPaper —— 已死
  ③ 任何 RRO 机制 —— photo5 非 public，已死
```

### 三、结论：可行路径排序

```text
★ 最现实且已验证：方案 A（改 framework-res + recovery 重启）
   —— 零差异、零风险、已有完整回退链

⚠ 免重启的可行方向（需继续挖）：
   1. 找到系统里【另一个可被 App 换掉、且息屏链路会读】的资源槽
      —— 例如 top_bg 是否走的是某个可配置路径？
      —— 例如 photo 的 PNG 是否可以通过 WallpaperManager 间接替换？
   2. 走「系统窗口」路线：不是自己造悬浮层，而是想办法让
      系统那个 title="SuspendLogo" 的窗口显示我们的图
      —— 关键是搞清 system_server 的 Resources 能否被影响
   3. 接受「视觉非零差异」但保证「不消失、不叠加」：
      即便走 App 自绘，也必须做到与系统窗口互斥、生命周期与系统一致
      —— 但这已被用户明确否决（不要再搞悬浮层）
```

---

## 四、悬浮层方案为什么必然失败（用户实测反馈的机理解释）

用户反馈：**「免重启是在系统壁纸上面加一层悬浮层，跟重启系统加载的不一样，
熄屏几次就彻底没了，只剩系统壁纸了。」**

对应机制：

```text
① 「跟重启系统加载的不一样」
   App 自绘 = 自己的 Surface 走自己的 e-ink 提交路径
   系统     = SuspendLogo 窗口，命中 WMS 特殊分支（重排图层、锁输入）
   → 两条路径的图层顺序、e-ink 刷新模式、density 解码都不同
   → 即便像素接近，合成结果也不等价

② 「熄屏几次就没了」
   系统 showSuspendLogo 每次熄屏 mCurrentWallpaperIndex++，
   %4 轮换，第 4 次 idx==3 → resId=0 → 系统不建日历视图
   → 系统那条链只留 top_bg 米白底
   → App 悬浮层若被系统刷新覆盖/服务被杀，就只剩系统壁纸

③ 更根本：App 悬浮层的生命周期与系统 SuspendLogo 不绑定
   系统的窗口每次熄屏重建、亮屏销毁；
   我们的服务可能被系统回收、被后台执行限制挡住、
   进程被杀后不重建（poll 在内存里）
   → 「熄屏几次就没了」是必然，不是偶发
```

**结论：悬浮层与系统窗口是两条平行的显示链，无法合成一条。**
用户要求重新提出免重启方案、且不用悬浮层 —— 这个判断是对的。
