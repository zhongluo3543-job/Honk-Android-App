# Honk Color 工程架构

## 目标与边界

- Android applicationId 固定为 `com.honk.color`。
- APK 仓库只负责 Android App 编译与发布；APK 不内置 Core。安装后在线导入时，`honk-core` 只从 `Wcoom/honk-android` 最新稳定 Release 获取。
- 安装后由用户在配置页选择在线导入或本地 ZIP 导入 Core runtime。
- 在线导入采用双来源：Wcoom 最新稳定 Release 提供 `honk-android-arm64` 与 `config.example.dae`；本项目 Core 仓库最新稳定 Release 仅提供适配 Android Wi-Fi 服务控制的 `boxctl`、`boxbpf`。两份 SHA256 清单合并校验。本地 ZIP 仍使用五文件统一资产契约。
- 导入过程先验证 SHA-256，再验证三个二进制为 ELF64 little-endian AArch64；失败时不部署。
- 验证通过后存入 App 私有目录，再由 RootRuntime 原子部署到 `/data/adb/honk-only/bin`。
- Core 工作目录固定为 `/data/adb/honk-only`。Doona 通过 `http://127.0.0.1:9527/ui/` 访问。
- 首次部署仅在目标配置不存在时写入示例配置；不覆盖现有用户配置和数据库。
- 配置页支持 DAE 文件导入/导出、文本编辑、调用已导入的 Honk Core 校检；校检失败不覆盖当前配置。
- App 提供首页（Core 状态、IPv6 防护、节点快捷切换、流量与手动启停）、服务页（Wi-Fi 自动控制、实时规则匹配预览与最近启停记录）、配置页（代码编辑器、历史版本、运行环境与更新检查）、日志页（级别筛选、搜索、暂停刷新、分享与导出）和检测页（环境诊断）。boxctl 是 Core 生命周期、网络监听和路由规则的唯一管理者。
- App 额外提供系统集成：快捷设置磁贴（一键启停 Core）、长按图标快捷方式（启动/停止/重启/打开配置）和可选的常驻状态通知（前台服务，仅在用户开启后运行）。
- 不修改 Android Private DNS。

## 双仓库职责

| 仓库 | 职责 |
|---|---|
| `Wcoom/honk-android` | `honk-core` 上游唯一来源，在线导入始终跟随最新稳定 Release |
| `zhongluo3543-job/honk-android` / `core-release-pipeline` | 只提供 Android Wi-Fi 服务控制适配所需的 `boxctl`、`boxbpf` 和校验清单 |
| `zhongluo3543/Honk-Android-App` / `apk-release-pipeline` | 轻量 APK 壳构建与发布；安装后导入 Core |

## 运行时导入

`RuntimeImportManager.kt` 支持两条路径：
1. 在线导入：分别读取 Wcoom 和本项目服务控制仓库的 latest stable Release API；Core 与示例配置来自 Wcoom，`boxctl`/`boxbpf` 来自本项目，分别校验 SHA256 后再合并验证。
2. 本地导入：通过系统文件选择器导入 ZIP，ZIP 根目录须包含上述五个文件。

两条路径共用 SHA-256 和 ELF64/AArch64 校验。校验失败会清理暂存目录，不会触碰当前已安装 Core。校验通过后才交给 RootRuntime 部署。部署不自动启动、停止或重启 Core，也不覆盖现有 `config.dae`。

## App 运行行为

- `MainActivity.kt`：应用状态与事件编排，负责各页面、配置/日志、在线/本地运行时导入、Doona WebView；服务页仅管理 Wi-Fi 自动控制设置，不再重复展示 Core 运行状态。
- `StatusParser.kt`：把 boxctl 状态、Native API 健康信息和紧凑 Wi-Fi 摘要解析为结构化 `CoreStatus`，供界面按状态渲染按钮与详情。
- `ui/`：Compose 界面层（`HonkTheme` 配色与卡片组件、`Components` 通用组件、`HomeScreen`、`ServiceScreen`、`ConfigScreen`、`LogsScreen`、`DiagnosticsScreen`）。
- `ClashApi.kt`：本机 Clash API 只读/控制封装（`Proxy.NO_PROXY`）：策略组与节点列表、切换节点、节点延迟测试、连接数与版本。
- `Ipv6Guard.kt`：读取 `run/ipv6-ula-guard` 标记、ULA 状态、NAT66 pinned 程序与受保护接口，并提供开关（写/删标记，由 boxctl 监控应用）。
- `EnvironmentDoctor.kt`：只读环境检查（Root、运行文件、Core 进程、eBPF 数据路径、Native API、配置校检、活动接口、IPv6 防护/NAT66、节点）与版本信息。
- `ConfigHistory.kt` / `ConfigDiff`：保存成功后的本地历史快照（最多 12 份）及保存前差异摘要、敏感字段打码。
- `WifiRules.kt`：Wi-Fi 触发规则匹配计算与 `runs.log` 最近启停记录解析。
- `HonkTileService.kt`：快捷设置磁贴，一键启动/停止 Core 并刷新状态。
- `StatusNotificationService.kt`：可选前台服务，常驻通知显示状态与当前节点（每 15 秒更新）。
- `RuntimeImportManager.kt`：Core Release 获取、本地 ZIP 解包、SHA-256 与 ELF 架构校验。
- `RootRuntime.kt`：Root 运行文件部署、开机入口、配置备份、候选配置校检、状态/启停/日志；`bin/honk` 指向 `bin/honk-core`。保存后强制 `native_api.config_write=false` 保持文件模式，运行中重启 Core 并核验 `honk`/`honk-core` 新 PID、`store.kind=file`、`generation_id` 与活动源中的 data_dir；原生 API 不可用时不伪报配置已应用。
- `ConfigText.kt`：配置文本比较（过滤 secret 行，并忽略 boxctl 为 IPv6 自动扩展的 `wan_interface: auto, ...` 列表），并清理旧版本自动注入的 `HONK_COLOR_WEBRTC_GUARD` 路由块与默认 `WebRTC` 策略组。仅匹配旧版精确内容，不修改用户自定义规则，也不再添加或锁定任何 WebRTC 规则。
- `DatabaseBootstrap.kt`：初始化 boxctl profile、修复兼容字段、管理两组配对 Wi-Fi 规则（SSID/BSSID 支持多值匹配）。Wi-Fi 规则保存改由 RootRuntime 先停止 monitor/Core，再原子替换 `box.db`，避免 WAL 并发丢失。
- `HonkServiceController.kt`：Mutex 串行化 Root 操作；首页支持手动启动/停止；服务页支持全局自动控制开关，以及 Wi-Fi 断开/连接时的两组配对动作规则。
- `TrafficMonitor.kt`：读取本机 Clash API 流量数据；控制连接固定 `Proxy.NO_PROXY`，不随系统代理/VPN 误走而误报断联。
- `network_security_config.xml`：默认禁止明文，仅允许 `localhost`/`127.0.0.1` 的本机 API。

## 构建与发布

GitHub Actions 只检出 APK 仓库，直接执行 Gradle assembleRelease，不访问 Core 仓库、不下载运行时。APK 校验确认包内没有 Core 二进制，然后上传 Artifact 并创建 APK GitHub Release。CI 发布使用 Release variant 和固定 keystore；本地脚本仍提供 Debug 构建。
