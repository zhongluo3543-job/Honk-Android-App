# 构建与发布

## APK 构建

在仓库 Actions 中选择 **Build Honk Color APK**，点击 **Run workflow**；推送到 `agora/android17-ui-icon` 也会自动构建审阅包。

- 使用 Java 17、Gradle 9.3.1、Android Gradle Plugin 9.1.1 与 Android SDK API 37。
- 功能分支仅构建 Debug APK 并上传审阅用 Actions Artifact，不获取签名密钥、不推送到发布分支、不创建 Release。
- 正式发布仍只由 `apk-release-pipeline` 分支触发：构建 Release variant、固定签名验证、上传 Artifact 并创建 APK GitHub Release。
- 两种构建都会执行项目检查和单元测试，验证包名、zipalign、APK 签名及 APK 中不存在 Core 二进制。

构建期间不会连接 Core 仓库、下载 Core 资产或编译 Rust。Core Release 尚未发布时，APK 仍可正常构建。Android 17 API 37 构建通过不等于已完成 Android 17 真机验证；见 [`TEST-MATRIX.md`](./TEST-MATRIX.md)。

## 安装后导入 Core

安装 APK 后进入“配置”页的“Core 运行环境”：

- **在线导入**：获取 `zhongluo3543-job/honk-android` 最新稳定 Core Release。
- **本地导入**：从系统文件选择器选择运行包 ZIP。

本地 ZIP 根目录须包含以下文件：

- `honk-android-arm64`
- `boxctl`
- `boxbpf`
- `config.example.dae`
- `SHA256SUMS.txt`

导入会验证 SHA-256 和 ELF64/AArch64。验证失败不会替换已安装文件。成功后才部署至 `/data/adb/honk-only`。Core 版本更新不会覆盖现有配置，也不会自动重启正在运行的 Core；如需切换到新版本，导入后手动重启服务。

## Core Release 资产契约

Core 仓库 Release 必须包含准确文件名：

- `honk-android-arm64`
- `boxctl`
- `boxbpf`
- `config.example.dae`
- `SHA256SUMS.txt`

## 本地构建

安装 Java 17、Gradle 9.3.1 和 Android SDK API 37（含 Build Tools 37.0.0），执行：

```bash
bash scripts/build-local.sh
```

本地 APK 构建默认使用 Debug variant；CI 发布构建使用 GitHub Secrets 中的固定 keystore。密钥不得提交到 Git。
