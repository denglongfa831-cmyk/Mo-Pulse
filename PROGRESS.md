# MoPulse 开发进度

当前源码支持 Root、ADB 和普通模式。详见 [ADB 变更及验证范围](docs/ADB.md)。下文保留此前阶段的历史记录。

## 2.2.4 · 228

硬件概览复用原监测服务，按需展开单项曲线。回放播放器以原生媒体接口提供片段预览和另存。沿用 Glasmio、原有导航、录制配置、数据库和正式签名流程。详见[发布核验](docs/RELEASE-2.2.4.md)。

## 2.2.3 · 227

新增设备能力、游戏独立配置、硬件监测、整机能效与流畅度评分。沿用五项导航、Glasmio 0.1.7 和原有授权通道。详见[改动范围、测试记录与一加 13 验收清单](docs/RELEASE-2.2.3.md)。

## 1.000 r12 · 预测性返回专项

按页面隔离采样和遮挡，统一 AndroidX 手势进度、取消与提交路径。保留 Glasmio 0.1.6。详见 [专项报告](docs/PREDICTIVE-BACK-r12.md)。

## 1.000 r11 · Glasmio 统一迁移

应用内玻璃已改用锁定的 Glasmio 0.1.6，删除独立 AGSL 和自制透镜。跨应用读数保持轻量，视觉、稳定性和设备功耗仍待真机验收。[覆盖与验收](docs/STAGE6-GLASS.md)

## 1.000 r10 · ColorOS 物理模式专项验收

本次特批 1035，限 Android 17 Oplus 主用户且必须验证物理模式表。71 项 JVM 测试通过，退桌面及恢复动态调度待真机验证。[说明与已知限制](docs/REFRESH-RATE-r10.md)

## 1.000 r8 · 刷新率策略专项返修

[实现及测试报告](docs/REFRESH-RATE-r8.md)。68 项 JVM 测试通过，交付 shared/downloads/MoPulse-1.000-arm64-r8.apk。ColorOS 全局保持待真机验证。

## 1.000 r7 · 第六阶段液态玻璃专项返修

完成原生光学适配和共用分段透镜，保留 Glasmio 的导航、滑条和菜单交互。[变更与验收边界](docs/STAGE6-GLASS.md)
最新构建已完成，交付 shared/downloads/MoPulse-1.000-arm64-r7.apk。66 项 JVM 测试通过，Lint 0 错误、45 警告。模拟器安装测试包成功但启动超时，尚未通过真机验收。下一步根据用户反馈核对显示页两条透镜、启动和 GPU 开销。


## 1.000 r6 · 第六阶段

品牌视觉和全局 UI 布局重构。更新共用排版、分段拖动、显示概览、监测、历史报告及设置。包路径为 `/workspace/shared/downloads/MoPulse-1.000-arm64-r6.apk`。[设计与测试范围](docs/STAGE6.md)

## 1.000 r5 · 刷新率底层专项返修

- 反编译确认参考 APK 先提交 SurfaceFlinger 调试模式索引，再写入四个刷新率设置。r5 改为检测系统显示服务的命名接口并请求其默认屏幕偏好。保留设置策略兼容路径、独立的活动刷新率读回和按凭据恢复。
- 版本代码 18。ARM64 安装包位于 `/workspace/shared/downloads/MoPulse-1.000-arm64-r5.apk`，签名证书同 r4。61 项 JVM 测试全部通过。Lint 0 个错误、46 个警告。APK 提取的刷新率策略和分辨率／DPI 守护脚本通过宿主机回归，守护脚本与 r4 逐字节相同。
- 当前没有连接 PJZ110。ColorOS 17 对命名接口的支持、切到桌面或其他应用后能否维持目标刷新率、锁屏恢复及系统默认恢复待真机验收。[分析与测试记录](docs/REFRESH-RATE-r5.md)

## 1.000 r4 · 恢复原生刷新率控制

- 显示页新增即时刷新率控制，Root 经验证后通过系统策略选择活动物理分辨率支持的原生档位。普通模式只读，恢复默认按写入凭据还原。实际刷新率继续与游戏 FPS 独立。
- 直接改编 akiHz `bba20c7569b2f73f38e6f2ced64d727a3122c21e` 的厂商策略和数值映射，保留 MIT 许可证与作者署名。保留 Glasmio 0.1.6。
- ARM64 验收包路径为 `/workspace/shared/downloads/MoPulse-1.000-arm64-r4.apk`，签名与 r3 相同。59 项 JVM 测试通过，Lint 0 个错误、46 个警告。实际 APK 提取的刷新率脚本与分辨率／DPI 守护脚本通过宿主机回归。
- Android 13 x86_64 模拟器的系统 PackageInstaller 两次拒绝安装，未取得实际运行截图。厂商系统的全局物理生效仍待真机验收。[实现、开源清单和实际测试](docs/REFRESH-RATE-r4.md)

## 1.000 r3 · 第五阶段稳定性专项返修

- 用户在 OnePlus 13（Android 17）发现底栏切换、记录、玻璃开关和详情说明闪退，r2 未通过真机验收。
- 已移除主应用和全屏报告的采样图层自引用。继续使用 Glasmio 0.1.6 的独立顶部采样、共享背景采样和导航拖拽，新增设备端 UI 压力测试脚本。
- ARM64 验收包位于 `/workspace/shared/downloads/MoPulse-1.000-arm64-r3.apk`。版本代码 16，签名证书与 r2、0.4.1 一致。SHA-256 为 `993c4c76e79e2bd83c24cfc7bf96401456102d4d1b4fa335f203612086a537b0`。
- 55 项 JVM 测试通过。宿主 SQLite 验证 v1、v2 至 v3 的历史数据迁移。签名包中的实际显示守护脚本通过分辨率独立恢复、DPI 约 15 秒独立回退、确认保留、异常恢复及部分写入回退。[修复及测试范围](docs/TEST-1.000-r3.md)
- 完整 Lint 通过，0 个错误、47 个警告。Android 13、14 软件模拟器启动或系统服务异常阻断页面运行。设备端压力测试和 OnePlus 13 闪退复测待完成。

## 1.000 · 第五阶段正式应用

- 已把分支预览中的 Glasmio 0.1.6 渲染和组件接入原包名的正式应用。采用真实背景采样、官方拖动形变及回弹、顶部渐进模糊，设置使用 Preference 分组。新的连续圆角和配色覆盖主页面、报告、显示调节与次级界面。
- 已落实 MoPulse 名称、用户指定波形、Adaptive 与主题图标、启动和通知资源，新增长图品牌标识。两个磁贴复用既有记录及悬浮窗运行状态。
- 保留数据库版本 3、已有权限后端、记录采样和显示事务。编译锁、源码版本及第三方许可已登记。[组件移植说明](docs/GLASMIO.md)

- 第一轮 ARM64 验收包为 `/workspace/shared/downloads/MoPulse-1.000-arm64.apk`。SHA-256 为 `8883acfeb0da03c3136733062930c896255b94bfc9c826a2ddf36092553413d3`，签名证书与 0.4.1 一致，ZIP 和原生 ELF 加载段符合 16 KB 对齐。已验证下载端点返回附件且文件逐字节一致。
- 55 项 JVM 测试通过，宿主机 SQLite 的 v1 与 v2 升级至 v3 均保留了历史及采样，显示安全脚本和采集核心与第四阶段源码一致。
- 最终 Gradle 构建与完整 Lint 已通过。Lint 0 个错误、47 个警告。Android 13 的快捷磁贴使用版本限定的系统 Intent 调用，Android 14 起采用 PendingIntent。
- Android 13 软件模拟器的系统服务在安装期间退出，未完成应用运行验收。真实运行截图、交互录像及跨设备对照待补。详细范围见 [验收记录](docs/TEST-1.000.md)。

- 继续验收期间修复了手动深浅色主题和专业模式引导的系统栏配色，同一主题状态驱动状态栏与界面。实际 APK 的显示守护脚本通过独立分辨率与 DPI、15 秒超时、提交、异常恢复和部分写入失败回归。
- 第二轮 ARM64 构建与完整 Lint 通过，55 项测试通过，0 个 Lint 错误、47 个警告。包版本与 0.4.1 签名延续核对通过。当前 APK 在 `app/build/outputs/apk/acceptance/app-acceptance.apk`，SHA-256 为 `73231e12a8331042c7ec7bb292ee98233ed11b18b0c4b71382f5d5b7a2a5ed84`。
- 官方 Android 14 x86_64 软件模拟器独立复测。Package Installer 在系统服务就绪前拒绝安装，随后 System UI 出现 ANR 且系统服务退出。未取得 MoPulse 实际运行截图或录像。已整理完整源码归档，继续等待可访问 ARM64 Root 设备完成真机验收。新版留在工作区。

## 第五阶段 · 独立视觉预览

- 已获取并核对 MeiLoX `62f94e5e031253463fce2adca6e3ed57f6dfad6f` 与 Glasmio `c2d5a7b526edf266887aa3ff269f9fc1861a9e15` 的源码。预览使用 MeiLoX 默认采用的 Glasmio 0.1.6，发布标签对应 `611819ef9d62a65ebe7cff01275d234a450bf958`。
- 独立预览位于 `preview/mopulse`。覆盖首页、显示、监测、性能记录、报告、性能对比、设置和悬浮监视窗，含权限与曲线二级页。已接入 Glasmio 的采样底栏、渐进顶部模糊、滑块、开关、菜单、Sheet 和 Preference。原型使用独立安装包及明确标识的示例轨迹，现有数据与应用继续由 0.4.1 管理。
- 保留 Glasmio 声明及 Apache-2.0 许可证，过滤官方 AAR 中单独授权的 Apple 素材。已记录精确依赖、JNI、进程及渲染分界。[集成研究](preview/mopulse/RESEARCH.md)
- x86_64 调试预览编译通过。当前环境的 Android 13 软件模拟器未完成启动，未获得实际页面截图或交互录像。深浅主题的对照、液态拖动流畅度以及跨设备渲染均待安装后验证。
- ARM64 预览包位于 `/workspace/shared/downloads/MoPulse-1.000-visual-preview-arm64.apk`，SHA-256 为 `c4fc26441f8d68d3d4b88685397d0179abdc4971545a4a97828e20b1f82ccf3d`。已核对最低 API 33、目标 API 37、APK 签名、16 KB 文件对齐、原生引擎和许可文件。下载端点返回附件且字节与构建产物一致。
- 按用户要求先提交深浅色可交互预览。正式更名、全局替换、系统磁贴及 `1.000` 发行包安排在视觉方案确认后。

## 0.4.1 · 第四阶段 UI 终极返修

- 首页按应用头部、设备展示、设备信息、当前权限和电池信息重排。设备概览与快捷入口已移除。显示页「面板与原始参数」提供现有实际刷新率的只读入口。Root 状态仍以已有 UID 验证结果为准。
- 性能报告使用四项核心读数的双列布局。测试详情和专业分析分组默认折叠。报告菜单含编辑、生成图片、CSV 与二次确认删除，收藏及快捷编辑有图标入口，支持从详情将该条加入对比选择。
- 曲线默认概览 FPS 与功耗，其他有效指标通过分类切换。加大绘图区，调整刻度、参考线与操作位置。保留真实断层、短时缺测虚线、联动、定位、缩放和全屏。
- 性能记录搜索、筛选、批量操作和对比采用一致组件。图片设置采用分组选择，预览使用受限纹理尺寸，导出仍使用原始高清图。CSV 导出改为紧凑弹窗。统一用户面向名称为「悬浮监视窗」及「性能记录」。
- 调整全局正文与标题字重、数值层级及深浅中性色。复用既有 Compose 列表、动作和报告绘图逻辑，无新增开源依赖。本次未改数据库版本、原有采集算法或安全回退机制。
- 56 项单元测试、SQLite v1/v2→v3 迁移与原始 CSV 回归均通过。ARM64 APK 编译成功，Lint 为 0 个错误、47 个警告、1 条提示。已核对 Android 13 最低版本、包对齐及与 0.4.0 一致的签名证书。
- 验收包位于 `/workspace/shared/downloads/MONEX-Pulse-0.4.1-arm64.apk`。SHA-256 为 `b9e634035141b2ffd68b06fda9abae6e78d7eccb2338387a6842e302a4e7dc6a`。下载返回 HTTP 200，零跳转，文件逐字节一致。[APK 直链](https://monex-pulse-apk.tamecurry4.chatgpt.site/MONEX-Pulse-0.4.1-arm64.apk)
- 本轮未取得可读取的两张参考截图。Android 13 x86_64 调试包编译并落盘至模拟器。启动时模拟器系统服务崩溃，应用窗口启动超时，截图为全黑。未交付页面运行截图，首页、报告、历史、对比、深浅主题和手势仍待运行验收。截图用调试入口未打包进 ARM64 验收包。

## 0.4.0 · 第四阶段专业性能分析与报告

- 沿用原有唯一采集服务及 SQLite，兼容 Android 13（API 33）及以上，ARM64。应用名、包名、Root 与普通模式沿用。ColorOS 流体云已从入口与后续规划移除。
- `monitor-captures.db` 升级至 v3。v1 先迁移至 v2，再追加 v3 的设备型号、录制开始时的逻辑尺寸、DPI 和活动刷新率，以及原始帧呈现时间戳、电流、电压、指标观察时间和功率窗口。历史字段缺失时显示横杠。名称、备注、收藏属于记录元数据，修改不写入原始样本。
- 报告含覆盖率、帧率分布、逐帧百分位、慢帧、归一化卡顿、温度和电池侧能耗。P95／P99 使用真实帧间隔的最近秩。1% 与 0.1% Low 分别至少需要 100 与 1000 个样本。卡顿及严重卡顿的报告阈值为 50 ms 与 100 ms，每分钟卡顿按有效逐帧覆盖时长归一化。
- 功耗积分只使用相邻的有效瞬时放电读数，最长间隔 3.5 秒，保留缺测和充电间断。每帧能耗使用时间对齐且有完整功耗覆盖的逐帧间隔。报告明确标明电池侧整机与电池温度。旧版未保存逐帧呈现时间或电流电压的记录相应字段不可补齐。
- 历史列表支持搜索、应用／日期／时长／收藏筛选、六种排序、多选、二次确认删除、导出及 2～4 条记录对比。基准可切换，分母缺失或为零不计算百分比。叠加曲线以各自录制开始时间对齐，保留各自的结束时间。
- 单记录至多六种有效曲线，可全屏、双指缩放、拖动、长按定位、查看参考线和联动。按时间视窗检索并按屏幕像素分组，保留首尾、峰谷、逐窗口帧时间波动及缺测断点。绘制缩减后的数据不回写数据库。
- 报告长图由原生 Canvas、StaticLayout 独立排版生成。支持单条／多条、深浅色、简洁／完整／自选项目、隐藏设备型号或包名、预览、相册保存及分享。原始 CSV 通过 SQLite 逐行写出，使用 UTF-8 BOM，支持 SAF 文件选择器、分享、多条 ZIP，保留不同来源的观测时间、有效状态及原始帧间隔。
- 本阶段无新增第三方依赖和移植代码。继续使用项目内原有 Compose、图形材质、libsu 及已署名的采集实现。
- 宿主 SQLite 测试通过 v1 和 v2 至 v3 迁移、备注和收藏、指定 ID 删除、CSV SQL 时间与小数精度、每组 432,000 条逐帧测试数据的统计。
- 56 项单元测试通过。验收版 Lint 为 0 个错误、45 个警告和 1 条提示。R8 验收构建完成，APK 签名证书与 0.3.6 相同，已核对 ARM64、最低 API 33、目标 API 37、包对齐和内置许可证。
- 验收 APK 位于 `/workspace/shared/downloads/MONEX-Pulse-0.4.0-arm64.apk`，SHA-256 为 `217cf15b8ce70af0f0ebe908498d8360620294a0f79a93117c56781d58a25a05`。下载请求返回 HTTP 200、零重定向，线上文件与本地产物逐字节一致。[APK 直链](https://monex-pulse-apk.tamecurry4.chatgpt.site/MONEX-Pulse-0.4.0-arm64.apk)
- Android 13 x86_64 调试构建成功。API 33 软件模拟器在启动系统服务时因 `NetworkStatsServiceInitializer` 读取 tether 统计被拒绝而重启，应用安装及界面冒烟未跑通。ARM64 真机的覆盖安装、Root 与普通模式、后台采集和显示回退、长记录手势性能、图片排版和系统保存分享仍待验收。
- 第四阶段止步于验收。第五阶段的更名、材质移植、全局界面与图标及磁贴未开始。

## 0.3.6 · 第四阶段前最终精修

- 退役刷新率写入、档位、自动模式、通知快捷切换、厂商策略读取、Root 投票辅助进程、后台控制器和显示方案中的刷新率字段。刷新率读数留在设备首页、监测明细及迷你窗。升级后的恢复程序仅在 Root 验证后检查 0.3.5 的原值快照，逐项对比之前的写入值并回读恢复结果。缺少可靠旧值时不猜测。原系统票据随旧辅助进程退出释放。0.3.4 及更早版本中已经确认且没有原值的设置无法归属恢复。
- 显示页重排为当前值、分辨率、密度、应用和方案。保留比例锁定、自动及手动 DPI、原始参数和 15 秒独立看门狗。
- 监测首页显示状态、核心指标和五个入口，实时曲线和详细参数各有独立页面。普通界面移除采集诊断导出和底层日志，内部有界诊断仍可开发维护。
- FPS 引擎沿用第三阶段。SurfaceFlinger 命令、电池 Root 节点和公开电池读数各自运行并重试。独立保留指标的原读数及单调时钟时间，约 3 秒后清除过期显示。确认目标变化后清空 FPS 缓存。图表和入库仅接收原始样本。短缺测可用虚线连接真实端点，长缺测保留空段。
- `monitor-captures.db` 原地升级 SQLite v1 → v2。各记录使用独立 ID，保存起止时间、时长、原始帧时间窗口、FPS、功耗、温度、每路采样有效性及原始时间戳。旧有仍在库中的有效记录全部进入历史列表，空记录不会替代它们。旧记录结束时刻由已有起点与保存时长重建，之前没有入库的读数无法恢复。
- 记录首页显示控制和历史列表。详情可查看分记录统计与完整时间轴，支持缩放、横拖、点击读数及确认删除。先选用同向实际功率计算均值和峰值。真实帧间隔和计数模式的已知采样窗口参与 FPS 平均，插值和实时缓存不参与统计。
- 无新增第三方依赖或复制代码。保留既有 libsu、SeriaHud、FPS Meter Android 及其声明。复杂报告、对比及导出留待第四阶段。
- SQLite 宿主测试通过真实 SQL 迁移、旧版 100 秒时间轴、新空记录过滤、短有效记录持久化、目标未识别时保存有效功耗、按 ID 取样及独立删除。模拟系统接口的 Shell 测试通过旧刷新率值按字段恢复、过期快照拒绝、DPI 与分辨率分别在无 APP 进程时 15 秒超时回退，以及分辨率主动撤销。
- `:app:testDebugUnitTest` 通过 51 项，验收版 Lint 为 0 个错误、37 个警告和 1 条提示。`assembleAcceptance` 成功，核验 Android 11 最低版本、Android 17 目标版本、ARM64、包对齐及与 0.3.5 相同的签名证书。
- APK 位于 `/workspace/shared/downloads/MONEX-Pulse-0.3.6-arm64.apk`，SHA-256 为 `74109d17fc93adaa9acab6ffce86c3852356c6eebd17264e17f89575e84f12b4`。直链匿名请求返回 HTTP 200 和 APK 二进制，零重定向，下载文件与本地产物逐字节相同。[下载 APK](https://monex-pulse-apk.tamecurry4.chatgpt.site/MONEX-Pulse-0.3.6-arm64.apk)
- Android 17／ColorOS 17 仍需真机验证升级后的旧限制恢复、两种主题与触控手势、15 秒回退、连续录制和后台运行、重启历史、游戏帧率及功耗。

## 0.3.5 · 精修二阶段

- 显示页、通知快捷面板及保存的显示方案共用刷新率控制器。档位由内置显示器在当前物理分辨率下的公开模式生成。点击档位提交系统请求，目标及活动物理模式分别显示。分辨率与 DPI 的应用按钮位于 DPI 与刷新率区段之间，成功提示短暂显示。
- 优先动态调用 Android DisplayManager 的系统模式投票，使用系统报告的模式 ID，并回读显示模式管理器的票据。Root 辅助进程在等待期间无轮询，回到桌面或打开其他应用无需重发命令。自动模式结束辅助进程并释放该票据。框架或厂商缺少这条通道时，使用内置显示器的 DisplayManager 首选模式和系统范围，写入前保存原策略，写入后回读。自动模式恢复仍由 Pulse 持有的设置，保留系统或其他软件后续修改的值。
- 系统投票依赖 ROM 的实现和面板能力。Root 辅助进程退出后，系统会释放它的投票。DisplayManager 首选模式可能受 ColorOS 应用级策略、省电、温控及驱动限制。0.3.5 仅能恢复自己保存过的原策略，0.3.4 及以前已经确认的刷新率设置作为升级时的系统基线。
- 新的安全事务只接受分辨率与 DPI，继续维护 15 秒确认、独立回退及上次 Root 事务恢复。事务协议保留旧日志格式以兼容升级。方案中的刷新率仍可保存和应用，使用独立控制器即时提交。
- 权限模式只保留 Root 和普通。删除 ADB／Shizuku 的授权、绑定、Provider、AIDL、依赖和开源条目，旧模式偏好自动读取为普通模式。权限页底部状态由 UID 0 的实际验证结果决定。既有悬浮窗、通知、电池优化和厂商后台配置流程沿用。
- 第三阶段 FPS、功耗、温度、曲线、监视窗、迷你窗、记录和监测服务继续使用原有采样代码。

### 开源调研

本版无新移植代码和运行时依赖，继续使用现有 libsu 6.0.0（Apache-2.0）。参考 Android 自带的 DisplayManager Shell 命令和系统模式投票实现，未复制其源码。[DisplayManagerShellCommand](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/services/core/java/com/android/server/display/DisplayManagerShellCommand.java) · [投票优先级](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/services/core/java/com/android/server/display/mode/Vote.java) · [SystemRequestObserver](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/services/core/java/com/android/server/display/mode/SystemRequestObserver.java)

| 候选源码 | 固定提交 | 许可与采纳情况 |
|---|---|---|
| [OnePlus-XHigh](https://github.com/JaxsonWang/OnePlus-XHigh) | `5c42e660` | 未查到明确覆盖全仓的许可。依赖固定事务号，部分档位依赖注入及内核扩展。 |
| [Force165hz-Oneplus-15-NoRoot](https://github.com/tryptz/Force165hz-Oneplus-15-NoRoot) | `76f907bd` | 未查到明确许可。按应用使用指定机型的厂商事务及档位映射。 |
| [OPD2515 Refresh Manager](https://github.com/Mokomis/opd2515-refresh-manager) | `9e57be30` | GPL-3.0。依赖指定机型的 Hook 及 Binder 接口。 |
| [Ember](https://github.com/Mokomis/ember) | `6ae67e41` | GPL-3.0。刷新率模块依赖指定机型的 Hook 和事务实现。 |
| [OnePlus LTPO Disable](https://github.com/Mitalnmt/Oneplus-LTPO-disable-unlock-fps-locking) | `d9f6f7fc` | Apache-2.0。使用系统模块和厂商配置修改，超出范围。 |
| [120Hz Oplus Force](https://github.com/Sairb1/120Hz-Oplus_force) | `2fce5638` | 未查到明确许可。主要修改设置数据库和机型相关配置。 |
| [Refresh Rate Switch](https://github.com/Lkxuii/refresh-rate-switch) | `384270f3` | MIT。使用平板专用闲时设置、Shizuku 和重复校准，未移植。 |

### 验收范围

- `:app:testDebugUnitTest` 通过 50 项，包含第三阶段的帧采样、功耗、监视窗和通知状态回归。刷新率测试覆盖可用档位、系统票据回读和自动模式按所有权恢复。
- 宿主夹具通过刷新率往返读写、竞争更新拒绝、默认显示器票据过滤、15 秒 DPI 自动回退及分辨率手动回退。两个回退用例都保留了同时设置的刷新率策略。这些测试使用模拟系统命令。
- ARM64 验收构建和 Lint 通过，Lint 0 错误、37 条警告和 1 条提示。APK 保留原签名证书、API 30／37、ARM64 单架构和 16 KiB 对齐，已核对 Manifest、DEX 和资产没有遗留授权组件。
- 本地 APK 位于 `/workspace/shared/downloads/MONEX-Pulse-0.3.5-arm64.apk`，SHA-256 为 `a01ca859df714a8b1164947db5e64d365f13f16377e7f0a2c8a3494b258ef5c3`。
- 已匿名核对 HTTPS 直链返回 HTTP 200，无跳转，下载文件与本地签名包逐字节一致。[下载 0.3.5 ARM64 APK](https://monex-pulse-apk.tamecurry4.chatgpt.site/MONEX-Pulse-0.3.5-arm64.apk)

Android 17／ColorOS 17 真机仍需检查桌面、系统设置、第三方应用、横竖屏游戏、应用切换及通知栏下的活动档位，验证自动恢复系统原策略，复测分辨率／DPI 全链路回退和第三阶段监测功能及开销。未在设备上确认厂商策略能被覆盖。

[第三阶段测试和源码记录](STAGE3-TEST.md)
