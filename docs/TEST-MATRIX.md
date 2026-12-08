# 验收清单

## 构建时自动检查

- [ ] Honk Fork 子模块提交与固定 SHA 一致，remote 指向 `zhongluo3543/honk-android`
- [ ] Fork 源码成功编译 Honk Core、boxctl 与 boxbpf
- [ ] 三个 ELF 均为 ELF64 AArch64
- [ ] APK 内置二进制与 DAE 模板 SHA-256 清单匹配
- [ ] Gradle 使用固定 Java / Gradle / Android SDK 版本构建成功
- [ ] APK applicationId 为 `com.honk.color`
- [ ] APK zipalign 与 apksigner 校验成功
- [ ] SHA256SUMS 生成并与 APK 一同上传

## 真机验收（PLZ110 / Android 17 / KernelSU）

- [ ] 首次打开时 KernelSU 授予 Root，运行文件部署到 `/data/adb/honk-only`
- [ ] Honk Core、boxctl、boxbpf 均正确安装且具有执行权限
- [ ] 已有 `config.dae` 不被覆盖；新安装生成示例配置
- [ ] 配置页可从系统文件选择器导入 `.dae`，并可编辑、导出
- [ ] 配置校检调用内置 Honk Core `-t`；失败时现有配置保持不变
- [ ] 修改配置保存后生成 `config.dae.bak`
- [ ] 示例配置未替换时，启动按钮给出提示而不是启动空节点配置
- [ ] 配置完成后启动 eBPF 模式，状态能显示真实 PID / 运行状态
- [ ] 首页状态详情默认折叠，展开时只显示简要状态
- [ ] Clash API `/traffic` 可在首页更新上下行速率与趋势曲线
- [ ] 连续点击启动不会产生重复 honk-core 进程
- [ ] 停止后 Core 进程与 eBPF/路由规则按 boxctl 流程回收
- [ ] Doona 在 Core 运行时打开 `127.0.0.1:9527/ui/`
- [ ] 日志页能读取运行目录日志
- [ ] Android Private DNS 保持用户原设置；App 不请求修改权限
- [ ] 服务页显示核心运行状态、策略开关，并可启用/停用服务控制
- [ ] 两组配对 Wi-Fi 规则分别可启用/停用并保存 SSID/BSSID 多值条件
- [ ] 规则一为匹配网络断开启动、连接停止；规则二为匹配网络断开停止、连接启动
- [ ] SSID 与 BSSID 同时填写时按 AND 匹配，单项留空时不限制该维度，两项留空时匹配任意网络
- [ ] 同一事件同时命中启动和停止规则时，停止优先
- [ ] 修改规则后 boxctl monitor restart 重新加载并按新规则执行
- [ ] Core 停止时 Supervisor 仍保持运行，并可响应后续 Wi-Fi 启动事件
- [ ] 后台 Supervisor 继承父进程的 --home/--db/--core/--bin-path/--config/--mode 参数
- [ ] Wi-Fi 断开时 Android 清空 SSID/BSSID，仍能按上一次连接身份匹配断开规则
- [ ] Wi-Fi A 直接切换到 B 且没有中间断开事件时，仍按 A 断开、B 连接顺序执行两次策略
- [ ] 服务控制开启时，手动启动和停止按钮仍可用
- [ ] Doona 右上角按钮可打开面板外部地址
- [ ] 日志页可在 Core、服务、监控、启动日志之间切换
- [ ] 自动启动执行后复核 Core PID；启动失败记录原因且不把失败误报为成功
- [ ] 不包含独立 honk-wifid 守护进程或共享网络控制

真机项目未通过前，不能把以上项目标记为已验证。CI 成功仅证明 APK 可构建及打包内容符合预期。
