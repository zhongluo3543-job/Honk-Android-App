# Honk Color Android

Android 端 Honk Root 控制应用，包名固定为 `com.honk.color`。

## 功能

- APK 内置从个人维护的 Honk Fork 源码编译的 ARM64 Honk Core、boxctl 和 boxbpf。
- 首次启动部署到 `/data/adb/honk-only`，原子更新二进制，不覆盖已有配置。
- 使用 boxctl 统一管理状态、启动、停止，避免 App 直接 fork 多个 Core。
- DAE 配置文件导入/导出、可编辑文本、调用 Honk Core 校检；校检失败不覆盖当前配置。
- 首页核心状态默认折叠并简化显示；实时流量趋势通过本机 Clash API `/traffic` 更新。
- 运行日志。
- Doona 使用 Honk Core 内嵌 Native UI：`http://127.0.0.1:9527/ui/`。
- 服务页显示核心运行状态与策略开关，支持四组独立 Wi-Fi 连接/断开启动/停止规则；独立常驻 Supervisor 在 Core 停止后继续监听，继承准确运行参数，并在 Wi-Fi 断开后保留上次 SSID/BSSID 用于规则匹配；每组可分别配置 SSID/BSSID 多值条件，取消白名单/黑名单；不提供共享网络控制，也不修改 Android Private DNS。
- Material 3 Compose 简约界面与实时上下行流量图表。

## 工程结构

```text
Honk-Android-App/
├── app/                         # Android Compose App
├── upstream/honk-android/       # 固定提交的个人 Honk Fork 子模块
├── docs/                        # 架构、构建、验收说明
├── scripts/                     # 源码编译、运行时暂存、工程检查
└── .github/workflows/           # 手动构建 APK
```

## 构建

工作流只允许手动触发：GitHub → Actions → **Build Honk Color APK** → **Run workflow**。Push 和普通提交不会触发构建。

构建时从 `zhongluo3543/honk-android` 固定提交检出源码，分别编译：
- `build-boxctl.sh`：boxctl、boxbpf、boxproxyd Rust workspace（APK 部署 boxctl 与 boxbpf）。
- `build.sh`：ARM64 Honk Core，并构建/嵌入 Doona Native UI。

构建产物暂存到 `app/src/main/assets/runtime`，生成本次构建的 SHA-256 清单，再由 Gradle 打包。APK 构建后会重新解包，校验三个 ARM64 ELF 二进制、SHA-256、包名、zipalign 和签名。Artifact 名称为 `Honk-Color-1.0.0-arm64-debug`。

## 运行目录

运行目录：`/data/adb/honk-only`。首次安装配置从 Fork 的示例模板生成；后续 App 更新保留用户配置。保存配置时会保留 `config.dae.bak`。

详见 [架构说明](docs/ARCHITECTURE.md)、[构建说明](docs/BUILD.md) 和 [验收清单](docs/TEST-MATRIX.md)。
