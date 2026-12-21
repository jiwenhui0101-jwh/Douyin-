# 爱播真实在线人数 · 离线授权工程

本仓库为现有 DouyinAudienceCounter 0.5.1 APK 增加离线一机一码授权入口，并独立构建手机端授权注册机。

授权链路：客户 APK 显示设备机器码 → 所有者手机注册机生成签名授权串 → 客户粘贴激活。`0` 天表示永久授权；客户端只内置 RSA 公钥，签发私钥加密后保存在注册机资产中。

目录包括 `LicenseGate/`（授权页与验签逻辑）、`LicenseRegistrar/`（安卓注册机）、`tools/`（APK 修改与打包脚本）、`.github/workflows/`（构建流程）以及 `input/`（原始 APK 输入位置）。

**当前阶段说明：** 授权工程已准备，但原始 0.5.1 APK 二进制尚未加入仓库。请把原文件放入 `input/DouyinAudienceCounter-0.5.1-Aibo.apk`，随后运行 GitHub Actions 工作流 `Build 0.5.1 offline-licensed APKs`。该流程会产出客户授权版 APK 和独立注册机 APK。

原始 APK SHA-256：`825a1e3dbe7cb35d61dc2c6fcf0bb4996a39a8f3e75f7c4ad9d53fccf7a9dc8b`。

离线授权无法远程吊销永久授权，也不能保证抵抗 Root、Hook、补丁和系统时间回拨；混淆只能提高破解成本，不是绝对防破解。首次安装重新签名的授权版前，需要卸载原签名版本。详见 `docs/BUILD.md` 与 `SECURITY.md`。
