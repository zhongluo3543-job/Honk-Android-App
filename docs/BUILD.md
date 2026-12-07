# 构建与安装

## GitHub Actions（唯一自动化入口）

本地构建前执行 `git submodule update --init --recursive`，再运行 `bash scripts/build-local.sh`。\n\n工作流仅配置 `workflow_dispatch`，不会因 push、提交或修改 YAML 自动构建。

1. 打开仓库 **Actions**。
2. 选择 **Build Honk Color APK**。
3. 点击 **Run workflow**。
4. 等待 Build APK、Verify APK、Upload installable APK and checksum 全部成功。
5. 在该次运行的 Artifacts 下载 `Honk-Color-1.0.0-arm64-debug`。

## 固定依赖

当前 APK 使用 Honk Android `v1.0.13` 发布的 ARM64 运行文件，构建前校验 SHA-256：

- honk-core: `59dec2d278614082d5fd58ca99a4a68f03d93741b9c0f404e6b8c37a923b0b48`
- boxctl: `563e7246a11973dcd8e918bcac89822504c716e8b7defc7b645fdf0e60a9002c`
- config.example.dae: `bf1fd2b03d35b74efc5cc02a87d3aa5732aa7fd0a748e6bd73869d06de1dfc15`

源码通过 `upstream/honk-android` 子模块固定到同一 v1.0.13 源码提交，供审阅、追溯与后续源码构建。当前 APK workflow 使用上游已发布的、哈希固定的二进制，不宣称在此 workflow 中重新编译了 Honk Rust 核心。

## APK 说明

当前产物为 Android Gradle Debug variant（可直接安装，带调试签名），不是用户自有密钥签名的正式 Release APK。要做可跨构建覆盖升级的正式发行版，需要固定的发布签名密钥；不要在仓库提交 keystore 或密码。
