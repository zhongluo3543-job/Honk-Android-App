# Honk Color 工程架构

## 目标与边界

- Android applicationId 固定为 `com.honk.color`。
- APK 内置 ARM64 `honk-core`、匹配版本的 `boxctl` 和示例 DAE 配置；不要求用户单独安装 Core。
- Core 工作目录固定为 `/data/adb/honk-only`，与旧的 Honk4Magisk 路径分开。
- Doona 是 Honk Core 内嵌的 Native UI，通过 `http://127.0.0.1:9527/ui/` 访问，不再单独打包一套 Web 面板。
- App 不提供 Wi-Fi 匹配、SSID/BSSID 匹配或共享网络控制界面。
- 不修改 Android Private DNS。
- `boxctl` 是 Core 生命周期与路由规则的唯一管理者；App 不直接启动第二个 honk-core 进程，也不额外创建另一个守护进程，避免重复核心进程。

## 组件职责

| 路径 | 职责 |
|---|---|
| `app/` | Compose Material 3 UI、配置/日志页面、Doona WebView、Root 命令入口 |
| `app/src/main/java/com/honk/color/RootRuntime.kt` | Root 运行文件部署、原子替换、配置备份、状态/启停/日志 |
| `app/src/main/java/com/honk/color/service/HonkServiceController.kt` | Mutex 串行化 Root 操作，统一 App 服务入口，不创建额外守护进程 |
| `upstream/honk-android/` | 固定到 Honk Android v1.0.13 对应上游提交，包含 Honk Core、BoxProxy Rust 后端、boxctl、Doona 嵌入式资源与构建说明 |
| `scripts/` | 本地构建前检查与工程完整性检查 |
| `.github/workflows/` | 手动触发 APK 构建、校验 ARM64 ELF、校验 applicationId、上传 APK 和 SHA256 |
| `docs/` | 架构、构建、测试与发布说明 |

## 服务控制模型

服务启动/停止不是 App 自己 fork Core，而是调用随 APK 部署的同版本 `boxctl`：

- 状态：`boxctl --home ... --core honk --bin-path ... --config ... status`
- 启动：`boxctl --home ... --core honk --bin-path ... --config ... up ebpf`
- 停止：`boxctl --home ... --core honk --bin-path ... --config ... down`

这沿用 boxctl 已有的 PID 检查、旧进程清理、配置检查、启动存活探测和停止回收流程。App 层串行执行 Root 操作，防止连续点击并发触发服务生命周期。AsteriskBOX 的模块化 Root 生命周期、状态快照和操作串行化作为设计参考；没有复制其 Sing-box 数据面，也没有把其守护进程与 Honk 的 boxctl 生命周期叠加。

## 运行目录

```text
/data/adb/honk-only/
├── bin/
│   ├── honk-core
│   └── boxctl
├── config.dae
├── config.dae.bak
├── data/
└── run/
    └── *.log
```

首次启动部署运行文件时仅在 `config.dae` 不存在时安装示例配置；之后更新 App 不覆盖用户配置。保存配置前保留一份 `config.dae.bak`。二进制通过临时文件 + rename 原子替换。


## 首次数据库初始化

首次部署后，App 先让 boxctl 执行自身 schema migration，再将 `box.db`（含 WAL/SHM sidecar）复制到 App 私有目录，通过 Android SQLite 补齐缺失的 `runtime_profile.id=1` 与 `cnip_settings.id=1` 默认记录。仅在记录缺失时插入，不覆盖已有行；修改后的数据库先备份为 `box.db.profile-init.bak`，确认 Honk Core 未运行后再原子替换。状态刷新本身仍然只读。
