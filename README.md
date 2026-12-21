# 爱播真实在线人数 · 离线授权工程

本仓库用于为已检查的 **DouyinAudienceCounter 0.5.1** APK 增加离线一机一码授权入口，并独立构建安卓手机注册机。

## 已提交内容

- offline-license-project.part00.b64 至 part04.b64：授权模块、注册机源码、加密私钥资产、打包脚本和文档的分片压缩源码包；GitHub Actions 会自动拼回并校验 SHA-256 后解压。
- .github/workflows/build-offline-license.yml：自动构建工作流。
- input/README.md：原始 APK 上传位置与校验值。

## 授权流程

1. 客户打开授权版 APK，页面显示 40 位设备机器码。
2. 客户把机器码发给软件提供者。
3. 软件提供者在自己的安卓手机打开“爱播授权注册机”，输入机器码、授权天数和私钥解密密码。
4. 注册机生成 AC1. 开头的签名授权串。
5. 客户粘贴授权串，客户端验签并检查产品、包名、设备码、签发时间和到期时间；通过后进入原有 0.5.1 主界面。

0 天代表永久授权，1–36500 天代表按天授权。每份授权绑定一个设备码。客户 APK 仅内置 RSA 公钥；私钥经 AES-256-GCM 加密后保存在注册机 APK 资产中，解密密码不写入仓库。

## 尚需加入原始 APK

**当前 GitHub 仓库尚未包含 APK 二进制。** 将本次对话中已上传的原始文件添加到：

input/DouyinAudienceCounter-0.5.1-Aibo.apk

唯一接受的 SHA-256：

825a1e3dbe7cb35d61dc2c6fcf0bb4996a39a8f3e75f7c4ad9d53fccf7a9dc8b

上传后，运行 Actions 中的 **Build 0.5.1 offline-licensed APKs**。构建工作流会拒绝版本或文件内容不匹配的 APK，并将两个结果作为 Actions Artifacts 保存：

- DouyinAudienceCounter-0.5.1-offline-licensed.apk
- AiboLicenseRegistrar.apk

## 安装与签名

原 APK 的签名私钥不在本工程中，所以重新签名的授权版不能覆盖原签名版本；首次测试安装授权版前，需要先卸载原版。当前工作流未配置长期签名 Secrets 时会生成临时测试签名，只适合试装，后续更新无法保证覆盖安装。正式商用前应配置并备份同一套长期 keystore Secrets。

## 安全边界

离线永久授权无法远程吊销。Root、Hook、补丁或修改系统时间仍可能绕过纯离线门禁；本方案只对新注入的授权门禁代码进行 R8 混淆，不会对原始 0.5.1 APK 的既有 DEX 做全工程混淆，所以无法保证原业务代码不被反编译，更不等于“AI 无法分析”。请单独保管注册机解密密码，不能把它与注册机一起交给客户。