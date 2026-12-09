# Honk Color Android

Android 端 Honk Root 控制应用，包名固定为 `com.honk.color`。

## 功能

- APK 是轻量控制壳，不内置 Honk Core、boxctl 或 boxbpf。
- 安装后在“配置”页选择“在线导入”获取 Core 仓库最新稳定 Release，或“本地导入”选择 Core 运行包 ZIP。
- 导入时验证 SHA-256 和 ELF64/AArch64，校验通过后才部署到 `/data/adb/honk-only`。
- 首次部署不会覆盖已有 `config.dae`；已有用户配置和数据库保留。
- DAE 配置导入/导出、文本编辑、Honk Core 校检。
- 使用 boxctl 统一管理状态、启动、停止和 Wi-Fi 自动策略。
- 首页状态简化、实时流量趋势、运行日志和 Doona 面板。
- 服务页提供手动启停及两组配对 Wi-Fi 触发规则。
- 不修改 Android Private DNS。

## 双仓库职责

- Core：`zhongluo3543/honk-android` 的 `core-release-pipeline`，负责同步上游、Android 适配、Core 编译和 Core Release。
- APK：本仓库 `apk-release-pipeline`，只编译控制壳，不下载、不编译、不打包 Core。

## 本地 Core 导入包格式

ZIP 根目录必须包含：
- `honk-android-arm64`
- `boxctl`
- `boxbpf`
- `config.example.dae`
- `SHA256SUMS.txt`

SHA256 清单须覆盖前三个 ARM64 二进制及配置模板。也可直接使用 Core Release 的资产打包成 ZIP；文件名必须保持一致。

## 构建

GitHub → Actions → **Build Honk Color APK** → **Run workflow**。构建产物上传 Actions Artifact 和 GitHub Release。当前 Release 使用 Debug 签名，不是正式生产签名版本。
