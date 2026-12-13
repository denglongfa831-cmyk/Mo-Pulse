# MONEX Pulse 0.3.0 第三阶段开发与验收记录

## 权限与采集

- 长期权限模式为 Root 和普通模式。第三阶段的帧率、电池侧功率、实时统计、曲线和悬浮窗由 Root 会话统一启用。普通模式沿用基础信息查看，监测入口提示验证 Root。根据本轮调整，第一、第二阶段的 ADB / Shizuku 入口、依赖和旧实现留待后续专项返修。
- 先取得 UID 0 的 libsu 会话，前台服务才启动采样。Root Shell 在会话内复用，约 120 秒重新建立并核验一次。连接失效会停止采集并移除窗口。端点仅接受类型化只读指令，有超时和参数校验。
- 使用系统的前台活动记录定位目标。通过 SurfaceFlinger 图层列表匹配目标活动，优先选择唯一活跃的 SurfaceView BLAST 缓冲图层。读取 `--latency` 的第二列，也就是实际呈现的单调时钟时间戳。排除过期值、重复帧、未完成标记、系统界面与 MONEX Pulse 自身。首行的刷新周期从不进入 FPS 运算。前后台切换、锁屏、渲染层重建或缺少有效时间戳时，重建统计区间或保留曲线断点。FrameTimeline 与 Perfetto 已调研，本版采用可优先覆盖 SurfaceView 的图层呈现接口。设备没有返回可验证的历史时提示暂不可用。[AOSP FrameTracker](https://android.googlesource.com/platform/frameworks/native/+/3a9b9aec7a0c04b74a278be5773fcfdaa2a04f4e/services/surfaceflinger/FrameTracker.h) · [Perfetto FrameTimeline](https://perfetto.dev/docs/data-sources/frametimeline)
- 实时 FPS 按当前约一秒窗口内的有效间隔数除以间隔累计时长。平均 FPS 按当前目标的总有效时间计算，最高与最低取已发布的有效窗口。帧时间是相邻呈现间隔。1% Low 至少需要 100 个间隔，在最近最多 12,000 个合格间隔中取最慢的 1% 并以平均间隔换算。卡顿阈值为 50 ms 与最近 120 个有效间隔中位数两倍的较大值；超过 2 秒的中断切段，不算作单个卡顿。
- 电流使用 BatteryManager 的带符号 µA 即时值，电压使用系统电池广播的 mV，温度使用 0.1 ℃。按状态分开放电功耗和充电功率，计算为 |A| × V。只在状态和方向吻合且电流、电压有效时显示 W。充电期间整机功耗标为暂不可用。平均、峰值按会话和充放电方向分别累计。对缺失或极性不一致的读数给出原因。[Android BatteryManager](https://developer.android.com/reference/android/os/BatteryManager)

## 页面、窗口与后续接口

- 监测仪表盘、实时曲线和悬浮窗共享采集数据，约每秒发布 UI 数据。曲线分别显示 FPS、功耗与帧时间，提供 30、60、120 秒范围。帧时间竖线保留每段真实极值，采集缺口和充放电切换断开连线。
- 悬浮窗通过 Android 前台服务及 TYPE_APPLICATION_OVERLAY 实现，退出 Activity 后可以继续运行。默认显示 FPS、功耗和电池温度。配置保存在应用私有存储，支持显示项目、拖动排序、三种布局、主题、颜色、透明度、大小、单位、名称、背景、刷新间隔、位置锁定和吸附。预览读取当前共享数据，缺失项显示横线。触摸穿透采用系统窗口标记和系统公开透明度上限。二阶段显示安全事务期间暂时隐藏窗口。[Android 窗口规范](https://developer.android.com/reference/android/view/WindowManager.LayoutParams)
- 会话 ID、单调采样时间、目标活动、呈现图层、FPS、帧时间、卡顿事件、电池功率与温度、有效性和来源均在 `PerformanceMonitor.samples` 提供。仅保留最近 120 秒且不超过 124 个 UI 窗口的内存记录。
- 新增实现使用 Kotlin、Compose 与 Android 系统接口。复用项目已有的 libsu 6.0.0、Shapes 1.2.1、Backdrop 2.0.1 等依赖，未引入新的第三方代码或运行时依赖。

## 编译与回归测试

- `:app:assembleAcceptance` 和 `:app:lintAcceptance` 通过。Lint 保留 16 项警告和 1 项提示。APK 使用与 0.2.1 一致的验收证书。已校验 APK 签名、16 KiB 原生库对齐、包名、API 30/37 和 `arm64-v8a` 单架构打包。
- `:app:testDebugUnitTest` 通过 23 项，含 7 项新增监测测试和 16 项上一阶段回归测试。测试覆盖前台活动和图层匹配、真实时间戳的去重和分段、帧统计、空数据、功率单位与方向以及 Root 命令参数校验。
- Android 13 x86_64 模拟器使用一个独立应用的活跃 `SurfaceView`，以 UID 0 读取两次 SurfaceFlinger 呈现历史，分别取得 126、127 个去重后的真实呈现时间戳。两组数据首行刷新周期与逐帧时间戳独立读取。设备测试发现 Android ICU 不接受前台活动解析表达式中的裸右花括号，已转义修复并重新构建。
- 修复后的调试 APK 加载到模拟器 UID 0 测试进程。在同一独立渲染应用保持前台时，应用的 libsu 采样通道、活动和图层解析、呈现时间戳及帧统计共取得 251 个实际相邻帧间隔，发布 3 个有效窗口。监测进程静置 12.074 秒消耗 44 ms CPU、PSS 64,512 KiB；采集 16.386 秒消耗 1,119 ms CPU、期末 PSS 67,445 KiB。约为单核 0.4% 与 6.8%。结果仅覆盖软件模拟器中的短时采样测试进程，不含系统服务和子进程开销，不能用于推断真机整机开销。
- 同一模拟器上的仪器测试调用 0.3.0 的电池采样器和悬浮窗。系统模拟电池实际返回 900 mA、5.0 V、25 ℃，应用显示 4.5 W 充电功率，整机功耗显示暂不可用。测试通过窗口挂载、显示项目顺序写入、布局重排及触摸穿透窗口更新，并在退出时释放窗口、复原配置及临时权限。
- 普通模式启动后，首页显示模拟器的 400 × 840、160 DPI 和 60 Hz，实时 FPS 与功耗显示待启用。点击监测页可见 Root 授权提示，系统服务清单没有监测服务。首次调试包冷启动等待超时，随后通过 UI 层级确认已正常打开。该用例未测 ARM64 包启动耗时。
- 第二阶段存档中的显示控制器、独立回退脚本、底部导航和经检查的 Shizuku 命令与 AIDL 与本阶段源码一致。

## 构建产物

- `/workspace/shared/downloads/MONEX-Pulse-0.3.0-arm64.apk`
- SHA-256 `64be49ff6634a852cf4008e36e99147e305c0ca455a7804f66fd546deeb1736a`
- HTTPS 直链已匿名下载核验，HTTP 200 直接返回 2,449,275 字节 APK，与本地产物逐字节一致。[下载 MONEX Pulse 0.3.0（ARM64）](https://monex-pulse-apk.tamecurry4.chatgpt.site/MONEX-Pulse-0.3.0-arm64.apk)

## 真机验收范围

- 当前没有 Android 17 / ColorOS 17 的 ARM64 Root 真机。需实测游戏图层兼容性、应用内 Root 授权和撤销、实测充放电功率、后台进程行为、跨应用悬浮窗、锁屏和转屏、不同屏幕尺寸与主题，以及开启监测前后整机 CPU、内存和功耗的持续对比。
- 系统如果拒绝 `SurfaceFlinger --latency`、没有有效呈现历史，或无法在多图层中唯一确认主图层，FPS 和帧时间会显示暂不可用。厂商可能对后台服务或悬浮窗额外限制。相应限制需在具体设备上验证。

## 0.3.1 核心采集返修

- Root 监测连接启动时执行并记录 `id -u`，只有 libsu 和命令回读均确认 UID 0 才采集。前台识别增加活动字段变体与 WindowManager 当前焦点显示备用路径。查询保留超时和退出码。图层优先匹配当前活动，并支持带目标包名的厂商 SurfaceView 命名。
- FPS 优先使用 SurfaceFlinger 图层实际呈现时间。没有可归属数据时，按需用 Perfetto 将目标实际 SurfaceFrame、对应 DisplayFrame 与实际呈现结束配对。HWUI 只采纳归属明确的 `DisplayPresentTime`，已识别的游戏或原生渲染层不以界面帧替代。帧率与卡顿统计使用观测到的帧间隔，独立追踪窗口之间不推算帧间隔。[FrameTimeline](https://perfetto.dev/docs/data-sources/frametimeline) · [AOSP 呈现事件实现](https://android.googlesource.com/platform/frameworks/native/+/refs/heads/main/services/surfaceflinger/FrameTimeline/FrameTimeline.cpp)
- 功耗查询 Root 可读的电池和电量计节点，按接口单位验证电流、电压、状态与符号。针对约 1 mA 的未验证低读数优先查找可核对的节点，缺失时显示具体原因。短时电量计差分仅在来源、单位与方向均可验证时提供区间平均功耗并标注时长。功率来源可为电压与电流的实测组合或电池节点直接提供的功率。[Android Health 电池节点约定](https://source.android.com/docs/core/perf/health/implementation-2-1) · [Linux 电源接口](https://docs.kernel.org/power/power_supply_class.html)
- 曲线与悬浮窗继续共享服务采样。同一个窗口重复更新时复用视图，窗口释放失败时阻止重复挂载。Root 模式下可从「监测 → 导出采集诊断」保存最近的 UID、命令回执、前台活动、图层、帧数与时间戳、电池路径和原值。诊断在应用本地保留，导出由用户选择文件位置。
- 参考 DroidPerf 的分层采集方法，并核对 Android、Perfetto 与电源节点说明。继续使用已有的 libsu 6.0.0（Apache-2.0），新增实现未拷贝第三方代码或增加运行时依赖。[DroidPerf](https://github.com/fortifying/DroidPerf) · [libsu 6.0.0](https://github.com/topjohnwu/libsu/tree/6.0.0)
- Android 13 x86_64 模拟器的系统追踪生成 19,457 字节。生产解析器从目标应用的 37 个可归属 SurfaceFrame 事件中取得 36 个实际屏幕呈现时间。模拟电池的标准节点返回 900,000 µA 和 5,000,000 µV，节点状态为 Charging。
- Android 17 / ColorOS 17 的具体机型和游戏图层、实际放电功耗、后台驻留及完整 Root 授权链仍需在真机复测。若复测仍无读数，在目标游戏前台运行一段时间后返回监测页，导出诊断文件。
- APK 内的 Root 读取路径在模拟器上核验了 libsu 握手和实际 `id -u=0`，读取了目标 Activity、Window 焦点和 127 个 SurfaceView 呈现时间戳。复测还记录到电池查询在已经输出有效电流、电压后以 124 退出。最终版保留退出码，验证并使用超时前完成的节点字段，短暂降低失败的节点查询频率。
- 最终源码的 31 项单元和回归测试全部通过，覆盖电池节点尾部超时、单位/方向冲突、分离追踪窗口、实际呈现筛选及追踪文件完整性。FrameTimeline 传输携带字节数，拒绝解析截断文件，并保留命令的实际退出状态。
- Android 窗口仪器测试通过连续 6 次更新复用同一个视图、触摸穿透切换和窗口关闭。诊断文本实际写入测试文件并回读核验。
- 最终 x86_64 调试包的 UID 0 运行验证中，FrameTimeline 命令以 0 退出，完整载入 19,455 字节并成功配对 36 个实际呈现时间。电池命令以 124 退出，应用仍从已完整读出的电池节点计算出模拟充电功率 4.5 W，来源是 900 mA 和 5.0 V。此测试直接调用 APK 中的采集实现。
- ARM64 验收包构建、Lint、签名和对齐校验通过，签名与 0.3.0 一致。Lint 有 16 条警告和 1 条提示。产物为 `/workspace/shared/downloads/MONEX-Pulse-0.3.1-arm64.apk`，SHA-256 为 `0205c36665911a4f7b35ac524161f7c84e328af844e563f44c672dc035d33e33`。
- HTTPS 下载地址已匿名请求并校验。HTTP 200 直接返回 2,482,039 字节，下载文件与上述签名 ARM64 产物逐字节一致。[下载 MONEX Pulse 0.3.1（ARM64）](https://monex-pulse-apk.tamecurry4.chatgpt.site/MONEX-Pulse-0.3.1-arm64.apk)

## 0.3.2 专业性能监视器

- 监测页重排为实时核心读数、快捷入口、曲线及明细。图表使用 15、30、60、120 秒时间窗，并标记量纲、充放电与数据缺口。监视窗管理同时容纳独立帧率、独立功耗、极简数值、纵向性能、双曲线、帧时间、快捷帧率记录和自定义专业八个预设。
- 一项预设对应一个 WindowManager 窗口。预览与实际悬浮窗共用原生渲染组件。独立持久化启用、隐藏、指标、排序、布局、外观、曲线、更新间隔和横竖屏位置。触摸穿透只在锁定位置后开放，按重叠窗口数量降低每个窗口的遮挡不透明度。长按标题可锁定、隐藏或关闭。通知及管理页提供解锁入口。[Android 非受信触摸规则](https://developer.android.com/reference/android/view/WindowManager.LayoutParams#FLAG_NOT_TOUCHABLE)
- 旧版窗口启用请求和 Activity 的 Root 验证状态仅存在内存，重建 Activity 或回收进程后无法恢复窗口。新版区分 Android 实际授权、保存的启用意图和 WindowManager 挂载结果。回到前台时检查系统授权，已选 Root 模式会执行 UID 复验，然后在允许启动服务时恢复已启用的窗口。主动停止服务后需显式恢复。如 ColorOS 在任务划除时另行撤销授权，需结合真机诊断确认。
- 游戏内记录按钮、应用内和通知入口由现有采集服务驱动。记录仅接收绑定目标的同一采样流，其他前台场景记为缺口。私有 SQLite WAL 数据库按批事务保存目标包名和名称、采样时间、帧率、原始帧间隔、电池侧功率、温度和卡顿计数。用已测到的帧间隔计算平均 FPS 和最慢 1%，用真实 FPS 窗口统计最高和最低，充放电平均分别核算。隐藏或关闭窗口不会结束记录，重启后会把未正常关闭的会话标为中断。应用内只提供上次记录状态和结果摘要。
- 参考 Scene 对外发布的 FrameTime 窗、目标锁定及帧率记录交互，使用 MONEX Pulse 自有布局和视觉组件。[Scene 的 FrameTime 公告](https://t.me/s/scene2023?before=165) · [Scene 采样整合和目标锁定说明](https://t.me/s/scene2023?before=310)
- 对比 1orz 的 OpenMonitor（GPL-3.0）的设置及浮窗能力、seriaTvT 的 SeriaHud（MIT，Copyright (c) 2026 seriaTvT）的采集流和 CSV 写入，以及 fortifying 的 DroidPerf 的 WindowManager、Canvas 和横竖屏位置实现。DroidPerf 的已核查源码包未发现明确的代码再分发许可。参考项目没有代码或资源进入 APK，实际继续复用已署名的 libsu 6.0.0（Apache-2.0）和现有 AndroidX/Compose 依赖。[OpenMonitor](https://github.com/1orz/OpenMonitor) · [SeriaHud](https://github.com/seriaTvT/SeriaHud) · [DroidPerf](https://github.com/fortifying/DroidPerf)
- 最终源码 36 项单元与回归测试全部通过，包括八个预设、锁定/穿透限制、组合透明度、独立横竖屏坐标以及指标名、数值和单位的独立设置。Android 13 x86_64 仪器测试已同时挂载八个原生窗口并验证重复刷新复用相同实例。
- ARM64 构建与 Lint 通过。Lint 报告有 28 条警告和 1 条提示。已校验 V2 签名与 0.3.1 一致、ZIP 对齐、包名、API 30/37、ARM64 架构以及显示回退脚本。产物路径为 `/workspace/shared/downloads/MONEX-Pulse-0.3.2-arm64.apk`，SHA-256 为 `33469cd7a66bf310b7070463c8773684cbe30fc2c248bfb942cc9720cae4147b`。
- 最终调试构建在 Android 13 模拟器通过窗口与记录仪器测试。撤销系统悬浮窗授权后窗口被拆除，重新授权后按启用状态挂载。停止显示与权限撤销能区分，隐藏记录窗不会停止会话。用已知测试样本验证重复启动去重、跨应用样本排除、真实数据路径的统计公式、写盘后重新打开数据库以及将未正常结束的会话恢复为中断状态。
- Android 17 / ColorOS 17 的游戏内触控与记录全链路、最近任务划除后的厂商行为、授权重返、横竖屏定位以及多窗口游戏性能开销仍需真机验收。模拟器窗口与数据库用例分别验证组件行为。
- HTTPS 直链已匿名下载核验。服务直接返回 HTTP 200 和 2,580,343 字节 APK，下载文件与本地验收包逐字节一致。[下载 MONEX Pulse 0.3.2（ARM64）](https://monex-pulse-apk.tamecurry4.chatgpt.site/MONEX-Pulse-0.3.2-arm64.apk)
- Compose 界面冒烟测试进入监测页并识别到实时帧率区域。小屏下管理入口的自动点击未完成，随后软件模拟器出现图形缓冲错误并退出。首次授权说明到系统设置再返回的整段界面流程仍待验收。窗口权限撤销与重新挂载已由独立 Android 仪器用例验证。

## 0.3.3 顶部迷你监视窗、通知快捷控制及专业模式配置

- 第九种监视窗使用单行原生文字，默认透明白字 9sp、贴近顶部居中、位置锁定并开启触摸穿透。支持 6–14sp、指标排序、字体外观、透明度、间距、顶部对齐与微调，横竖屏各自保存位置。窗口根据系统栏和显示缺口更新安全范围。设置预览与实际窗口使用相同文字组件。刷新率来自共享采样中的活动显示模式。
- 常驻通知跟随同一采集与记录状态更新 FPS、电池侧功率及记录计时。快捷操作打开独立透明 Activity，通知正文及监测页保留应用内入口。面板支持独立显示或隐藏启用中的监视窗、记录、锁定及停止监测。刷新率从当前物理模式生成，分别显示活动频率、系统策略和用户目标，通过原有显示事务与安全回退提交。
- 专业模式逐项读取 Root 实际验证结果、悬浮窗授权、通知及监测渠道状态和电池优化豁免。ColorOS 后台运行及自启动由用户检查，界面同时显示 Android 后台限制和服务状态。系统授权变化会在返回或使用功能时重新读取。退出或切换普通模式仍可使用对应入口。
- 41 项单元及回归测试通过。Android 13 x86_64 模拟器安装调试版并通过专项仪器检查，覆盖原生顶部单行排版、透明白色 9sp、实际位置、触摸穿透标志、刷新复用、真实悬浮窗授权的撤销、未验证 Root 时的配置拦截，以及独立快捷面板 Activity 的应用内入口。
- 延续现有 libsu 6.0.0（Apache-2.0）与 AndroidX / Compose。无新增开源依赖或代码移植。
- ARM64 验收版编译通过，Lint 0 错误、32 条警告及 1 条提示。已核验 APK API 30/37、`arm64-v8a` 单架构、16 KiB 对齐、与 0.3.2 一致的签名和原有显示回退资源。APK 路径为 `/workspace/shared/downloads/MONEX-Pulse-0.3.3-arm64.apk`。SHA-256 为 `cd0c85c317656f03c5521f77eba0c39e558144bdd99267a32ef8ea4b8e4fbead`。
- Android 17 / ColorOS 17 真机待验证项目包括横屏全屏及异形屏定位、游戏触控透传、通知点击启动的厂商行为、最近任务划除与授权返回、帧率记录跨入口同步，以及刷新率快捷入口的实际生效和回退。底层刷新率兼容性继续按精修二阶段安排处理。
- 已匿名验证 HTTPS 直链返回 HTTP 200 和 2,613,311 字节 APK，无跳转。下载文件与本地验收包逐字节一致。[下载 MONEX Pulse 0.3.3（ARM64）](https://monex-pulse-apk.tamecurry4.chatgpt.site/MONEX-Pulse-0.3.3-arm64.apk)

## 0.3.4 FPS 核心采集返修

- 主路径优先从焦点显示和窗口识别前台应用，遇到厂商输出差异时读取 Activity 状态。采集仅查询前台应用的候选图层，优先选取正在产生新帧的 SurfaceView／BLAST，接受 OEM 的 `RequestedLayerState` 及不含 Activity 的图层名。候选发现合并为一个 Root 作业，常规采样只读已经绑定的一层。
- SurfaceFlinger Latency 只取第二列实际呈现纳秒时间戳。屏幕刷新周期、帧就绪时间、无效哨兵和重复帧均不参与 FPS。目标切换或环形缓冲区覆盖时重新建立连续性，不把采样空缺计为卡顿。平均／实时 FPS 从有效帧间隔计算，1% Low 仍要求足够的实际逐帧样本。
- Latency 无有效数据时依次尝试 TimeStats、Perfetto FrameTimeline，普通界面还有 HWUI 实际呈现时间戳兜底，任一时刻只轮询当前路径。TimeStats 仅使用前台应用目标图层在单调时钟窗口内的新增呈现计数，合并同一图层的动态刷新率分桶，不用全局平均或刷新周期。该接口不生成逐帧时间、1% Low 或卡顿，也不清除系统计数。
- 页面、图表、监视窗、通知和记录仍共用同一采样流。记录只有区间 FPS 时保留真实 FPS 样本，缺少逐帧数据的统计显示为缺失。FPS 失败不影响功耗和温度数据。
- 原有监测诊断导出增加前台包名、图层候选、选择和接口切换原因、Root 退出码、有限的原始呈现时间戳、有效帧数、统计窗口及 FPS。日志使用有界队列与限频。
- 实际移植 SeriaHud 的图层名及呈现时间戳解析和 FPS Meter Android 的 TimeStats 分图层解析，两者均为 MIT。许可证和固定提交写入 APK 内开源清单。FrameX 的 TimeStats 调用作为参考，原实现读取全局帧率并估算帧时间，因此采用 FPS Meter Android 的分图层解析与本项目的计数差分。[SeriaHud](https://github.com/seriaTvT/SeriaHud/tree/bbccf9bc81a52fb7e6bf31c7083d8bf174d2d5f9) · [FPS Meter Android](https://github.com/rdevz-ph/FPS-Meter-Android/tree/d51f6ebd28b51b08426f51af2ee3caff7730f4ea) · [FrameX Android](https://github.com/MaheshSharan/FrameX-Android/tree/9f1b5b167ba0cdcaea58b3f2ccab55ed15c5e5ad)
- 47 项单元与回归测试通过，包括焦点显示、厂商图层描述、Root 批量参数边界、时间戳去重、缓冲区断点、TimeStats 分图层及 LTPO 分桶、拒绝全局计数、区间统计正确缺失逐帧指标。Lint 0 错误、32 条警告及 1 条提示。
- Android 13 x86_64 模拟器能连接并报告 API 33，但两次安装调试包或 SurfaceView 测试程序均未在限时内完成。本版没有取得实际设备帧数据或游戏性能开销结果。
- ARM64 验收版构建通过，已核验与 0.3.3 使用相同签名、最低 API 30／目标 API 37、单架构及 16 KiB 对齐。原有显示回退资源及两份 MIT 许可证均已通过字节校验。APK 路径为 `/workspace/shared/downloads/MONEX-Pulse-0.3.4-arm64.apk`，SHA-256 为 `7b1b59178ac02fe69c42fac58e58f12054114e5890f17209439ff1955b530710`。
- Android 17／ColorOS 17 真机仍需核验普通应用、实际 Vulkan／OpenGL ES 游戏、加载和旋转后的自动恢复、同场景与 Scene 的先后对照，以及长时监测开销。出现断流或明显偏差时，从监测页导出诊断并记录发生时间和游戏场景。
- 已匿名核对直链返回 HTTP 200，直接下载 2,631,904 字节，与本地签名 APK 逐字节一致。[下载 MONEX Pulse 0.3.4（ARM64）](https://monex-pulse-apk.tamecurry4.chatgpt.site/MONEX-Pulse-0.3.4-arm64.apk)
