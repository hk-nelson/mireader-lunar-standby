# 路线决策：主线定为路线丙，免重启悬浮层路线作废

> 决策日期：2026-12-29
> 决策人：老大
> 状态：**已生效**

---

## 一、决策内容

```text
主路线        路线丙（LSPosed hook 系统 LunarCalendarView）
正式版        重启链（改 framework-res + recovery）保持不变，作为兜底
作废路线      免重启悬浮层路线（App 自建 type=2010 Surface）
```

**一句话**：不再自己造显示链，去接管系统自己那条链。

---

## 二、为什么作废免重启悬浮层

### 2.1 失败机理（老大真机试用确认）

```text
App 悬浮层 Surface  ─┐
                      ├─ 两张平行 Surface，谁在上谁可见
系统 SuspendLogo 窗口 ─┘
```

两条链互不相干。App 悬浮层不参与系统 `SuspendLogo` 的合成与 e-ink 提交流程，
所以「显示不等价」，且叠加层随熄屏次数增加会**彻底没了**。

### 2.2 更深层的问题：它是一条「假链」

原厂的息屏图**不是静态 PNG，每次熄屏现画**：

```text
PowerManagerService.showSuspendLogo()
  → showCustomWallPaper() 恒 false（厂商留的洞）
  → setCalendarView(index, mode)
  → new LunarCalendarView(ctx, blackText, resId, charging)
  → WindowManager.LayoutParams(type = 2006, title = "SuspendLogo")
```

免重启悬浮层是**在系统链之外另画一张**，行为永远不可能和系统一致。

路线丙则是**在系统链之内接管**，行为与系统完全等价。

### 2.3 附带解决的问题

路线丙走原生合成链后，「灰灰灰白」的周期问题自然消失 ——
不再有两条 Surface 抢合成，文字颜色由系统自己那条路径决定。

---

## 三、免重启悬浮层代码的处置

### 3.1 现状：**保留在正式版，不删**

理由：

```text
① 免重启链从未转正（StateStore.displayMode 默认 reboot）
② 删了要动 20+ 处引用，重启链的 AlarmManager 排程也共用其中一部分
③ 它是路线丙万一失败时的备用思考路径
④ 删代码的风险 >> 留着不用代码的风险
```

**但语义上标记为「作废/冻结」**，不再是可用选项。

### 3.2 处置清单

| 项 | 处置 | 说明 |
|---|---|---|
| `StandbyCalendarService.java` | 冻结 | 保留代码，不再演进 |
| `NorebootUpdater.java` | 冻结 | 保留代码，不再演进 |
| `NorebootReceiver.java` | 冻结 | 保留代码，不再演进 |
| `StandbyWindow.java` / `LunarStandbyView.java` | 冻结 | 悬浮层实现，冻结 |
| `StateStore.MODE_NOREBOOT` | 保留但**默认不选** | 默认仍是 `reboot` |
| UI「免重启/重启」切换 | **保留在正式版** | 免重启链尚未转正前，先不下掉 UI |
| 路线丙 | **唯一主路线** | 独立分支 `route-c/lsposed-hook` |

### 3.3 什么时候再动这些代码

```text
路线丙实测跑通（阶段 3 完成）
  → 免重启悬浮层代码正式删除（一次性清理，避免长期双链混淆）
  → UI 的「免重启/重启」切换也一并移除
```

**在那之前不动** —— 保持正式版稳定优先。

---

## 四、路线丙当前状态

### 4.1 已完成

```text
✅ hook 签名确认：android.widget.LunarCalendarView 存在
   <init>(Context, boolean, int, boolean) —— 与公开先例完全匹配
✅ showSuspendLogo() 确认真的调用 setCalendarView()，不是死代码
✅ showCustomWallPaper() 本机恒 false，framework 内无活动调用者
✅ 固件升级方向已取消
```

### 4.2 卡在哪

**阶段 0：确认 `showSuspendLogo()` 实际实例化的是哪个 `<init>` 重载。**

```text
静态分析定不了 —— 四个重载签名都存在
需要实机：hook 后看 logcat，或用 Frida/xposed 打点
```

### 4.3 阶段划分

```text
阶段 0  确认实际构造重载          ← 卡在这里，需设备
阶段 1  Magisk Root（patch 自己 boot）
阶段 2  LSPosed hook
阶段 3  PNG 写入 + 完整循环验证
```

### 4.4 关键风险

```text
★ 设备 bootloader 未锁、无 AVB、无 dm-verity → Root 可行性高
★ 但必须先验证 `adb reboot recovery` 可用 —— 报告记录：
  这台机器「无音量键」，recovery 入口必须实测确认
★ Root 前必须确保原始 boot 可回刷
★ 一旦变砖，本项目所有成果归零
```

---

## 五、正式版不受影响

本次决策**不改动正式版的任何行为**：

```text
正式版 main / release/v1.0.0 / tag v1.0.0   全部保持
灰度补丁（services.vdex 单字节改色）          保留
全部回退资产                                保留
重启链（方案 A）                             保留，作为路线丙失败时的兜底
```

路线丙在**独立分支** `route-c/lsposed-hook` 上推进，不碰 main。

---

## 六、晚上插机后的优先级调整

原计划（先测正式版）不变，但**插机后可以顺带推进阶段 0**：

```text
1. 正式版实测（preflight → s1~s8）      优先级不变
2. 路线丙阶段 0：确认构造重载            可在正式版实测后做
```

阶段 0 只需要：

```text
adb shell + logcat 观察 showSuspendLogo 的实例化行为
或直接在 hook 构造器时打 log，一次实验定论
```

**注意**：阶段 0 只是「观察」，不涉及 Root、不涉及刷机、
不破坏设备 —— 风险为零，可以和正式版实测一起做。

---

## 七、相关文件

```text
docs/route-c/ROUTE-C-LSPOSED-HOOK.md   路线丙可行性报告与落地方案
docs/VERSION-POLICY.md                 分支/tag/回退策略
route-c/README.md（route-c 分支）      实验区
route-c/notes.md（route-c 分支）        实测记录
archive/2026-12-26-noreboot-research/  免重启路线研究存档（已冻结）
```
