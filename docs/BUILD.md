# 构建与发布

## APK 构建

在仓库 Actions 中选择 **Build Honk Color APK**，点击 **Run workflow**；推送到 `agora/android17-ui-icon` 也会自动构建审阅包。

- 使用 Java 17、Gradle 9.3.1、Android Gradle Plugin 9.1.1 与 Android SDK API 37。
- 功能分支仅构建 Debug APK 并上传审阅用 Actions Artifact，不获取签名密钥、不推送到发布分支、不创建 Release。
- 正式发布仍只由 `apk-release-pipeline` 分支触发：构建 Release variant、固定签名验证、上传 Artifact 并创建 APK GitHub Release。
- 两种构建都会执行项目检查和单元测试，验证包名、zipalign、APK 签名及 APK 中不存在 Core 二进制。

构建期间不会连接 Core 仓库、下载 Core 资产或编译 Rust。Android 17 API 37 构建通过不等于已完成 Android 17 真机验证；见 [`TEST-MATRIX.md`](./TEST-MATRIX.md)。

## 安装后导入 Core

安装 APK 后进入“配置”页的“Core 运行环境”：

- **在线导入**：从 `Wcoom/honk-android` 获取最新稳定 `honk-android-arm64` 和 `config.example.dae`；从 `zhongluo3543-job/honk-android` 的最新正式 `boxproxy-v*` Release 获取 Wi-Fi 服务控制适配所需的 `boxctl`、`boxbpf`。两边各自的 SHA256 清单都会验证，任一来源缺少资产或校验失败都不会部署。
- **本地导入**：从系统文件选择器选择运行包 ZIP。

本地 ZIP 根目录须包含以下文件：

- `honk-android-arm64`
- `boxctl`
- `boxbpf`
- `config.example.dae`
- `SHA256SUMS.txt`

导入会验证 SHA-256 和 ELF64/AArch64。验证失败不会替换已安装文件。成功后才部署至 `/data/adb/honk-only`。Core 版本更新不会覆盖现有配置，也不会自动重启正在运行的 Core；如需切换到新版本，导入后手动重启服务。Android 上 Honk 在 `native_api` 已授权写入时自动升级为 DB 模式；App 以 Native API `store.kind` 为准，启动/保存时发现 `config.dae` 与活动 revision 不一致会自动导入，并同步 Native API 认证、清理旧版本注入的 WebRTC 守卫、重启后校验活动内容。服务页内可设置全局 Wi-Fi 自动控制开关、两组 SSID/BSSID 触发规则，并保留手动启停。

## Core Release 资产契约

Wcoom Core Release 必须包含 `honk-android-arm64`、`config.example.dae`、`SHA256SUMS.txt`；服务控制 Release 必须包含 `boxctl`、`boxbpf`、`SHA256SUMS.txt`。本地 ZIP 则使用合并后的统一清单，并包含准确文件名：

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
