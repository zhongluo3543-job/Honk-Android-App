# Honk Color Android

Android 端 Honk Root 控制应用，包名固定为 `com.honk.color`。

## 功能

- 内置从本仓库关联的 Core Release 下载并校验的 ARM64 Honk Core、boxctl 和 boxbpf。
- 首次启动部署到 `/data/adb/honk-only`，原子更新二进制，不覆盖已有配置。
- 使用 boxctl 统一管理状态、启动、停止和 Wi-Fi 自动策略。
- DAE 配置导入/导出、文本编辑、Honk Core 校检。
- 首页状态简化、实时流量趋势、运行日志和 Doona 面板。
- 服务页提供手动启停及两组配对 Wi-Fi 触发规则。
- 不修改 Android Private DNS。

## 双仓库构建

- Core：`zhongluo3543/honk-android` 的 `core-release-pipeline`，负责同步上游、Android 适配、Core 编译和 Core Release。
- APK：本仓库 `apk-release-pipeline`，只下载 Core Release，不编译 Core；APK 构建成功后上传 GitHub Release。

APK 运行时必须来自 Core 仓库最新稳定 Release，下载脚本验证 SHA-256 和 ARM64 ELF。Core Release 缺失或校验失败时，APK 构建失败关闭。

## 构建

GitHub → Actions → **Build Honk Color APK** → **Run workflow**。构建产物同时上传 Actions Artifact 和 GitHub Release。当前 Release 使用 Debug 签名，尚非正式生产签名版本。

详见 `docs/ARCHITECTURE.md`、`docs/BUILD.md` 和 `docs/TEST-MATRIX.md`。
