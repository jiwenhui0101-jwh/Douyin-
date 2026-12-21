# 爱播真实在线人数 · 离线授权工程

本仓库为 **DouyinAudienceCounter 0.5.1** 客户端添加离线一机一码授权、独立安卓手机注册机和外观自定义功能。

## 正式候选版 0.5.3

本次更新包含：
- 激活码为空或验证失败时，显示“激活码不正确”弹窗，并附带失败原因。
- 只有验签、产品标识、设备码、签发时间和有效期全部通过后才保存授权。
- 客户端仍支持自选背景图、恢复默认背景、主界面背景透明度和悬浮人数面板独立透明度。
- 正式构建必须使用固定的 Aibo Release 签名证书；没有正确配置签名 Secrets 时构建会直接失败，不会生成临时签名版冒充正式版。

**正式版版本：** 0.5.3  
**versionCode：** 12  
**包名：** `com.jiwenhui.audiencecounter`  
**APK：** `DouyinAudienceCounter-0.5.3-offline-licensed.apk`

## 机器码和换签名说明

机器码从 Android `ANDROID_ID` 派生，并与产品 ID、包名组合。Android 版本在特定条件下会把 ANDROID_ID 与应用签名证书关联。因此，从 0.5.2 临时预览证书切换到正式证书后，旧测试安装上的机器码/授权可能不再适用。

正式版安装步骤：
1. 卸载使用临时预览签名的 0.5.2 测试版。
2. 安装正式签名的 0.5.3。
3. 打开授权页，复制这台手机显示的新机器码。
4. 在注册机为该机器码重新签发授权。
5. 粘贴激活码完成激活。

未来每次客户 APK 更新，必须持续使用本次固定正式签名证书，否则 Android 将拒绝覆盖安装。

## 正式签名设置（首次发布必须完成）

本仓库当前必须先设置为 **Private（私有）**，再进行正式商用。仓库当前处于 Public 状态；请在 GitHub 仓库 Settings → General → Danger Zone → Change repository visibility 中改成 Private。不要将签名密钥、注册机私钥或密码提交到仓库。

在 Settings → Secrets and variables → Actions → New repository secret 添加以下 4 项：
- `ANDROID_KEYSTORE_BASE64`
- `ANDROID_KEYSTORE_PASSWORD`
- `ANDROID_KEY_ALIAS`，值必须为 `aibo-release`
- `ANDROID_KEY_PASSWORD`

这些值在单独的 **Aibo Release Signing Kit** 中。签名证书 SHA-256 指纹（构建时会强制核验）：

`f048c8033d225722bf1a841427d2a42f792861f30de68b96e80db58268fbd425`

完成仓库私有化和 Secrets 设置后，进入 GitHub → Actions → **Build Aibo 0.5.3 release-signed APKs** → Run workflow。此工作流只支持手动触发，防止在未配置正式签名时自动生成错误签名的发布包。

**丢失 JKS 或密码会导致未来无法以同一 Android 签名身份更新。** 请将 JKS 与密码分别备份在至少两个独立安全位置，不要发给客户。

## 离线授权流程

1. 客户安装客户端后复制机器码。
2. 客户把机器码发送给软件提供者。
3. 软件提供者在自己的注册机输入机器码、授权时长和私钥解密密码。
4. 注册机生成 `AC1.` 开头的签名授权码。
5. 客户粘贴授权码；客户端在本机离线验签并验证产品、包名、机器码、签发时间和到期时间。

`0` 天代表永久授权；`1–36500` 天代表按天授权。每份授权只对对应机器码有效。

## 项目组成

- 原始 APK：`input/DouyinAudienceCounter-0.5.1-Aibo.apk`
- 离线授权页与验签：`LicenseGate/`
- 激活页正式覆盖文件：`license-patch/LicenseActivity.java`
- 外观自定义代码：`appearance-patch/`
- 手机授权注册机：`LicenseRegistrar/`
- 正式构建签名脚本：`ci/build_licensed_apk.sh`
- APK 修改和构建工具：`tools/`
- GitHub Actions：`.github/workflows/build-offline-license.yml`

原始 APK SHA-256：

`825a1e3dbe7cb35d61dc2c6fcf0bb4996a39a8f3e75f7c4ad9d53fccf7a9dc8b`

## 安全边界和发布提示

离线永久授权不能远程吊销。Root、Hook、系统时间回拨或修改 APK 仍可能绕过本地校验；混淆和签名只能增加逆向成本，不能保证 AI 或人工绝对无法分析。原始 APK 的完整业务源代码并不在本工程中，因此不能声称原始业务 DEX 已被完整 R8 混淆。

本工程是客户端技术构建说明，不代表已获得原始应用、素材或平台接口的商用授权。正式收费分发前，请自行确认相关版权、服务条款和适用法律允许该分发方式。
