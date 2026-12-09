# Honk Color 工程架构

## 目标与边界

- Android applicationId 固定为 `com.honk.color`。
- APK 内置从个人 Fork 源码编译的 Honk ARM64 `honk-core`、匹配版本的 `boxctl`、`boxbpf` 和示例 DAE 配置；不打包 Mihomo、Sing-box、Meow 或其他代理 Core。
- Core 工作目录固定为 `/data/adb/honk-only`，与旧的 Honk4Magisk 路径分开。
- Doona 是 Honk Core 内嵌的 Native UI，通过 `http://127.0.0.1:9527/ui/` 访问，不再单独打包一套 Web 面板。
- 配置页支持 DAE 文件导入/导出、文本编辑、调用 Honk Core `-t` 校检，校检失败不覆盖当前配置。首页核心状态默认折叠，仅显示简要状态；流量图从本机 Clash API `/traffic` 实时采样。
- App 提供独立“服务”页：显示 Honk 核心状态与策略总开关，并提供两组配对 Wi-Fi 触发规则（断开启动/连接停止、断开停止/连接启动）；每组分别配置 SSID/BSSID，空列表表示该维度不限制；不提供白名单/黑名单模式或共享网络控制。
- 不修改 Android Private DNS。
- `boxctl` 是 Core 生命周期、网络监听和路由规则的唯一管理者；App 不直接启动第二个 honk-core 进程，也不安装独立 `honk-wifid`。

## 组件职责

| 路径 | 职责 |
|---|---|
| `app/` | Compose Material 3 UI、配置/日志页面、Doona WebView、Root 命令入口 |
| `app/src/main/java/com/honk/color/RootRuntime.kt` | Root 运行文件部署、开机入口、配置备份、候选配置校检、状态/启停/日志；`bin/honk` 是指向 `bin/honk-core` 的执行入口软链接，确保 boxctl 的 `/proc` 进程身份校验识别为 `honk`，不包含第二份 Core |
| `app/src/main/java/com/honk/color/DatabaseBootstrap.kt` | 安全初始化 boxctl profile、修复共享 schema 兼容字段、启用网络策略 |
| `app/src/main/java/com/honk/color/service/HonkServiceController.kt` | Mutex 串行化 Root 操作，不创建额外守护进程 |
| `app/src/main/java/com/honk/color/TrafficMonitor.kt` | 读取本机 Clash API `/traffic` JSON-lines 流，更新首页上下行速率与 60 点趋势 |
| `upstream/honk-android/` | 固定到个人 Fork 提交 `02743802e1f11b477cdc80e59452c4239914fc98`，包含 Honk Core、BoxProxy Rust 后端、配对 Wi-Fi 规则的 boxctl、boxbpf、Doona 嵌入式资源与源码编译脚本 |
| `scripts/` | 编译 Fork 中的 Core/boxctl/boxbpf、暂存 APK assets、校验二进制与工程完整性 |
| `.github/workflows/` | 手动触发 APK 构建、校验 ARM64 ELF、校验 applicationId、上传 APK 和 SHA256 |
| `docs/` | 架构、构建、测试与发布说明 |

## 源码编译与运行时绑定

App 仓库通过 `upstream/honk-android` 子模块固定引用 `zhongluo3543/honk-android` 的 Fork 提交。手动构建时，`scripts/build-runtime.sh` 先运行 Fork 的 `build-boxctl.sh` 编译 boxctl/boxbpf，再运行 `build.sh` 编译 Honk Core 与嵌入式 Doona；`scripts/fetch-runtime.sh` 只负责把这次编译产物复制到 APK assets 并生成 SHA-256 清单，不再下载 Wcoom 的预编译 v1.0.13 二进制。RootRuntime 将三个可执行文件一并原子安装。

## 服务控制模型

服务启动/停止不是 App 自己 fork Core，而是调用随 APK 部署的同版本 `boxctl`。自动网络识别由 `boxctl` 内置的独立常驻 Supervisor worker 负责，不安装第二个守护二进制。Supervisor 在 Core 停止时继续运行，负责监听网络、保留 Wi-Fi 身份、决策和调用统一生命周期接口：

- 状态：`boxctl --home ... --core honk --bin-path ... --config ... status`
- 直接启动：`boxctl --home ... --core honk --bin-path ... --config ... up ebpf`（仅用于不需要 Wi-Fi 自动策略接管的诊断场景）
- App 手动启动：服务控制开启时使用 `boxctl up ebpf` 绕过当前 Wi-Fi 自动动作，再确保 monitor worker 运行；服务控制关闭时使用 `boxctl boot`。手动停止始终调用 `boxctl down`，不会被当前网络状态立即反向覆盖
- 停止：`boxctl --home ... --core honk --bin-path ... --config ... down`
- 开机/自动策略：`boxctl --home ... --core honk --bin-path ... --config ... boot`

`boxctl boot` 先按当前 Wi-Fi 状态应用策略，再启动内部 Supervisor worker。worker 启动时会显式继承父进程的 `--home`、`--db`、`--core`、`--bin-path`、`--config` 和 `--mode`，避免后台进程丢失 App 传入的运行时覆盖项。它通过 Route Netlink 监听网络变化，600ms 静默防抖（最多 2 秒），并每秒轮询一次作为 Android 厂商网络事件缺失时的兜底；监听异常时重试；优先用 `cmd wifi status` 识别 Wi-Fi，备用 `getprop`、`ip`、`iw`、`iwconfig`，支持 `wlan` / `swlan`。若 Android 直接从 Wi-Fi A 切换到 B 而没有上报中间断开状态，Supervisor 根据上一次已连接快照合成 A 断开，再处理 B 连接；SSID 不变但 BSSID 变化也会识别为 AP 切换。Wi-Fi 断开时，如果 Android 已清空 SSID/BSSID，Supervisor 从上一次已连接状态恢复网络身份后再匹配断开规则。当前策略由用户在“服务”页配置两组配对规则：规则一为匹配网络断开时启动、连接时停止；规则二为匹配网络断开时停止、连接时启动。每组独立启用/停用并维护 SSID/BSSID 条件。旧版四组规则升级时，以断开侧匹配条件作为对应配对规则的迁移来源。SSID 与 BSSID 同时填写时按 AND 关系匹配；某个条件列表留空表示不限制该维度，两项均为空表示匹配任意网络。同一网络事件同时命中启动和停止规则时，停止优先。App 安装 `/data/adb/service.d/90-honk-only.sh`，开机完成后执行 `boxctl boot`。

自动启动与停止统一经过 boxctl 生命周期入口；启动后额外复核 Core PID 是否真实进入运行状态，失败则记录错误并由 Supervisor 后续重试。它沿用 boxctl 已有的 PID 检查、旧进程清理、配置检查、启动存活探测和停止回收流程。App 层串行执行 Root 操作，防止连续点击并发触发服务生命周期。首页只保留手动启停；手动启动走 `boot` 并遵守网络策略，停止走 `down`。`up` 不用于首页按钮，因为它会直接启动 Core，可能在 Wi-Fi 已连接时破坏 Wi-Fi 直连策略。`global.data_dir` 在部署/保存配置后原子统一为 `/data/adb/honk-only/honk/data`，与 boxctl 在 `service/command.rs` 中实际传给 Honk 的 `-d` 参数一致。AsteriskBOX 的模块化 Root 生命周期、状态快照和操作串行化作为设计参考；没有复制其 Sing-box 数据面，也没有把其守护进程与 Honk 的 boxctl 生命周期叠加。

## 运行目录

```text
/data/adb/honk-only/
├── bin/
│   ├── honk-core
│   ├── honk -> honk-core  # boxctl 的进程身份校验入口
│   └── boxctl
├── config.dae
├── config.dae.bak
├── honk/
│   ├── config.dae -> ../config.dae  # boxctl monitor 的配置查找路径
│   └── data/  # 与 honk-core 的 -d 参数一致
└── run/
    └── *.log
```

首次启动部署运行文件时仅在 `config.dae` 不存在时安装示例配置；之后更新 App 不覆盖用户配置。boxctl 的常规启动命令可通过 `--config` 指向根目录配置，但内置 Wi-Fi monitor 按数据库 `config_name` 在 `$HOME/honk/` 下查找源配置，因此部署时创建 `honk/config.dae -> ../config.dae` 软链接，统一指向唯一配置文件。若发现旧的实体文件，会先保留为 `config.dae.legacy.bak`。保存配置前保留一份 `config.dae.bak`。二进制通过临时文件 + rename 原子替换。升级时会检查 `/proc/*/cmdline`，只停止 argv[0] 精确指向本模块旧路径 `/data/adb/honk-only/bin/honk-core` 的进程；不会触碰旧 Honk4Magisk 目录或其他 Honk 实例。App 打开时不再调用 `boxctl down` 或 `boxctl boot`，也不扫描并终止已有 Core；仅在服务控制开启时执行 `boxctl monitor restart`，由后台监控在后续 Wi-Fi 事件触发规则。设备重启时的开机脚本仍按既定策略执行 `boxctl boot`。


## 首次数据库初始化

首次部署后，App 先让 boxctl 执行自身 schema migration，再将 `box.db`（含 WAL/SHM sidecar）复制到 App 私有目录，通过 Android SQLite 补齐缺失的 `runtime_profile.id=1` 与 `cnip_settings.id=1` 默认记录。Mihomo 兼容字段固定为 `disable`（不代表集成 Mihomo Core），DNS 劫持模式只使用 boxctl 支持的合法值；网络策略默认启用第一组配对规则（Wi-Fi 连接停止、断开启动）；两组配对规则的 SSID/BSSID 条件保存在 `network_match_conditions`，由 boxctl monitor 读取。仅在 Core 未运行时替换数据库，原数据库备份保留为 `box.db.profile-init.bak`。状态刷新本身仍然只读。


## Honk Core 路径与状态展示

`honk-core` 启动时由 boxctl 使用 `/data/adb/honk-only/honk/data` 作为 `-d` 参数的目录，因此 `config.dae` 中的 `global.data_dir` 也必须指向同一路径。App 会将 `global.data_dir` 统一设置为 `/data/adb/honk-only/honk/data`，与 boxctl 实际传入的 `-d` 参数保持一致。旧数据目录不会被删除。boxctl 的服务进程身份校验以 `honk` 为可执行文件名，安装时创建 `bin/honk -> honk-core` 并且所有 `--bin-path` 都必须指向该软链接；若直接传入 `honk-core`，boxctl 会因 `/proc` 中的进程名不匹配而误判 Core 未运行；APK 仍只携带一个 Honk Core 文件。首页状态输出仅保留 Honk 相关字段，不显示通用 TUN、Fake-IP 或其他代理核心字段。


### 核心状态读取

服务状态页使用 `boxctl service status` 输出的 `HONK_CORE_STATE=RUNNING/STOPPED` 机器可读标记判断 Core 状态，不再从包含运行模式、监控状态等内容的普通 `Status:` 文本做模糊匹配。没有标记或 Root 命令失败时显示“状态未知/读取失败”，不猜测运行状态。
