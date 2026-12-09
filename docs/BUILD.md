# 构建与发布

## GitHub Actions

在仓库 Actions 中选择 **Build Honk Color APK**，点击 **Run workflow**。工作流只构建 APK，不编译 Core。

1. 检出 APK 分支，不初始化任何 Core 子模块。
2. 下载 `zhongluo3543/honk-android` 最新稳定 Core Release。
3. 校验 Release 的 SHA256 清单及 ELF64/AArch64 架构。
4. 使用 Java 17、Gradle 8.13 和 Android SDK 36 构建 APK。
5. 校验包名、内置 runtime、zipalign 和签名。
6. 上传 Actions Artifact，并创建带 APK、SHA256 与 Core runtime 版本说明的 GitHub Release。

如果 Core 仓库尚无完整稳定 Release，APK 工作流会在下载/校验阶段失败，不会偷偷使用旧二进制。

## Core Release 资产契约

必须包含以下准确文件名：

- `honk-android-arm64`：Android ARM64 Honk Core，供 Doona 自更新使用。
- `boxctl`：与 Core 同版本的服务管理器。
- `boxbpf`：与 Core 同版本的 eBPF helper。
- `config.example.dae`：匹配版本的示例配置。
- `SHA256SUMS.txt`：覆盖以上四个文件的标准 sha256sum 清单。

## 本地构建

先确保 Core 仓库已经发布完整 Release，然后安装 Java 17、Gradle 8.13 和 Android SDK 36，执行：

```bash
bash scripts/build-local.sh
```

## APK 说明

当前构建为 Android Gradle Debug variant（调试签名），可直接安装但不是用户自有密钥签名的生产版。Release 上传仅表示 GitHub 分发，不代表 Play Store/正式签名。正式发行版需要配置稳定 keystore，密钥不得提交到 Git。
