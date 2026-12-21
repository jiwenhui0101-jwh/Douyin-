# 爱播真实在线人数 · 离线授权工程

本仓库用于为现有 DouyinAudienceCounter 0.5.1 APK 增加离线一机一码授权入口，并构建独立的手机授权注册机。

- `offline-license-project.tar.gz`：授权页、验签代码、注册机源码、构建脚本和说明文档的压缩源码包。
- `.github/workflows/build-offline-license.yml`：GitHub Actions 自动构建工作流。
- `input/`：原始 0.5.1 APK 的上传位置。

授权链路：客户 APK 显示机器码 → 所有者手机注册机生成签名授权串 → 客户粘贴激活。`0` 天表示永久授权。客户 APK 只内置 RSA 公钥；签发私钥以 AES-256-GCM 加密后保存在注册机资产中，解密密码不存入仓库。

**当前状态：** 授权工程和打包脚本已放入仓库，但原始 0.5.1 APK 二进制尚未加入仓库。请把原文件上传到 `input/DouyinAudienceCounter-0.5.1-Aibo.apk`，然后运行 Actions 中的 `Build 0.5.1 offline-licensed APKs`。工作流会产出客户授权版 APK 和独立注册机 APK。

原始 APK SHA-256：`825a1e3dbe7cb35d61dc2c6fcf0bb4996a39a8f3e75f7c4ad9d53fccf7a9dc8b`。

离线授权无法远程吊销永久授权，也不能保证抵抗 Root、Hook、补丁或系统时间回拨；R8 混淆只能提高破解成本，不是绝对防破解。由于原 APK 的签名私钥不在本仓库，重新签名后的授权版首次安装前需卸载原签名版本。详见源码包中的 `docs/BUILD.md` 与 `SECURITY.md`。