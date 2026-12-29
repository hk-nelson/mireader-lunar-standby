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

## 待补

- [ ] 阶段 0：确认实际构造重载
- [ ] 阶段 1：Magisk Root
- [ ] 阶段 2：LSPosed hook
- [ ] 阶段 3：PNG 写入 + 完整循环验证
