# 验收清单

## 构建时自动检查

- [ ] API 37 / Android SDK 37 的 Gradle 构建成功（AGP 9.1.1、Gradle 9.3.1）
- [ ] APK 工作流不访问 Core 仓库、不下载 Core、不编译 Rust
- [ ] APK 中不包含 honk-core、boxctl、boxbpf 等运行时二进制
- [ ] APK applicationId 为 `com.honk.color`
- [ ] APK zipalign 与 apksigner 校验成功
- [ ] SHA256SUMS 生成并与 APK 一同上传
- [ ] 功能分支仅产出 Debug 审阅 artifact，不获取发布密钥、不创建正式 Release

## 安装后运行时导入检查

- [ ] 配置页提供在线导入和本地 ZIP 导入
- [ ] 在线导入获取 Core 最新稳定 Release 的五项资产
- [ ] Core Release 提供 `honk-android-runtime-arm64.zip` 本地导入包
- [ ] 本地 ZIP 解包后校验 SHA-256
- [ ] honk-core、boxctl、boxbpf 均验证为 ELF64 little-endian AArch64
- [ ] 校验失败时不替换已安装 Core
- [ ] 导入成功后部署至 `/data/adb/honk-only`
- [ ] 运行时导入/更新不覆盖已有 `config.dae`
- [ ] Core 更新不会自动重启正在运行的服务

## 真机验收（PLZ110 / Android 17 / KernelSU）

> API 37 的成功构建不代表 Android 17 真机验证已通过；设备验收仍待执行。

- [ ] 首次打开时 KernelSU 授予 Root，运行文件部署到 `/data/adb/honk-only`
- [ ] Honk Core、boxctl、boxbpf 均正确安装且具有执行权限
- [ ] 已有 `config.dae` 不被覆盖；新安装生成示例配置
- [ ] 配置页可从系统文件选择器导入 `.dae`，并可编辑、导出
- [ ] 配置校检调用内置 Honk Core `-t`；失败时现有配置保持不变
- [ ] 修改配置保存后生成 `config.dae.bak`
- [ ] 配置保存后强制 `native_api.config_write=false`，Core 以 `store=file` 运行，不自动升级 DB 模式
- [ ] Core 进程名分别为 `honk` 或 `honk-core` 时均能识别为运行中并执行重载
- [ ] Core 运行中连续修改两次配置（含检查间隔、WAN 接口或 geodata URL 等需重启项），每次保存均重启并核验新 PID、新 generation 与最新活动内容
- [ ] `boxctl` 运行配置路径为 `run/state/config/startup-config.dae` 时，进程路径核验仍通过；保存失败会恢复旧配置并重启
- [ ] Native API 不可用或未进入文件模式时运行中保存返回明确失败，不伪报活动配置已更新
- [ ] 首次启动后修改配置文件并重启仍能生效，不会因 DB import 的 `listener_settings_changed` 或 `restart-required` 被拒绝
- [ ] 保存配置时不再自动添加 WebRTC 策略组或 STUN/TURN 路由规则，也不因缺少这些规则而拒绝校检或保存
- [ ] 旧版本自动注入的 `HONK_COLOR_WEBRTC_GUARD` 与默认 `WebRTC` 策略组会被清理，用户自定义规则保持不变
- [ ] 状态页显示 Native API、配置存储、generation、datapath 与 routing 状态（不再显示 WebRTC 守卫）
- [ ] 系统代理/VPN 开启时 Clash `/traffic` 仍通过本机回环读取，不误报核心断联
- [ ] 保存 Wi-Fi 规则前 monitor/Core 停止，保存后按原状态恢复；Core 运行中不直接覆盖 `box.db`
- [ ] 示例配置未替换时，启动按钮给出提示而不是启动空节点配置
- [ ] 配置完成后启动 eBPF 模式，状态能显示真实 PID / 运行状态
- [ ] 首页状态详情默认折叠，展开时只显示简要状态
- [ ] Clash API `/traffic` 可在首页更新上下行速率与趋势曲线
- [ ] 连续点击启动不会产生重复 honk-core 进程
- [ ] 停止后 Core 进程与 eBPF/路由规则按 boxctl 流程回收
- [ ] Doona 在 Core 运行时打开 `127.0.0.1:9527/ui/`
- [ ] 日志页能读取运行目录日志
- [ ] Android Private DNS 保持用户原设置；App 不请求修改权限
- [ ] 服务页不再重复显示 Core 运行状态，仅显示 Wi-Fi 自动控制与触发规则
- [ ] 首页完整显示 Core 状态、手动启停、刷新和实时流量
- [ ] 服务页规则状态摘要与未保存修改操作条正常显示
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
- [ ] 日志页支持级别筛选、关键字搜索、暂停刷新、自动滚动、分享与导出
- [ ] 首页 IPv6 WebRTC 防护卡片显示 ULA/NAT66/接口状态，可开关防护标记
- [ ] 首页节点与策略卡片显示当前链路，可切换策略组/节点并测速
- [ ] 首页常驻状态通知可开关，通知显示运行状态与当前节点
- [ ] 配置编辑器显示行号与语法高亮，可搜索、打码敏感字段，保存前显示差异摘要
- [ ] 配置历史版本可载入编辑区并删除
- [ ] 检测页显示 Root、运行文件、Core、eBPF、Native API、配置校检、IPv6 防护与节点检查
- [ ] 快捷设置磁贴可显示状态并一键启停 Core
- [ ] 长按应用图标可启动、停止、重启 Core 或打开配置
- [ ] 服务页显示当前 Wi-Fi 匹配预览与最近服务记录
- [ ] 自动启动执行后复核 Core PID；启动失败记录原因且不把失败误报为成功
- [ ] 不包含独立 honk-wifid 守护进程或共享网络控制

真机项目未通过前，不能把以上项目标记为已验证。CI 成功仅证明 APK 可构建及打包内容符合预期。
