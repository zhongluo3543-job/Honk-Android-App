# Honk Color Android

Android Root 控制应用，包名为 `com.honk.color`。App 与 Core 是两个独立仓库、独立 GitHub Actions 工作流。

## 运行方式

- APK 是轻量控制壳，不内置 Honk Core、boxctl 或 boxbpf。
- 在配置页在线导入 Core Release，或导入本地 ARM64 runtime ZIP。
- 在线来源：[Core 最新正式 Release](https://github.com/zhongluo3543-job/honk-android/releases/latest)。
- 导入时校验 SHA-256 与 ELF64/AArch64；通过后才部署到 `/data/adb/honk-only`。
- 首次部署不会覆盖现有 `config.dae` 或数据库。
- 配置先在编辑区校检，保存时自动补齐 Native API Bearer 认证，并强制 `native_api.config_write=false`，让 Core 保持文件模式；App 不再自动添加或锁定 WebRTC/STUN/TURN 规则。保存后会写入 `config.dae`，运行中则重启 Core（包括修改需重启设置）并核验 PID、文件存储模式、活动配置 generation 和活动内容；同步失败时按 UI 提示处理，不要把文件保存误认为流量路径已经更新。
- Core 不启用 Native API 配置写入，避免 Android 自动升级 DB 模式后因重启类设置或监听设置被 import 拒绝，导致首次启动后的配置修改不生效。内置 Native API 用于状态与配置核验（只读）；Doona WebUI 不应用于修改配置。
- 服务控制使用 boxctl 统一管理 Core 状态、启停与 Wi-Fi 规则；修改 Wi-Fi 规则前会停止 monitor/Core，完成 SQLite 原子替换后再恢复，避免 WAL 竞态；不修改 Android Private DNS。
- WebRTC 规则完全由用户配置或 Honk Core 决定；App 只清理旧版本自动注入的守卫与默认策略组，不改写或校验用户自定义规则，并在状态页显示 datapath 健康度。

## IPv6

Core 的 eBPF 数据路径和 GeoIP 路由支持 IPv4/IPv6，接口 watcher 监听 IPv6 地址与路由事件，WAN 转发时会尝试保留 RA 接收。但 Android/运营商仍须提供可用 IPv6 地址和默认路由，且设备上的 WAN 接口必须被 Core 正确识别和绑定。`dns.ipversion_prefer` 只设置 DNS/拨号地址偏好，不会启用 IPv6 接管。

IPv6-only 或 Android 多网络设备若无法由 IPv4 默认路由探测出 WAN，可在 Core 配置中填写实机确认的接口名。变更前先备份配置，并分别验证 Wi-Fi、蜂窝网络、IPv6 DNS、私网路由及切网后绑定状态。详见 [Core Android IPv6 指南](https://github.com/zhongluo3543-job/honk-android/blob/core-release-pipeline/src/doc/zh/operations/android-ipv6.md) 和可选 [IPv6 routing 规则片段](https://github.com/zhongluo3543-job/honk-android/blob/core-release-pipeline/config/android-ipv6-routing.dae)。规则片段必须合并进现有顶层 `routing` 的前部；不要放到 `fallback` 之后。

## Core 运行包格式

Core Release 单独发布以下文件：

- `honk-android-arm64`
- `boxctl`
- `boxbpf`
- `config.example.dae`
- `SHA256SUMS.txt`
- `honk-android-runtime-arm64.zip`，包含上述五个文件，位于 ZIP 根目录

本地 ZIP 必须使用同样文件名，校验清单覆盖 Core、boxctl、boxbpf 和配置模板。

## 构建

GitHub Actions → **Build Honk Color APK**。Android 17 分支使用 API 37 构建，并只上传审阅用 artifact；不会获取签名密钥或创建正式 Release。正式签名 APK 仍只由 `apk-release-pipeline` 分支构建和发布。构建工具版本、本地构建方式及真机验收边界见 [构建说明](docs/BUILD.md) 和 [验收清单](docs/TEST-MATRIX.md)。CI 构建成功不代表 Android 17 真机验证已经完成。
