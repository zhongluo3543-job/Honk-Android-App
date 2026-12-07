# 构建与安装

## GitHub Actions（唯一自动化入口）

工作流仅配置 `workflow_dispatch`，不会因 push、PR 或修改 YAML 自动构建。

1. 打开仓库 **Actions**。
2. 选择 **Build Honk Color APK**。
3. 点击 **Run workflow**。
4. 等待源代码检查、SDK 安装、运行文件校验、Gradle 构建、APK 内容/签名校验及 Artifact 上传全部成功。
5. 在该次运行的 Artifacts 下载 `Honk-Color-1.0.0-arm64-debug`。

## 构建前自动检查

- 子模块必须精确固定在 Honk Android v1.0.13 对应提交 `90a790a7c333708e168ac4e5c4b48628ee4f6317`。
- 下载的 Core、boxctl、DAE 模板必须匹配官方 v1.0.13 发布资产的 SHA-256。
- Core 与 boxctl 必须均为 ELF64 AArch64。
- Gradle 使用 Java 17、Gradle 8.13、Android SDK Platform 36 / Build Tools 36.0.0。
- APK 构建后重新解包运行文件，再次校验 SHA-256 与 ELF 架构；检查包名、zipalign 和 APK 签名。
- 构建前检查服务命令、Doona 地址、包名、子模块路径、手动触发限制，并防止旧 honk-wifid 依赖重新进入构建链。

## 固定依赖

当前 APK 使用 Honk Android `v1.0.13` 发布的 ARM64 运行文件：

- honk-core: `59dec2d278614082d5fd58ca99a4a68f03d93741b9c0f404e6b8c37a923b0b48`
- boxctl: `563e7246a11973dcd8e918bcac89822504c716e8b7defc7b645fdf0e60a9002c`
- config.example.dae: `bf1fd2b03d35b74efc5cc02a87d3aa5732aa7fd0a748e6bd73869d06de1dfc15`

本地构建执行 `git clone --recurse-submodules`，并安装 Android SDK Platform 36 / Build Tools 36.0.0，然后运行 `bash scripts/build-local.sh`。也可在已有仓库执行 `git submodule update --init --recursive`。

源码通过 `upstream/honk-android` 子模块固定到与 v1.0.13 发布标签相同的源码提交。当前工作流将上游已发布的、哈希固定的二进制集成进 APK，不宣称在此工作流中重新编译 Honk Rust Core。

## APK 说明

当前产物为 Android Gradle Debug variant（可直接安装，带调试签名），不是用户自有密钥签名的正式 Release 包。正式发行版需使用稳定 keystore；密钥不得提交到 Git。
