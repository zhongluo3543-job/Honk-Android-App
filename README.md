# Honk Color Android

Android 端 Honk Root 控制应用，包名固定为 `com.honk.color`。

## 功能

- APK 内置 ARM64 Honk Core 与匹配版本的 `boxctl`，无需独立安装 Core。
- 首次启动部署到 `/data/adb/honk-only`，原子更新二进制，不覆盖已有配置。
- 使用 `boxctl` 统一管理状态、启动、停止，避免 App 直接 fork 多个 Core。
- 配置编辑、保存前备份、运行日志。
- Doona 使用 Honk Core 内嵌 Native UI：`http://127.0.0.1:9527/ui/`。
- 不提供 Wi-Fi 匹配/共享网络 UI，不修改 Android Private DNS。
- Material 3 Compose 简约界面与圆滑流量图表组件。

## 工程结构

```text
Honk-Android-App/
├── app/                         # Android Compose App
│   └── src/main/java/com/honk/color/service/ # 串行 Root 服务控制器
├── upstream/honk-android/       # 固定版本的上游源码子模块
├── docs/                        # 架构、构建、验收说明
├── scripts/                     # 工程检查与本地构建
├── .github/workflows/           # 手动构建 APK
└── LICENSE / LICENSES/          # 项目与第三方许可
```

## 构建

克隆源码时使用 `git clone --recurse-submodules`（或在已有仓库执行 `git submodule update --init --recursive`）。工作流只允许手动触发：GitHub → Actions → **Build Honk Color APK** → **Run workflow**。Push 和普通提交不会触发构建。

工作流先检查上游子模块提交，再下载 Honk Android `v1.0.13` 的 Core、boxctl 和配置模板，逐一校验 SHA-256 与 ARM64 ELF。构建后会从 APK 重新解包并再次校验哈希/架构，同时检查包名、zipalign 和签名。APK Artifact 名称为 `Honk-Color-1.0.0-arm64-debug`。

**构建边界：** 当前 CI 将上游已发布的固定哈希二进制集成进 APK；Honk Rust 核心完整源码通过固定子模块纳入工程，但当前工作流不重新交叉编译 Rust Core。产物是 Debug 签名 APK，不是使用用户私钥签名的正式 Release 包。

## 目录

运行目录：`/data/adb/honk-only`。首次安装配置从官方示例模板生成；后续 App 更新保留用户配置。保存配置时会保留 `config.dae.bak`。

详见 [架构说明](docs/ARCHITECTURE.md)、[构建说明](docs/BUILD.md) 和 [验收清单](docs/TEST-MATRIX.md)。
