# MoPulse 1.000 r12 · 预测性返回

MoQiu · com.moqiu.monex.pulse · versionCode 25 · minSdk 33 · targetSdk 37 · ARM64

## 定位

从本工作区 r11 源码继续开发。Manifest 已开启 enableOnBackInvokedCallback，依赖已包含 Activity Compose 1.13.0。r11 使用 Glasmio 的 Navigation 3 显示容器，没有单独的 Navigation Compose NavHost。

- r11 中 GlasmioNavigationScaffold 的 groupedBackground 与 GlasmioPinnedPage 的背景均透明，壁纸在路由切换层外。两个页面同时挂载时，前景页卡片之间没有自己的遮挡层。玻璃采样与透明的窗口合成是两个问题，调节玻璃强度无法补齐页面遮挡。
- Glasmio 0.1.6 的 GlasmioNavDisplay 同时提供系统事件接入和本地 swipe 识别，并主动协调归属。没有证据证明它在真机重复出栈。MoPulse 所需的双侧方向、遮挡边界、预览与确认时机在同一层管理更容易验证。r12 移除该显示容器的调用，避免在其既有 NavigationBackHandler 和转场外再叠加一个处理器。
- 旧底栏按已提交的 route 显隐，无法随父页预览同步恢复。对比页打开全屏曲线或图片时会提前返回，移除下层窗口。取消后重建下层窗口可能导致位置变化。
- 以上为源码分析，不能替代原问题的设备逐帧定位。

## 事件、空间与生命周期

SpatialBack.kt 的 PageBackHandler 使用 AndroidX PredictiveBackHandler。主页面根据同一条父链计算目标与最终返回位置。桌面入口、首启、显示安全事务和全局底部弹窗期间禁用页面处理器。浮层使用各自窗口的返回分发。普通按钮与三键导航在没有进度事件时，从起点进入同一确认弹簧。Android 13 不提供连续进度。Android 14 及以上按系统发出的 progress 和 swipeEdge 更新。系统桌面动画还取决于系统设置，Android 13/14 可能需要开发者选项。

1. 一次事务冻结当前页和直接上级。只挂载这两页，持有者按路由键保留可保存状态，滚动状态每页独立。手指移动只写入进度与方向，graphicsLayer 读取位置、缩放、圆角、阴影，绘制阶段更新下层遮罩。
2. 手势最大预览位移为窗口宽度的 32%，左右镜像，前景比例从 1 到 0.90，圆角从 0 到 28 dp。下层从 1.045 倍恢复，遮罩从 18% 逐步消退。前景全程保持不透明底色。移动时阻止对两层的额外触摸。
3. 取消由独立于系统事件流的组合协程驱动回位，不出栈。确认后弹簧继续到屏幕外，复查当前路由与父页，再提交一次。事务编号使旧回调失效。根页面无父项时不接管系统返回。
4. 每页的 PageLayer 裁剪包含壁纸、GlasmioBackdropHost、PinnedPage、标题和内容。PageBackdrop 在页面内部创建壁纸和内容捕获层，玻璃只读取页内场景，浮层读取独立合成源。整页共同变换，不手算采样坐标。退出后移除相应 key，释放组合持有的图层。没有修改着色器和控件的原生动画。
5. 主标签共享一个 GlasmioNavigationScaffold 和一个 GlasmioNavigationBar。底栏采样范围限定到主页面组，子页面在其上方运动。主标签互返只移动内容，底栏保留原生选中、紧凑进度、安全区域及手势边距。全局浮层只在需要时捕获整个舞台。
6. 全屏报告在各自 Dialog 内使用同一个处理器和图层，取消窗口自带的二次进出动画。对比、全屏曲线、图片设置与图片预览保留下层窗口。普通菜单、确认框、输入与底部面板继续由 Glasmio 关闭。分辨率和 DPI 编辑沿用显示页、方案页及其原有浮层，没有虚构额外路由。
7. 后方预览不触发历史恢复、对比选择消费以及悬浮授权返回后的启用操作。页面释放没有新增停止监测或记录的调用。

## 复核依据

- [Android Compose 预测性返回设置](https://developer.android.com/develop/ui/compose/system/predictive-back-setup)
- [Android 自定义返回处理与兼容性](https://developer.android.com/guide/navigation/custom-back/predictive-back-gesture)
- [Glasmio 0.1.6 导航源码](https://github.com/NEORUAA/Glasmio/tree/v0.1.6/glasmio-scaffold/src/main/java/io/github/neoruaa/glasmio/scaffold/navigation)
- [Glasmio 背景采样约定](https://github.com/NEORUAA/Glasmio/blob/v0.1.6/docs/backdrop.md)

## 专项验收方法

运行 ./gradlew :app:assembleAcceptance :app:lintAcceptance :app:testDebugUnitTest。主机测试验证实际 PageMotion 状态和 PagePose 几何。60、90、120、144 个进度采样点仅用于检查曲线，不代表对应刷新率下的手机性能。

tools/verify-predictive-back.py 可在已完成首启的专用手势导航设备上尝试左右慢滑、反向取消、快滑和桌面返回并保存录像、UI 层级。脚本按实际节点做检查，系统是否接受合成事件须结合画面确认。还需人工逐帧检查半程和接近完成后取消、连续多级返回、不同输入法、菜单、底部面板、安全确认、权限与设置链、记录详情和嵌套报告。分别覆盖浅色、深色、三键导航、API 33/34/35 以上、60/90/120 Hz 及性能记录运行中。检查后台记录持续时间与样本序列，使用设备帧时间和内存数据核对稳定性。

## 已验证

| 项目 | 结果 |
| --- | --- |
| 构建 | JDK 21，SDK 37.1，Build Tools 37.0.0。离线运行 assembleAcceptance、lintAcceptance、testDebugUnitTest，Gradle 成功，耗时 10 分 41 秒 |
| Lint | 0 错误，55 警告，比 r11 增加一条 PageBackHandler 返回值命名提示。原有 SDK 测试上限提示仍在 |
| JVM | 16 套件 76 项，0 失败、0 错误、0 跳过。含原有 71 项和新增 5 项。新增覆盖双侧镜像、四种采样密度、100 次半程或接近完成取消、无进度提交、快速提交、连续多级返回、拒绝重复提交、旧回调和最终边界。未向系统注入这些 JVM 事件 |
| 包内刷新率策略 | 模拟系统服务验证 Root 与用户准入、最低和最高值同步、写后回读、外部修改保护、恢复原值、异常回滚与物理模式匹配 |
| 包内显示守护脚本 | 模拟分辨率独立恢复、DPI 单独超时恢复、联合保留、部分失败与进程中断后的恢复。15 秒逻辑未变，主机观察完成时间为 15.12 秒 |
| 文件与签名 | 5,080,619 字节，包名 com.moqiu.monex.pulse，APK v2 验签、ZIP 完整性、16 KiB 对齐通过。仅含 arm64-v8a 原生库，与上轮云环境 r11 相同的验收调试证书。未将签名私钥放入源码 |
| 下载 | 私有服务只提供指定安装包。本地 GET 直接返回 HTTP 200 和 attachment，字节比较一致。外部使用需要当前云环境和账号，未在用户手机上验证 |
| 范围 | 与 r11 源码归档比较，主代码的差异仅在 ui 目录。权限控制、刷新率、显示守护、设备、采集、记录、磁贴、存储、主题、Manifest 和依赖锁未改动。未向远程仓库推送 |

APK SHA-256 为 `358377c68e7a3274651bb227f1878d1faa336810bdb9bbc9c81749b3b5e6f90b`。

验收签名证书 SHA-256 为 `021ad20a27e89866c08fcb32d19669da1c86ff694d965c4f579364cb8416a88f`。

## 性能和稳定性边界

手势中使用 Compose 图层读状态，前后场景仅在需要时同时存在。全局弹窗关闭时不再捕获整个舞台。没有新增屏幕读取、常驻计时器或业务轮询。切换时多一个页面采样源，嵌套报告会保留前一层内容，增加的 GPU 与内存成本尚未在真机量化。不能根据 JVM 或模拟器结果断言无掉帧、闪退、ANR 或记录干扰。

## 待设备验收

云端没有接入 ARM64 真机。尝试启动 Android 14 x86_64 模拟器，缺少 KVM 加速，交付时未完成手势测试，没有可作为验收依据的录像。请在设备上逐项检查以下场景，均标记为未验证。

- 在浅色、深色下分别从左右边缘慢拖、快滑、半程取消、接近终点取消，检查圆角、文字遮挡、玻璃采样、列表位置与输入状态。
- 从设置、权限、记录详情、报告、对比及自定义显示输入连续返回，每次只退一级，导航栏只出现一份。菜单、弹窗与底部面板优先关闭。首页交还系统返回桌面。
- 记录中反复执行上述操作，确认采集连续、历史数据可读、悬浮窗与磁贴正常。Root 实机验证系统刷新率、分辨率、DPI 与超时回退。
- Android 13 与三键检查兼容动画，Android 14 以上检查进度同步。不同刷新率下检查闪烁、帧耗时、功耗、内存与稳定性。
