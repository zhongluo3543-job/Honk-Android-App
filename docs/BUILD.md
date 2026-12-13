# 构建与发布

## APK 构建

在仓库 Actions 中选择 **Build Honk Color APK**，点击 **Run workflow**。

1. 仅检出 APK 仓库。
2. 使用 Java 17、Gradle 8.13 和 Android SDK 36 构建控制壳。
3. 构建 Release variant，校验包名、zipalign、APK 签名，并拒绝可调试 APK；同时确认 APK 不包含 Core 二进制。
4. 上传 Actions Artifact，并创建 APK GitHub Release。

构建期间不会连接 Core 仓库，不会下载 Core 资产，也不会编译 Rust。Core Release 尚未发布时，APK 仍可正常构建。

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

安装 Java 17、Gradle 8.13 和 Android SDK 36，执行：

```bash
bash scripts/build-local.sh
```

本地 APK 构建同样不下载 Core。本地脚本默认构建 Debug variant；CI 发布构建 Release variant，并使用 GitHub Secrets 中的固定 keystore。密钥不得提交到 Git。
