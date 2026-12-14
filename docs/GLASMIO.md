# MoPulse 的 Glasmio 集成

本次以 MoPulse main 的 3625f460bf8b12f9cf463ff4c0e1166d7a232f09 为基线。对照 [Glasmio](https://github.com/NEORUAA/Glasmio)、[组件](https://github.com/NEORUAA/Glasmio/blob/main/docs/components.md)、[迁移指南](https://github.com/NEORUAA/Glasmio/blob/main/MIGRATION.md) 及 [v0.1.6 Sample](https://github.com/NEORUAA/Glasmio/tree/v0.1.6/sample)。下载时上游 main 为 8229e07。生产 API 依据 [v0.1.6](https://github.com/NEORUAA/Glasmio/tree/611819ef9d62a65ebe7cff01275d234a450bf958)。上游主干和版本标签均做了源码扫描，重点核对组件实现和示例调用。未逐行人工审阅全部上游源码。

## 依赖与许可

保留仓库原有本地 Maven 仓库、独占 group 过滤和 app/gradle.lockfile。直接依赖 scaffold、preference，传递引入 core、ui、glass、icons，六个模块均为 0.1.6。迁移指南的早期版本示例不参与构建。无需同时引入源码模块。构建基线使用 Gradle 9.4.1、AGP 9.2.1、Kotlin 2.4.10、SDK 37.1 和 Build Tools 37.0.0。AGP 声明测试至 SDK 37.0，保留该警告。

使用 tools/prepare-glasmio.py 在独立临时目录重新获取 Maven Central 文件。六个原始 AAR 均通过脚本中固定的 SHA-256 检查。icons、ui 按既有规则去除另行授权的 Apple 素材，重新生成的 AAR 与 POM 和仓库对应目录逐字节一致。保留上游 Apache-2.0、第三方声明、Kyant Shapes、Glasmio 原生菜单库和项目图标解析器。应用内详情来自 assets/opensource。上游自身包含的 AndroidLiquidGlass 来源声明仍保留。

## 图层关系

1. Design.kt 的 GlasmioTheme 绑定系统或用户深浅色选择和系统蓝 #007AFF。默认开启，沿用用户主动降低透明度的偏好。硬件加速不可用时通过 GlassAppearance 请求官方降级，折射能力判断由库处理。
2. GlasmioBackdropHost 的 sampledContent 仅绘制静态壁纸，overlayContent 放置内容与控件。页内 GlassSurface 和内联材质读取场景。分段、滑块和开关由官方实现内部的控件透镜处理。分段组件静止时显示官方浅色或深色指示器，按压与拖动时启用被抬起的标签层和折射。这是上游 v0.1.6 的行为。
3. GlasmioNavigationScaffold 记录页面。底栏和弹窗由 rememberSharedGlassBackdrop 合并场景与页面。页内组件不读取包含自身的页面。页面标题、返回与操作由 GlasmioPinnedPage 负责，Scaffold 不重复显示标题。固定背景也通过 backgroundBrush 绘入页内捕获层，详见 [UI 走查](UI-REVIEW.md)。r12 由 AndroidX PredictiveBackHandler 处理返回，主标签共用一个 GlasmioNavigationScaffold，紧凑进度绑定主标签滚动状态。每个参与过渡的页面单独持有 GlasmioBackdropHost。详见 [预测性返回](PREDICTIVE-BACK-r12.md)。
4. 全屏报告的 Compose Dialog 负责独立窗口，内部重新建立 Host、页面捕获与 GlasmioPinnedPage。快捷控制只采样本窗口内容。跨应用悬浮读数保持原生 View 绘制与用户指定背景，不捕获游戏画面。系统磁贴、通知、静态导出图、曲线、文字、色样均不充当玻璃表面。

详见 [第六阶段覆盖与验收](STAGE6-GLASS.md)。

## 无线调试界面

沿用 0.1.6、原有背景捕获与光学配置。首次选择和设置复用 ModeOptions、DisplayCard 与 GlasmioPreferenceEntry。AdbPanel 通过 Panel 调用 GlassSurface，通过 Action 调用 GlasmioButton。配对弹窗使用 DisplayModal 对应的 GlasmioAlertDialog，端口及配对码使用 ReportField 对应的 GlasmioEditableText。刷新率继续用原 DisplaySegmentedTrack。系统 RemoteInput 通知由系统绘制。上述为源码调用关系，仍需在设备上检查折射、拖动、深浅色及输入法遮挡。
