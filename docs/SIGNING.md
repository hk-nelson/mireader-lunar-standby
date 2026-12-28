# 签名密钥准备

本项目**不包含任何私钥文件**。你需要自己准备两把 AOSP 测试密钥。

---

## 需要哪两把

| 用途 | 密钥 | 说明 |
|---|---|---|
| 签 App（`calendar-lock.apk`） | **platform** key | App 要以 `android.uid.system`（uid 1000）运行，需要 `INSTALL_PACKAGES` / `REBOOT` 权限 |
| 签 OTA 包（`ota_update.zip`） | **device** key | recovery 校验 OTA 用的 |

两把都是 **AOSP 公开测试密钥**，任何人都能从 AOSP 源码树拿到。

---

## 从 AOSP 源码获取

```bash
git clone --depth 1 https://android.googlesource.com/platform/build
cd build/target/product/security/

# device 密钥对
ls device.pem device-key.pem
# platform 密钥对
ls platform.pem platform-key.pem
```

这些就是 AOSP 公开的测试密钥。

---

## 打包成 PKCS12（apksigner 要用）

```bash
# platform
openssl pkcs12 -export \
  -in platform.pem -inkey platform-key.pem \
  -name platform -out platform.p12 \
  -passout pass:android

# device（OTA 用，openssl 直接用 PEM 也行）
openssl pkcs12 -export \
  -in device.pem -inkey device-key.pem \
  -name device -out device.p12 \
  -passout pass:android
```

然后填环境变量：

```bash
export MIREADER_DEVICE_CERT=/path/to/device.pem
export MIREADER_DEVICE_KEY=/path/to/device-key.pem
```

---

## 检查指纹

```bash
openssl x509 -in platform.pem -noout -fingerprint -sha256
openssl x509 -in device.pem  -noout -fingerprint -sha256
```

AOSP 的 `platform` 证书 subject 是：

```text
/C=US/ST=California/L=Mountain View/O=Android/OU=Android/CN=Android
```

有效期到 2035 年。

---

## ⚠️ 为什么设备上必须用 platform key 签

App 需要：

```text
android:sharedUserId="android.uid.system"    → uid 1000
INSTALL_PACKAGES                              → 装 OTA
REBOOT                                        → 进 recovery
```

而系统框架（`/system/framework/framework-res.apk`）也是 platform key 签的。
**签名不一致，系统不会认这个 App。**

---

## ⚠️ 关于「公开密钥」的风险提醒

AOSP 的 platform / device 测试密钥是**公开的**，意味着：

```text
任何人都能用它签一个 App 冒充系统应用
```

所以：

1. **量产设备绝对不用这套** —— 必须换成厂商自己的私有密钥
2. 本方案只适用于**个人设备折腾**
3. 别把这套 App 装到别人的设备上

---

## 环境变量汇总

```bash
# 构建脚本用
MIREADER_PLATFORM_KEY=/path/to/platform.p12
MIREADER_KEY_PASS=android
MIREADER_KEY_ALIAS=platform

# OTA 脚本用
MIREADER_UPDATE_BINARY=/path/to/update-binary
MIREADER_DEVICE_CERT=/path/to/device.pem
MIREADER_DEVICE_KEY=/path/to/device-key.pem
```

`update-binary` 从设备 recovery 里拿：

```bash
adb pull /system/bin/update-binary ./update-binary
```

或从 AOSP 源码：

```text
build/tools/releasetools/update-binary
```

---

## 别把密钥提交进 git

`.gitignore` 已经包含：

```gitignore
*.p12
*.pem
*.key
toolchain/
build/
```

如果你 fork 之后在项目目录里放了密钥，确认 `git status` 是干净的。

---

## 附：替换 `services.vdex` 用的 OTA 包（`tools/build_ota_vdex.py`）

修息屏日期文字「灰灰灰白」问题需要打一个 recovery 可装的 OTA 包。
它与 App 自带的 `ota_update.zip` 是**两套东西**，签名材料也不同。

| 文件 | 用途 | 从哪来 |
|---|---|---|
| `deps/dump-kernel-reference.zip` | 提供 `update-binary`（recovery 侧执行器） | 第三方 recovery 打包工具的参考包 |
| `deps/device-ota.pem` | 设备 OTA 证书 | `docs/SIGNING.md` 里的 device 证书 |
| `deps/public-aosp-testkey.pem` | AOSP 公开测试密钥（签 OTA） | AOSP 公开 testkey |

**这三项都不入库**（`.gitignore` 已排除 `*.pem` / `*.p12` 等）。
放在 `$MIREADER_HOME/deps/` 下即可，脚本会自动探测：

```bash
export MIREADER_HOME=~/.hermes/mireader
python3 tools/build_ota_vdex.py services.patched.vdex ota_patch_vdex.zip
```

产物与 App 侧的 `ota_update.zip` 一样，交给 `tools/recovery_run.sh` 刷入。
