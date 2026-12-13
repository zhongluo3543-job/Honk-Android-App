# Honk Color 工程架构

## 目标与边界

- Android applicationId 固定为 `com.honk.color`。
- APK 仓库只负责 Android App 编译与发布；APK 不包含 Core 二进制，不下载 Core，也不编译 Rust。
- 安装后由用户在配置页选择在线导入或本地 ZIP 导入 Core runtime。
- 在线导入读取 `zhongluo3543-job/honk-android` 最新稳定 Release；本地 ZIP 使用相同资产契约。
- 导入过程先验证 SHA-256，再验证三个二进制为 ELF64 little-endian AArch64；失败时不部署。
- 验证通过后存入 App 私有目录，再由 RootRuntime 原子部署到 `/data/adb/honk-only/bin`。
- Core 工作目录固定为 `/data/adb/honk-only`。Doona 通过 `http://127.0.0.1:9527/ui/` 访问。
- 首次部署仅在目标配置不存在时写入示例配置；不覆盖现有用户配置和数据库。
- 配置页支持 DAE 文件导入/导出、文本编辑、调用已导入的 Honk Core 校检；校检失败不覆盖当前配置。
- App 提供服务页、手动启停、两组配对 Wi-Fi 触发规则和日志页。boxctl 是 Core 生命周期、网络监听和路由规则的唯一管理者。
- 不修改 Android Private DNS。

## 双仓库职责

| 仓库 | 职责 |
|---|---|
| `zhongluo3543-job/honk-android` / `core-release-pipeline` | 官方 Honk 同步、Android 适配、Core/boxctl/boxbpf 编译、Core Release |
| `zhongluo3543/Honk-Android-App` / `apk-release-pipeline` | 轻量 APK 壳构建与发布；安装后导入 Core |

## 运行时导入

`RuntimeImportManager.kt` 支持两条路径：
1. 在线导入：读取 Core latest stable Release API，下载 `honk-android-arm64`、`boxctl`、`boxbpf`、`config.example.dae`、`SHA256SUMS.txt`。
2. 本地导入：通过系统文件选择器导入 ZIP，ZIP 根目录须包含上述五个文件。

两条路径共用 SHA-256 和 ELF64/AArch64 校验。校验失败会清理暂存目录，不会触碰当前已安装 Core。校验通过后才交给 RootRuntime 部署。部署不自动启动、停止或重启 Core，也不覆盖现有 `config.dae`。

## App 运行行为

- `MainActivity.kt`：Compose UI、配置/日志页面、在线/本地运行时导入入口、Doona WebView。
- `RuntimeImportManager.kt`：Core Release 获取、本地 ZIP 解包、SHA-256 与 ELF 架构校验。
- `RootRuntime.kt`：Root 运行文件部署、开机入口、配置备份、候选配置校检、状态/启停/日志；`bin/honk` 指向 `bin/honk-core`。
- `DatabaseBootstrap.kt`：初始化 boxctl profile、修复兼容字段、管理配对 Wi-Fi 规则。
- `HonkServiceController.kt`：Mutex 串行化 Root 操作。
- `TrafficMonitor.kt`：读取本机 Clash API 流量数据。

## 构建与发布

GitHub Actions 只检出 APK 仓库，直接执行 Gradle assembleRelease，不访问 Core 仓库、不下载运行时。APK 校验确认包内没有 Core 二进制，然后上传 Artifact 并创建 APK GitHub Release。CI 发布使用 Release variant 和固定 keystore；本地脚本仍提供 Debug 构建。
