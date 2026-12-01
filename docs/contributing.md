# 代码贡献指南

提交变更前请在 Issue 中说明问题和预期行为。涉及电视遥控交互时，记录设备、Android 版本、按键步骤和预期结果；请勿提交服务器地址、账号、媒体 URL、访问令牌或未脱敏日志。

本地与 Docker 构建环境见 [开发环境](development.md)，快速命令见 [README](../README.md)。统一使用仓库自带的 Gradle Wrapper。变更后运行相关模块测试，并运行 `testDebugUnitTest :app:lintDebug :app:assembleDebug`。播放器改动还应说明真实设备验证范围；单元测试不等同于实机解码验证。

遵循 `.editorconfig`，使用共享设计系统与焦点组件。不要提交 SDK 本机配置、签名密钥、APK、临时测试数据或私人截图。引入第三方代码、字体或二进制时，同步记录来源、版本和许可，不得以项目许可证重新授权。

开发步骤随代码同步更新，过期文档直接删除；验证记录应说明实际命令、源码提交、结果与设备范围。文档入口见 [文档索引](README.md)，目录清理规则见 [工作区维护](workspace-maintenance.md)。
