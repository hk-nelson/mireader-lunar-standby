# 照片壁纸测试样本

## 这三张是什么

从**小米多看 Pro 原厂 framework-res** 里抽出来的息屏壁纸
（`res/drawable-sw748dp-hdpi-v13/`），无隐私问题，随仓库分发。

| 文件 | 来源 | 尺寸 | 模式 | 测什么 |
|---|---|---|---|---|
| `stock-01-panda-ink.png` | `photo2.png` | 1404×1872 | L | 竖构图 + 纯黑白灰（基准） |
| `stock-02-universe-color.png` | `photo7.png` | 1404×1872 | RGB | **带彩色** → 验证 App 是否正确转灰 |
| `stock-03-panda-landscape.png` | `photo6_land.png` | 1872×1404 | L | **横构图** → 验证 center-crop 不变形、不丢主体 |

## 为什么这样选

三个样本各覆盖一条不同的处理路径：

```text
竖构图 + 灰阶     → 尺寸刚好等于屏幕，不缩放不裁切，验证基线路径
竖构图 + 彩色     → 量化环节必须把 RGB 转成纯灰（e-ink 只有 16 级灰）
横构图            → 要缩放并居中裁切，验证主体不被裁掉一半
```

第三张特意选了 `photo6_land` 而不是 `photo3_land` ——
`photo3_land` 的熊猫在画面最右侧，居中裁切会被切掉半个身子，
容易让人误以为是 bug。`photo6_land` 主体居中，裁切合理。

## 怎么用

### 实测时（自动）

```bash
bash tools/run_acceptance.sh s6
```

脚本会自动推送到 `/sdcard/MireaderWallpaper/`。

### 手动

```bash
adb shell mkdir -p /sdcard/MireaderWallpaper
adb push assets/sample-photos/*.png /sdcard/MireaderWallpaper/
```

### 本地预演（不插机）

用 Python 复刻 Java 侧的处理链，先在电脑上验一遍：

```bash
python3 tools/preview_photo_pipeline.py assets/sample-photos/*.png --outdir /tmp/pp
```

输出会给出每张的处理细节（旋转→缩放→裁切→量化）和判定。

## 已验证结果（本地预演，2026-12-29）

```text
stock-01-panda-ink.png        1404×1872  16 级  误差 0.0  ✅
stock-02-universe-color.png   1404×1872  16 级  误差 0.0  ✅  彩色已转灰
stock-03-panda-landscape.png  1404×1872  16 级  误差 0.0  ✅  2496×1872 居中裁切
```

彩色那张的程序化证据：

```text
原图蓝红通道最大差 = 133   ← 确实有彩色
输出模式 = L（纯灰度）      ← 处理后无彩色残留
```

## EXIF 方向测试的缺口

**这三个样本都没有 EXIF 方向信息**（原厂 PNG 本来就没有）。

2026-12-29 修的 EXIF 方向 BUG（补齐 `TRANSPOSE`/`TRANSVERSE`/`FLIP_*`）
**静态检查覆盖了，但没有真实样本走过这条路**。

要完整验证，需要手动推一张**带 EXIF 方向标记的竖拍照片**：

```bash
# 任何带 EXIF 的手机竖拍照片都行
adb push <你的照片.jpg> /sdcard/MireaderWallpaper/
```

或者本地造一张（`tools/make_exif_sample.py`）：

```bash
python3 tools/make_exif_sample.py <输入图> <输出图> <orientation 1-8>
```

> 注意：造样本时**像素和 EXIF 标记要配套**。
> 只改 EXIF 标记不改像素，造出来的是「本来正立的图被强行转90°」，
> 那是错的样本 —— 应用 EXIF 处理后仍然会侧躺。
> 正确做法：像素真的横躺 + EXIF 标记为 6（表示"需顺时针90°才正立"）。

## 放在仓库里的理由

```text
✓ clone 下来就有素材，不依赖本机任何个人文件
✓ 无隐私风险（原厂壁纸）
✓ 尺寸/格式固定，能当回归基准
✓ 三个样本对应三条不同的处理路径
```
