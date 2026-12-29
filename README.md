# 小米多看 Pro 息屏日历

把小米多看 Pro 的息屏画面换成农历日历，每天自动更新。全部在设备端完成，不用连电脑。

```
息屏时显示：农历日期 + 星期 + 节气
```

---

## 原理

系统的息屏画面是 `framework-res.apk` 里的一组静态图片。做法：

```
App 生成日历图 → 替换 framework-res.apk 里的息屏图片 → recovery 安装 → 重启生效
```

每天定时重复一次。

需要改的是 **14 个**资源，不是 4 个：息屏画面由两层全屏图叠加而成，
`photo5..8`（ImageView）和 `lunar_calendar_view_top_bg_*`（容器背景）都会显示，
充电时还会切到 `_charging` 变体。漏改会露出原厂底图。

---

## 安装

### 1. 工具链

```bash
bash tools/fetch_toolchain.sh
```

### 2. 密钥

App 需要 AOSP platform 密钥才能获得系统权限并以 `android.uid.system` 身份运行。
**本仓库不含任何私钥**，获取方式见 `docs/SIGNING.md`。

### 3. 构建

```bash
./build.sh /path/to/platform.p12
```

### 4. 装到设备

```bash
adb install -r build/calendar-lock.apk
adb shell am start -n com.duokan.calendar/.StatusActivity
```

打开 App，设置更新时刻，点「立即重启」即可看到效果。

---

## 使用

### 日历 / 照片

设置页可切换息屏内容：

- **日历** —— 农历日期，默认
- **照片** —— 自定义图片

照片放在 `/sdcard/MireaderWallpaper/`，支持 `.png` / `.jpg` / `.jpeg`，
按文件名排序。选哪张就固定显示哪张，不轮播。

照片会在设备端自动完成方向校正、居中裁切和 16 级灰阶量化。

### 设置页两个按钮

| | 生成预览 | 立即重启 |
|---|---|---|
| 显示预览图 | ✓ | ✓ |
| 改写系统资源 | ✗ | ✓ |
| 重启设备 | ✗ | ✓ |
| **息屏画面生效** | **✗** | ✓ |

「生成预览」只出图给你看，什么都不改。
「立即重启」才是让新画面真正显示出来的操作。

### 每日更新

App 自己排精确闹钟，到点自动更新并重启，不用管。

设置页可改时刻，跨重启保留。

### 关于「免重启模式」

设置页有个「启用模式」选项，目前只有「重启模式」可用。
「免重启模式」是研究中的方案，**尚未实现**，选它不会排闹钟也不会更新。

详见 `docs/ROUTE-DECISION.md`。

---

## 回退

```bash
bash tools/rollback.sh check    # 看当前状态
bash tools/rollback.sh apk      # 回退 App
bash tools/rollback.sh state    # 清空 App 设置
```

`rollback.sh full` 会刷回原版 `services.vdex`，**同时移除灰度补丁**，
需显式确认。详见 `docs/DEPLOY.md`。

---

## 文档

| 文档 | 内容 |
|---|---|
| `docs/ARCHITECTURE.md` | 原理、源码结构、设置页设计 |
| `docs/DEPLOY.md` | 部署、回退、灰度补丁 |
| `docs/SIGNING.md` | 密钥获取 |
| `docs/SUSPEND-MECHANISM.md` | 系统息屏取图机制 |
| `docs/KNOWN-ISSUES.md` | 已知问题 |

---

## 已知问题

**照片模式下，浅色壁纸左上角的白色日期看不见。**

系统日期文字颜色固定为白色，App 改不了；
若壁纸左上角偏亮，白字就看不见。三张原厂样张里两张受影响。

要修得改系统日期绘制层并重刷系统资源，成本高，当前不修。

---

## 适用范围

已验证：**小米多看 Pro**（`virgo-perf1`，Android 8.1，1404×1872 16 级灰）。

其他型号的息屏资源路径、分辨率、灰阶都不同，需要重新适配。

---

## 注意

- **不含任何私钥**，AOSP platform / device 测试密钥需自行从 AOSP 源码编译获取。
- 改写 `/system/framework/framework-res.apk` 会让设备**失去 OTA 升级能力**
  （recovery 会校验分区签名）。请先备份原厂 framework-res。
- 需要 root / recovery 权限，请自行评估变砖风险。

---

## License

MIT，见 `LICENSE`。第三方组件版权见 `NOTICE`。
