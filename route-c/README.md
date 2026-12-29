# 路线丙（LSPosed / system_server hook）测试版

> **定位：测试版。** 与正式版 v1.0.0 完全隔离。
> 正式版分支：`main` / `release/v1.0.0`，tag `v1.0.0`。
> 隔离规则见 [`../../docs/VERSION-POLICY.md`](../../docs/VERSION-POLICY.md)。

---

## 这个目录是什么

路线丙的**实验区**。所有 Magisk / LSPosed / hook 相关的东西都在这里，
正式版目录（`app/`）一行都不动。

```text
route-c/
  src/main/java/com/mireader/routec/   ← LSPosed 模块源码
  notes.md                              ← 实测记录
  README.md                             ← 本文件
```

---

## 目标

不新建显示链，而是**接管系统自己那条链**：

```text
showSuspendLogo()
  → new LunarCalendarView(context, boolean, int, boolean)
  → setImageResource(resId)          ← 静态资源，photo5..8
  → 系统 SuspendLogo 图层 → e-ink 提交
```

hook 住构造函数，把 `setImageResource` 换成 `setImageBitmap`，
从 `/data/system/epd-wallpaper/images/` 读运行时 PNG。

好处：走的是**原生合成链**，e-ink 刷新行为与系统完全一致。

---

## 设备约束（已核实）

| 项 | 值 |
|---|---|
| 设备 | MiDuoKanReaderPro / `virgo-perf1` |
| 固件 | `OPM1.171019.026.20220615-182206` |
| Android | 8.1 / API 27 |
| 屏幕 | 1404×1872，16 级灰 |
| bootloader | 未锁，无 AVB，无 dm-verity |
| 恢复入口 | **无音量键**，`adb reboot recovery` 必须先验证可用 |

## hook 签名（本机 dex 解析确认）

```text
android.widget.LunarCalendarView:
  <init>(Context)
  <init>(Context, boolean)
  <init>(Context, boolean, int)
  <init>(Context, boolean, int, boolean)   ← 目标
```

## 图片目录

```text
/data/system/epd-wallpaper/images/*.png
属主 system:system，权限 0640，SELinux 标签需匹配
```

---

## 公开先例（同设备同固件）

| 项目 | 内容 |
|---|---|
| `Eason-Xi/MiBook` | Magisk 31.1 patch 自有 `boot.img`，recovery sideload，取得 Root |
| `Rin010/epd-wallpaper-hook` | LSPosed hook `system_server`，hook `LunarCalendarView` 构造器，`setImageBitmap` 替换 |

**同型号先例 ≠ 本机一定一次成功。** Root 有变砖风险。

---

## 阶段划分

| 阶段 | 内容 | 前提 |
|---|---|---|
| **0** | 确认 `showSuspendLogo()` 实际实例化的是哪个 `<init>` 重载 | 只需 ADB，**不需 Root** |
| **1** | Magisk patch boot → Root | 阶段 0 完成；原始 boot 已备份；recovery sideload 已验证 |
| **2** | 装 LSPosed，hook `system_server` | 阶段 1 完成 |
| **3** | 写入 PNG，完整唤醒→息屏循环验证 | 阶段 2 完成 |
| **4** | 每日刷新 + 与正式版灰度补丁的双保险 | 阶段 3 完成 |

### 阶段 0 是当前唯一硬缺口

静态分析定不了 —— 四个 `<init>` 重载都在，看代码调用的是哪个。
需要实机确认。

**这一阶段不需要 Root，也不动 boot，风险为零。**

---

## 回退

路线丙的任何一步出问题，回退路径：

```text
禁用 LSPosed 模块（重启）        ← 最轻，通常足够
恢复原 boot（Magisk uninstall）  ← 中等
正式版完全不受影响              ← 设计保证
```

正式版回退用 `../../tools/rollback.sh`。

**关键约束**：路线丙**不碰** `services.vdex`、**不碰** `framework-res`、
**不碰**正式版的任何资源或配置键（配置键用 `routec_` 前缀）。

---

## 固件升级路线：已取消

2026-12-29 决定。理由见
[`../../docs/route-c/ROUTE-C-LSPOSED-HOOK.md`](ROUTE-C-LSPOSED-HOOK.md) 第六节
（保留评估过程留档，日后有人重提可直接看到结论）。
