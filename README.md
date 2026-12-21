# 爱播真实在线人数 · 离线授权工程

本仓库为已上传的 **DouyinAudienceCounter 0.5.1** 客户端添加离线一机一码授权，并提供独立的安卓手机授权注册机。当前客户端构建版本为 **0.5.2**，包含外观自定义功能。

## 最新构建（2026-12-21）

- GitHub Actions Run #36：成功
- 客户端 APK：`DouyinAudienceCounter-0.5.2-offline-licensed.apk`
- 包名：`com.jiwenhui.audiencecounter`
- versionCode：`11`
- versionName：`0.5.2-offline-license-appearance`
- 新增授权与外观代码位于 `classes4.dex`
- 签名：APK Signature Scheme v2/v3 验证通过
- 构建产物：`Aibo-0.5.2-Appearance-Offline-License-APKs`

当前构建使用 `temporary-preview-key`，只供安装测试；正式商用前请配置长期签名 Secrets，并用固定 keystore 重建正式版。更换签名后，安装已有测试版的设备需先卸载再安装，之后才可使用相同签名持续覆盖更新。

[查看 Run #36 构建记录](https://github.com/jiwenhui0101-jwh/Douyin-/actions/runs/50723065352)

## 外观自定义（0.5.2）

用户可以在主界面底部打开“外观自定义”：

- **更换主界面背景**：从系统相册选择自己喜欢的主播图片；图片 URI 和设置保存在当前手机本地，不会上传服务器。
- **恢复默认背景**：重新加载 APK 内置的 `爱播.webp`。
- **主界面背景图透明度**：单独开关，开启后可调 30%–100%；关闭后固定为 100% 不透明。只影响背景图片，不影响按钮、文字或人数数据。
- **悬浮人数面板透明度**：另一项独立开关，开启后可调 35%–100%；关闭后固定为 100% 不透明。

以上设置会自动保存。选图或调整透明度后，返回主界面生效。

## 离线授权流程

1. 客户打开授权版 APK，复制 40 位设备机器码。
2. 客户把机器码发给软件提供者。
3. 软件提供者在自己的手机打开“爱播授权注册机”，输入机器码、授权天数和私钥解密密码。
4. 注册机生成 `AC1.` 开头的签名授权串。
5. 客户粘贴授权串，客户端验签并检查产品、包名、设备码、签发时间和到期时间；通过后进入原有客户端主界面。

`0` 天代表永久授权，`1–36500` 天代表按天授权。每份授权绑定一个设备码。客户 APK 仅内置 RSA 公钥；私钥经 PBKDF2-HMAC-SHA256 派生密钥和 AES-256-GCM 加密后保存在注册机 APK 资产中，解密密码不写入仓库。

## 项目组成

- 原始 APK：`input/DouyinAudienceCounter-0.5.1-Aibo.apk`
- 离线授权页与验签：`LicenseGate/`
- 外观自定义代码叠加层：`appearance-patch/`
- 手机端授权注册机：`LicenseRegistrar/`
- APK 修改与构建脚本：`tools/`
- GitHub Actions：`.github/workflows/build-offline-license.yml`

原始 APK SHA-256：

`825a1e3dbe7cb35d61dc2c6fcf0bb4996a39a8f3e75f7c4ad9d53fccf7a9dc8b`

## APK 签名

未配置 GitHub Actions Secrets 时，工作流会使用临时预览签名密钥，APK 可用于安装测试，但不能保证后续版本覆盖安装。正式发布前应在仓库 Settings → Secrets and variables → Actions 配置并长期保留同一套 keystore：

- `ANDROID_KEYSTORE_BASE64`
- `ANDROID_KEYSTORE_PASSWORD`
- `ANDROID_KEY_ALIAS`（值为 `aibo-release`）
- `ANDROID_KEY_PASSWORD`

不要把长期签名 JKS、密码或签名注册机私钥解密密码提交到仓库，也不要将它们交给客户。

## 安全边界

纯离线永久授权无法远程吊销；Root、Hook、系统时间回拨或修改 APK 仍可能绕过本地校验。R8 混淆和签名验签可以提高修改成本，但不能保证 AI 或人工绝对无法逆向。原始 0.5.1 业务 DEX 没有完整源代码，因此不属于新增 R8 混淆模块。
