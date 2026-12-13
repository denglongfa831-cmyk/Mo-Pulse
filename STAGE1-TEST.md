# MONEX Pulse 0.1.0 · 第一阶段验证

## 构建与静态验证

- JDK 21、Gradle 9.4.1、AGP 9.2.1、Android SDK 37.0 和 Build-Tools 37.0.0。ARM64 验收构建、R8 和资源裁剪均通过。
- `:app:testDebugUnitTest` 的 3 个读数测试通过，覆盖初始值与覆盖值区分、错误输入和刷新率格式化。
- `:app:lintAcceptance` 为 0 错误、9 警告、1 提示。警告包括依赖更新提示、ARM64 定向构建、备份配置和 Compose/KTX 风格建议。
- APK 经 `aapt`、`apksigner` 和 `zipalign` 验证，包名 `com.moqiu.monex.pulse`，版本 0.1.0（1），minSdk 30，targetSdk 37，仅含 `arm64-v8a`，使用本地调试证书签名，通过 16 KB APK 对齐校验。
- 校验安装包内 12 个实际运行时依赖项目的清单、所有链接所需的许可证文本与 NOTICE 资产。
- APK 路径为 `/workspace/shared/downloads/MONEX-Pulse-0.1.0-arm64.apk`。
- SHA-256 为 `f48d377fddfdc5f2495257d1abbca1c7122a6d9e04c910dc9075f6d6771189d0`。

## Android 17 测试环境

当前 Cloud 主机为 x86_64，未提供 KVM 和物理 GPU。Android 17（API 37）官方系统镜像可以启动至 ADB 并报告显示参数，但软件模拟时系统 watchdog 在开机完成前重启系统服务，包管理器拒绝安装。该环境未产生 Android 17 应用启动或渲染的通过记录。

## 真机待验项

- 在 ColorOS 17 / Android 17 ARM64 设备安装验收 APK，核对首次使用、四页导航、横竖屏、全面屏手势、状态栏和深浅色切换。
- 对照系统显示设置及电池数据，确认原始与逻辑参数的显示。检查大字号与平板布局。
- 在真机滚动列表，观察悬浮导航栏取样内容、边缘折射和色散的变化，以及连续使用时的流畅度和功耗。
- 使用实际 Root 管理器、ADB 启动的 Shizuku，验证授予、拒绝、撤销与服务断开的状态变化。Android 11/12 验证兼容材质。

## Android 13 运行验证

Android 13（API 33）官方 x86_64 软件模拟器成功安装同源码的 x86_64 验收变体。系统日志记录了 MainActivity 启动和恢复，截图确认欢迎页绘制了品牌、作者、工作模式选项及开始按钮。

模拟器系统界面和媒体服务反复无响应，阻断了完整的交互自动化。在该环境未获得导航、主题切换、动态折射、平板布局及 Root/Shizuku 授权的完整通过记录。
