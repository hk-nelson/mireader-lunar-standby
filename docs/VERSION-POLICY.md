# 版本策略与分支约定（正式版 v1.0.0）

> 生效日期：2026-12-29
> 适用范围：本仓库全部后续工作

## 一句话

**正式版冻结在 v1.0.0，路线丙在独立分支研究，两者互不干扰。**

---

## 分支与 tag 的角色

| 名称 | 角色 | 允许的改动 |
|---|---|---|
| `main` | 正式版主线，始终保持可发布状态 | 正式版功能修复、新功能 |
| `release/v1.0.0` | 正式版冻结分支，指向 v1.0.0 | **冻结，不动** |
| `route-c/lsposed-hook` | 路线丙测试版 | 路线丙的全部实验 |
| tag `v1.0.0` | 不可变锚点 | **永不移动** |

## 两条铁律

### 1. 路线丙不得污染正式版

路线丙的一切改动（Magisk、LSPosed 模块、hook 代码、实验配置）**只允许出现在
`route-c/lsposed-hook` 分支**。

- 不在 `main` 上提交任何路线丙代码
- 不把路线丙的实验开关混进正式版的 `StateStore` 默认行为
- 路线丙需要的配置用**独立键名前缀**（如 `routec_*`），与正式版键完全隔离
- 路线丙的图片目录与正式版不同（见下表）

### 2. 随时可回退

正式版每一版都要有：tag + 分层回退脚本 + 本机备份。缺一不可。

---

## 分层回退

工具：`tools/rollback.sh`

```bash
./tools/rollback.sh check   # 看当前状态，什么都不动（含灰度补丁是否在）
./tools/rollback.sh apk     # 只换回 App（保留 vdex 灰度补丁）    ← 日常用这个
./tools/rollback.sh state   # 清空 App 状态，开关回默认
./tools/rollback.sh full    # 完整回退（App + vdex 原版）          ← 需手输 yes 确认
./tools/rollback.sh patch   # 重刷灰度补丁（full 之后的反向操作）
```

**从轻到重逐级加重，优先用轻的。**

> ⚠️ **`full` 会抹掉 `services.vdex` 灰度补丁**
> （那个让 4 张息屏壁纸全走灰色分支的单字节补丁）。
> 抹掉之后，息屏日期文字会重新出现「灰、灰、灰、白」的周期亮暗。
>
> `full` 执行前脚本会列出完整影响清单并要求手输 `yes`。
> **只有在确认灰度补丁本身是问题源头时才用 `full`。**
> 用了 `full` 之后，用 `patch` 刷回来（补丁 OTA 已在备份里，无需重新制作）。

### 灰度补丁的三层确认（2026-12-29 核实）

```text
① 设备端   services.vdex md5 = 8a472d51214c21ba73aaf37f83fc55b2
② 本机备份 backups/2026-12-29-pre-vdex-patch/ 下 5 件齐全
           （原版 vdex / odex / art + 补丁 OTA + 回滚 OTA）
③ 可重现   从原版 vdex 跑 tools/patch_suspend_text_color.py + build_ota_vdex.py
           → md5 8a472d51…、OTA 字节大小 9305094，与实机刷入件【完全一致】
```

第 ③ 条最关键：**不依赖任何备份，也能 1:1 重造出设备上那个补丁件。**

### 回退材料清单（本机）

| 材料 | 路径 |
|---|---|
| v1.0.0 APK | `~/.hermes/mireader/backups/2026-12-29-v1.0.0-baseline/calendar-lock-v1.0.0.apk` |
| 原始 services.vdex | `~/.hermes/mireader/backups/2026-12-29-pre-vdex-patch/services.vdex` |
| 原始 services.odex / .art | `~/.hermes/mireader/backups/2026-12-29-pre-vdex-patch/` |
| vdex 回退 OTA | `~/.hermes/mireader/backups/2026-12-29-pre-vdex-patch/ota_rollback_vdex.zip` |
| vdex 补丁 OTA | `~/.hermes/mireader/backups/2026-12-29-pre-vdex-patch/ota_patch_vdex.zip` |
| 原始 boot / recovery | `~/.hermes/mireader/stock/`（约 32MiB 各一份） |

---

## 正式版与测试版的隔离

| 维度 | 正式版 v1.0.0 | 测试版（路线丙） |
|---|---|---|
| 分支 | `main` / `release/v1.0.0` | `route-c/lsposed-hook` |
| 生效方式 | 重启 | 免重启（运行时 hook） |
| 图片来源 | `/sdcard/MireaderWallpaper/`（用户导入） | `/data/system/epd-wallpaper/images/`（hook 读） |
| 配置键 | `wallpaper_type`、`photo_index` | `routec_*` 前缀 |
| 依赖 | 无（纯 App + recovery） | Root + Magisk + LSPosed |
| 失败影响 | — | 禁用 LSPosed 模块即完全回到正式版 |
| 回退 | `rollback.sh apk` | 禁用模块 + 恢复原 boot |

**关键：路线丙失败或变砖，正式版必须完全不受影响。**
所以路线丙的 hook 是在 `LunarCalendarView` 构造器里换 Bitmap，
不碰 `services.vdex`、不碰 `framework-res`、不碰正式版的任何资源。

---

## 正式版功能：息屏壁纸种类开关（v1.0.0 新增）

### 用法

1. 把图片放到 `/sdcard/MireaderWallpaper/`（外置存储根目录下的 `MireaderWallpaper` 文件夹）
2. 打开 App → 「息屏壁纸种类」→ 切到「照片」
3. 「照片选择」按钮点一下换下一张
4. **下次重启生效**（手动重启或闹钟定时重启都算）

### 生效机制

开关只写状态，**不立即生效**。真正读取发生在「生成壁纸」那一刻：

```text
手动重启   → StatusActivity → CalendarUpdater.run(SRC_MANUAL, force=true)
             → RecoveryUpdater.runFull → prepareOnly → WallpaperSource.build ← 读开关
闹钟定时   → UpdateReceiver → CalendarUpdater.run(SRC_SCHEDULED)
             → RecoveryUpdater.runFull → prepareOnly → WallpaperSource.build ← 读开关
```

两条路径汇聚到同一个 `prepareOnly`，所以只改一处就够，
不会出现「手动生效、定时不生效」的漏改。

### 兼容性

- 默认值是 `calendar`（日历），**升级到 v1.0.0 不改变任何现有显示效果**
- 照片模式下若目录为空或图片读不出来，**自动回落到日历壁纸**，不会白屏
- 照片索引越界（照片被删）自动取第一张，不会崩

### 校验

```bash
python3 tools/verify_wallpaper_switch.py
```

静态链路校验 15 项。当前结果：**15 / 15 通过**。

> ⚠️ 这是**静态**验证，不等于实机显示验证。
> 实机仍需：装 APK → 分别走手动重启、闹钟定时各验证一次。

---

## 版本号规则

`versionName` 用语义化版本 `主.次.修`：

| 位 | 何时加 |
|---|---|
| 主 | 架构级变更（如正式版 → 测试版路线切换） |
| 次 | 新功能（如 v1.0.0 的壁纸种类开关） |
| 修 | 修复 |

`versionCode` 用 `主*10000 + 次*100 + 修`，保证递增：

- v1.0.0 → `10000`
- v1.0.1 → `10100`（约定：次位 × 100）
- v1.1.0 → `11000`

---

## 已取消的路线（不要重启）

| 路线 | 状态 | 原因 |
|---|---|---|
| App 悬浮层免重启 | 废弃 | 被路线丙替代（悬浮层路线已否决） |
| 固件升级 | 取消 | 老大 2026-12-29 决定；型号不匹配，且升级会覆盖既有成果 |
