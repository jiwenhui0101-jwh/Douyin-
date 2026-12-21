# 爱播真实在线人数 · 离线授权工程

本仓库针对已上传的 **DouyinAudienceCounter 0.5.1** APK 构建离线一机一码授权版本，并单独构建安卓手机授权注册机。

## 最新构建结果

GitHub Actions 第 15 次构建已成功（2026-12-21）。

- 客户端：`DouyinAudienceCounter-0.5.1-offline-licensed.apk`
- 注册机：`AiboLicenseRegistrar.apk`
- 客户端版本：versionCode `10`，versionName `0.5.1-offline-license`
- 原始 APK SHA-256 已核验通过。
- 客户端授权 DEX 注入为根目录 `classes4.dex`。
- APK 签名校验通过，签名方案 v2、v3 均通过。
- 构建产物保存在 Actions Artifacts：`Aibo-0.5.1-Offline-License-APKs` 与 `Aibo-License-Registrar`。

## 授权流程

1. 客户打开授权版 APK，复制 40 位设备机器码。
2. 客户把机器码发给软件提供者。
3. 软件提供者在自己的安卓手机打开“爱播授权注册机”，输入机器码、授权天数和私钥解密密码。
4. 注册机生成 `AC1.` 开头的签名授权串。
5. 客户粘贴授权串，客户端验签并检查产品、包名、设备码、签发时间和到期时间；通过后进入原有 0.5.1 主界面。

`0` 天代表永久授权，`1–36500` 天代表按天授权。每份授权绑定一个设备码。客户 APK 仅内置 RSA 公钥；私钥经 PBKDF2-HMAC-SHA256 派生密钥和 AES-256-GCM 加密后保存在注册机 APK 资产中，解密密码不写入仓库。

## 签名状态：当前为预览签名

本次客户 APK 的构建说明为 `temporary-preview-key`，只适合安装测试，不是最终商用签名。由于没有在 GitHub Actions 中配置长期 keystore Secrets，每次预览构建可能使用不同签名密钥，不能保证后续版本覆盖安装；使用预览版取得的机器码也不应作为正式客户授权依据。

正式商用前，请使用单独交付的 Aibo Release Signing Kit，在仓库 Settings → Secrets and variables → Actions 配置：

- `ANDROID_KEYSTORE_BASE64`
- `ANDROID_KEYSTORE_PASSWORD`
- `ANDROID_KEY_ALIAS`（值为 `aibo-release`）
- `ANDROID_KEY_PASSWORD`

此后所有客户版必须使用同一把长期 keystore。妥善备份 JKS 和密码，绝不能将它们提交到仓库。正式签名版首次安装前仍需卸载原始签名 APK 或预览签名 APK；长期签名密钥固定后，未来更新才能保持相同签名。

## 安全边界

这不是把整个 APK 文件加密成 Android 无法读取的密文。当前采用的是：对新增授权模块进行 R8 混淆、签名授权串、设备绑定、Manifest 启动门禁、禁止备份，以及注册机私钥 AES-GCM 加密。**原始 0.5.1 的既有 DEX 没有对应完整源码，因此没有被全工程 R8 混淆**；仍可能被反编译或被 Root、Hook、补丁绕过。不存在能保证 AI 或人工绝对无法破解的 APK 加密。

纯离线永久授权无法远程吊销；系统时间回拨、Root、运行时 Hook 或修改 APK 仍可能绕过客户端校验。请单独保管注册机解密密码，不要把它与注册机一起交给客户。

## 原始 APK 输入

仓库输入文件：

`input/DouyinAudienceCounter-0.5.1-Aibo.apk`

SHA-256：

`825a1e3dbe7cb35d61dc2c6fcf0bb4996a39a8f3e75f7c4ad9d53fccf7a9dc8b`

