# 构建与安装

## GitHub Actions（唯一自动化入口）

工作流仅配置 `workflow_dispatch`，不会因 push、PR 或修改 YAML 自动构建。

1. 打开仓库 **Actions**。
2. 选择 **Build Honk Color APK**。
3. 点击 **Run workflow**。
4. 等待源码检出、Rust 交叉编译、Doona 构建、Gradle 构建、APK 校验及 Artifact 上传全部成功。
5. 在该次运行的 Artifacts 下载 `Honk-Color-1.0.0-arm64-debug`。

## 编译链

- Honk 源码子模块：`zhongluo3543/honk-android`，固定提交 `df5b36c7152a332766fe66657e0a724e2029540f`。
- Honk Core：Rust 1.100.0 + `aarch64-unknown-linux-musl`，由 Fork 根目录 `build.sh` 编译。
- boxctl / boxbpf：Rust 1.99.1 + `aarch64-unknown-linux-musl`，由 Fork 根目录 `build-boxctl.sh` 编译。
- 交叉编译器：Fork 自带 `toolchain/` 包装器，使用 Zig 0.16.0 与 llvm-ar-18。
- eBPF 构建：nightly Rust source、llvm-tools 与 bpf-linker；eBPF 对象缓存按源码、依赖 manifest、独立 Cargo.lock 和 BPF linker 配置内容指纹失效。
- Doona：Node.js 22 + pnpm，构建后由 Core 以内嵌 Native UI 方式提供。
- Android：Java 17、Gradle 8.13、SDK Platform 36 / Build Tools 36.0.0。

## APK 内置文件

`assets/runtime/` 包含 `honk-core`、`boxctl`、`boxbpf`、`config.example.dae` 和 `SHA256SUMS`。RootRuntime 将三个可执行文件原子安装到 `/data/adb/honk-only/bin/`，并建立 `honk -> honk-core` 入口供 boxctl 的进程身份检查。App 不直接启动第二个 Core 进程。

## 本地构建

先安装与 CI 相同版本的 Rust、nightly rust-src、llvm-tools、bpf-linker、Zig 0.16.0、clang/LLVM 18、cmake、Node.js 22、pnpm、Java 17 和 Android SDK，然后执行：

```bash
git clone --recurse-submodules https://github.com/zhongluo3543/Honk-Android-App.git
cd Honk-Android-App
bash scripts/build-local.sh
```

本地构建与 CI 共用 `scripts/build-runtime.sh`、`scripts/fetch-runtime.sh` 和 `scripts/verify-apk.sh`。

## APK 说明

当前产物为 Android Gradle Debug variant（可直接安装，带调试签名），不是用户自有密钥签名的正式 Release 包。正式发行版需使用稳定 keystore；密钥不得提交到 Git。
