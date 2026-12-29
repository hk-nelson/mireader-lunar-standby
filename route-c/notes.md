# 路线丙实测记录

> 记录格式：每条 = 时间 / 做了什么 / 观察到什么 / 结论
> 只写**实际观察到的**。推断要标「推断」，未验证要标「未验证」。

---

## 2026-12-29 — 立项

**做了什么**

- 静态分析本机 framework VDEX，提取 `LunarCalendarView` 全部方法签名
- 用自建 DEX parser（`lunar_sig3.py`）确认四个 `<init>` 重载：
  ```
  <init>(Context)
  <init>(Context, boolean)
  <init>(Context, boolean, int)
  <init>(Context, boolean, int, boolean)
  ```
- 与 `Rin010/epd-wallpaper-hook` 的 hook 签名比对 → 完全一致

**结论**

hook 签名可行。Rin010 的模块按 `(Context, boolean, int, boolean)` hook，
本机存在同签名构造器。

**未验证**

`showSuspendLogo()` 实际实例化的是哪个重载 —— 静态分析定不了。
这是阶段 0 的唯一硬缺口。

**踩坑**

- `dexdump` 对 VDEX 内 quickened DEX 无输出（header checksum 不匹配）
- `baksmali.jar` 无 Main-Class，不能 `java -jar` 直接跑
- 自建 parser 的坑：DEX header 的 magic 占 8 字节 = 2 个 word；
  `method_id_item` 的 proto_idx 在 `off+2`（u2）；
  proto 的 `return_type_idx` 是**类型索引**不是字符串索引；
  `type_list.size` 是固定 u4 不是 ULEB128
  → 最终靠自建 parser 完成核验，结论有效

---

## 2026-12-29 — 路线确认：主线定为路线丙

**老大确认**

```text
主线        路线丙（LSPosed hook 系统原生 LunarCalendarView）
正式版      重启链（改 framework-res + recovery）不变，作为兜底
作废        免重启悬浮层路线（App 自建 type=2010 Surface）
```

**顺带修正一个技术误解**

老大问「系统自带熄屏图不是不重启实现的吗」—— 是的，原话是错的。
原厂 `showSuspendLogo()` **每次熄屏都 new LunarCalendarView**，
是运行时 View，不是静态 PNG，所以原厂换图根本不碰 framework-res。

我之前把两条链混为一谈了：

```text
重启链（正式版默认）：换图必须改系统分区 + 重启
免重启链：理论上换 Bitmap 即可，不碰系统分区
```

**免重启悬浮层作废的机理**（老大真机试用确认）：

```text
App 悬浮层 Surface  ─┐
                      ├─ 两张平行 Surface，谁在上谁可见
系统 SuspendLogo 窗口 ─┘
```

两条链互不参与对方的合成与 e-ink 提交流程 → 显示不等价，
且叠加层随熄屏次数增加会彻底消失。

**路线丙的核心价值**：不另建显示链，而是接管系统自己那条链。

**代码处置**：免重启相关 5 个文件已加「已作废 / 冻结」标记，
代码保留不删（删要动 20+ 处引用，风险 > 留着不用的风险），
路线丙跑通后一次性清理。

详见 `docs/ROUTE-DECISION-2026-12-29.md`（在 main 分支）。

---

## 待补

- [ ] 阶段 0：确认实际构造重载 ← **卡在这里，需设备**
- [ ] 阶段 1：Magisk Root
- [ ] 阶段 2：LSPosed hook
- [ ] 阶段 3：PNG 写入 + 完整循环验证

### 阶段 0 备注（可与正式版实测并行，风险为零）

阶段 0 只需「观察」`showSuspendLogo()` 实际实例化哪个重载：

```text
方式 A  hook 构造器时打 log，一次实验定论
方式 B  logcat 观察
```

**不涉及 Root、不涉及刷机、不破坏设备。**
可安排在正式版实测（preflight → s1~s8）之后一并做。

★ 阶段 1 之前必须先确认：
  - `adb reboot recovery` 在这台机上可用（报告记录「无音量键」）
  - 原始 boot 可回刷
  - bootloader 未锁、无 AVB、无 dm-verity（已确认）

