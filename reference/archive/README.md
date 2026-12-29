# 存档说明（reference/archive/）

> 建立日期：2026-12-29
> 用途：保存早期研究阶段的原始证据，供日后回看与交叉验证。
> 来源：`~/.hermes/mireader/work/calendar-lock/reference/`（旧工作目录，已于 2026-12-29 清理）
> 完整原件（含二进制）保留在本机：`~/.hermes/mireader/backups/2026-12-29-workdir-cleanup/`

---

## 各目录是什么

| 目录 | 内容 | 数量 |
|---|---|---|
| `images/` | 早期各版渲染输出（Python/Java 双实现、不同日期） | 22 |
| `layout_history/` | 版面从 v2 到 v7 的演进截图（18 张） | 18 |
| `analysis_crops/` | 像素级分析用的裁剪对比图 | 18 |
| `logs/` | `framework-res` 资源表全量 dump（11MB 文本） | 1 |
| `scripts/` | 早期渲染器与构建脚本 | 3 |
| `excluded-rro-overlay/` | **已排除路线**的实物证据（见下） | 4 |

另有三份文档：

- `README.md` —— 早期存档说明
- `MANIFEST.md5` —— 早期文件清单
- `RESEARCH_NOREBOOT.md` —— 免重启路线早期研究记录

---

## `excluded-rro-overlay/` 是什么

**动态 RRO overlay 路线已被实测排除。** 这份目录保留着那次实验的实际产物，
作为「这条路确实走过、确实不work」的证据。

```text
res/drawable-sw748dp-hdpi-v13/photo5..8.png   ← overlay 用的 4 张日历图
AndroidManifest.xml                           ← overlay 的清单
```

排除理由（见 `docs/PITFALLS.md`）：

```text
resource 0x01080000 drawable/alert_dark_frame PUBLIC
resource 0x01080614 drawable/photo5                  ← 非 PUBLIC

Android 8.1 的 RRO 只能覆盖 PUBLIC 资源 → photo5..8 覆盖不了
overlay 装得上、enable 得了、idmap 也重建了，但 system_server 根本不用它。
```

> ⚠️ **曾经的误判**：手动 `AssetManager.addOverlayPath()` 读到了正确的图，
> 以为 overlay 生效了。那只是手动加载 APK 内容，不代表 system_server 会用。
> **判据：必须看真实息屏帧，不能看 `Resources.getSystem()`。**

---

## 已剔除的内容

以下二进制**没有**放进公开仓库（体积大、且对读者无直接价值），完整原件在本机备份：

```text
apk/calendar-lock_production.apk        早期生产 APK（已被 v1.0.0 取代）
apk/calendar-lock_production_v8.apk     v8 版生产 APK（已被 v1.0.0 取代）
apk/mireader_template.apk               模板 APK
apk/saver_overlay_original.apk          厂商原厂 saver overlay（对照用）
apk/sysexec_helper.apk                  厂商 sysexec 工具（已弃用依赖）
apk/ota_update.zip                      旧 OTA（发布仓 app/assets/ 有新版）
excluded-rro-overlay/out/               overlay 编译中间物
excluded-rro-overlay/build/             overlay 编译中间物
```

需要时从本机备份取：
`~/.hermes/mireader/backups/2026-12-29-workdir-cleanup/calendar-lock-full/reference/apk/`

---

## 脱敏说明

搬入时已处理：

- `render_pro.py` 里的硬编码 `sys.path` → 改为 `site.getusersitepackages()`
- `RESEARCH_NOREBOOT.md` 里的本机绝对路径 → 改为 `<项目工作目录>` / `<脚本目录>`

整个公开仓库零本机路径、零设备序列号、零私钥。
