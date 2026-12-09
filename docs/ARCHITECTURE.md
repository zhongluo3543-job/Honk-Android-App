# Honk Color 工程架构

## 目标与边界

- Android applicationId 固定为 `com.honk.color`。
- APK 仓库只负责 Android App 编译与发布，不编译 Rust Core，也不再通过 Git submodule 检出 Core 源码。
- APK 构建时从 `zhongluo3543/honk-android` 的最新稳定 Core Release 下载匹配版本的 `honk-android-arm64`、`boxctl`、`boxbpf`、`config.example.dae` 和 `SHA256SUMS.txt`；先校验 SHA-256，再验证 ELF64/AArch64，之后才写入 APK assets。
- Core 仓库负责跟进 `daeuniverse/honk`、Android 适配、编译和发布；APK 与 Core 版本通过 Release tag 和 `runtime-manifest.txt` 关联。
- Core 工作目录固定为 `/data/adb/honk-only`。Doona 是 Core 内嵌 Native UI，通过 `http://127.0.0.1:9527/ui/` 访问。
- 配置页支持 DAE 文件导入/导出、文本编辑、调用 Honk Core 校检；校检失败不覆盖当前配置。首页核心状态默认折叠；流量图从本机 Clash API `/traffic` 实时采样。
- App 提供服务页、手动启停、两组配对 Wi-Fi 触发规则和日志页。boxctl 是 Core 生命周期、网络监听和路由规则的唯一管理者。
- 不修改 Android Private DNS。

## 双仓库职责

| 仓库 | 职责 |
|---|---|
| `zhongluo3543/honk-android` / `core-release-pipeline` | 官方 Honk 同步、Android 适配、Core/boxctl/boxbpf 编译、Core Release |
| `zhongluo3543/Honk-Android-App` / `apk-release-pipeline` | 下载已发布 Core runtime、校验、Gradle APK 构建、APK GitHub Release |

## APK runtime 下载与校验

`scripts/fetch-runtime.sh` 读取 Core 仓库 latest stable Release API，只接受完整资产集合。所有资产下载到临时目录，使用 Core Release 的 `SHA256SUMS.txt` 校验；随后对三个二进制检查 ELF64 与 AArch64。校验通过后原子替换 `app/src/main/assets/runtime`，并生成 APK 内部 `SHA256SUMS` 和 `runtime-manifest.txt`。Core Release 缺资产、校验失败或架构不匹配时，APK 构建立即失败，不回退到旧的或未经验证的 Core。

## App 运行行为

- `app/`：Compose Material 3 UI、配置/日志页面、Doona WebView、Root 命令入口。
- `RootRuntime.kt`：Root 运行文件部署、开机入口、配置备份、候选配置校检、状态/启停/日志；`bin/honk` 指向 `bin/honk-core`。
- `DatabaseBootstrap.kt`：初始化 boxctl profile、修复兼容字段、管理配对 Wi-Fi 规则。
- `HonkServiceController.kt`：Mutex 串行化 Root 操作。
- `TrafficMonitor.kt`：读取本机 Clash API 流量数据。
- App 更新部署时仅原子替换运行二进制，不覆盖用户配置和数据库；打开 App 不擅自启停 Core。开机脚本仍按既定策略执行 `boxctl boot`。

## 构建与发布

GitHub Actions 手动触发 `Build Honk Color APK`：下载 Core Release → SHA256/ELF 检查 → Gradle assembleDebug → APK 解包验证 → 上传 Artifact → 创建 APK GitHub Release。APK 当前为 Debug variant（调试签名），不是用户私钥签名的生产版。
