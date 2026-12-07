# Release 与签名

当前自动化产物为 Debug variant，使用 Android Gradle Debug 签名，仅用于测试安装。

正式 Release 签名必须使用稳定、由仓库所有者保管的 keystore。密钥不得提交到 Git。配置时应将 keystore 文件与密码分别放入 GitHub Actions Secrets，并在 workflow 中通过受保护的环境变量读取。没有固定签名密钥时不生成冒充正式发行版的 Release APK。

每个产物必须附带 SHA-256。升级安装前需保证签名证书与设备上已安装版本一致；包名固定为 `com.honk.color`。
