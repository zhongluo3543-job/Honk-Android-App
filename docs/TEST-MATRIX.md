# 验收清单

## 构建时自动检查

- [ ] Honk Core / boxctl / DAE 模板下载成功且 SHA-256 匹配
- [ ] 两个 ELF 均为 ELF64 AArch64（必须匹配，不只是打印信息）
- [ ] Gradle 使用固定 Java / Gradle / Android SDK 版本构建成功
- [ ] APK applicationId 为 `com.honk.color`
- [ ] APK 解包后的 Core、boxctl、DAE 模板哈希与发布资产一致
- [ ] APK zipalign 与 apksigner 校验成功
- [ ] SHA256SUMS 生成并与 APK 一同上传

## 真机验收（PLZ110 / Android 17 / KernelSU）

- [ ] 首次打开时 KernelSU 授予 Root，运行文件部署到 `/data/adb/honk-only`
- [ ] 已有 `config.dae` 不被覆盖；新安装生成示例配置
- [ ] 修改配置保存后生成 `config.dae.bak`
- [ ] 示例配置未替换时，启动按钮给出提示而不是启动空节点配置
- [ ] 配置完成后启动 eBPF 模式，状态能显示真实 PID / 运行状态
- [ ] 连续点击启动不会产生重复 honk-core 进程
- [ ] 停止后 Core 进程与 eBPF/路由规则按 boxctl 流程回收
- [ ] Doona 在 Core 运行时打开 `127.0.0.1:9527/ui/`
- [ ] 日志页能读取运行目录日志
- [ ] Android Private DNS 保持用户原设置；App 不请求修改权限
- [ ] Wi-Fi 匹配与共享网络 UI 不存在

真机项目未通过前，不能把以上项目标记为已验证。CI 成功仅证明 APK 可构建及打包内容符合预期。
