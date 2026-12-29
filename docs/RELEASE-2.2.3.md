# MoPulse 2.2.3 发布核验

[2.2.2 基线](https://github.com/denglongfa831-cmyk/Mo-Pulse/tree/v2.2.2) · [2.2.3 构建源码](https://github.com/denglongfa831-cmyk/Mo-Pulse/commit/6763d4d0d6a081ce38719ae782dce54f9bb359dc) · [正式构建](https://github.com/denglongfa831-cmyk/Mo-Pulse/actions/runs/52507306722)

## 从 2.2.2 升级的改动范围

| 子系统 | 沿用的路径 | 2.2.3 的改动 |
|---|---|---|
| 授权 | PermissionManager 和 ExecutionIdentity，独立通道及恢复凭据 | HardwareRead 在执行端再次核对 UID，DeviceAbilities 按来源区分检测、可用、缺测、不支持、断开 |
| 显示 | DisplaySession、DisplayController、RatePolicy 和独立看门狗 | GameDisplay 串行处理进出游戏，按通道和字段核对进入前值、应用值及当前值 |
| 采样 | MonitorService 中的帧采样、电池采样及 MonitorRuntime 缓存 | HardwareSampler 复用采样通道，Insights 按呈现时间对齐放电区间 |
| 游戏识别 | GameWatch、ReplaySettings、SmartPreferences 及现有录制服务 | GameProfiles 合并全局偏好与单个游戏的覆盖项，沿用前台识别结果 |
| 存储和报告 | CaptureRecorder、CaptureReport、CaptureExport 和联动曲线 | 迁移 v6、峰值 PSS、目标帧率评分、异常关联、硬件曲线与 CSV 原始字段 |
| 界面 | Glasmio 0.1.7、原五项导航和悬浮监视窗 | ProPages 复用列表行、模块、分段和弹窗，按读数选择核心列表、频率网格或汇总 |

## 权限与恢复

权限入口可检查 UID 和重新检测节点。显示控制先核验授权、前台用户、系统命令及参数。游戏切换复用 GameWatch 与监测中的前台快照。进入需持续确认约 1.2 秒，退出需持续观察其他应用约 5 秒，实际触发还取决于前台轮询间隔。通知栏及无法确认的焦点不作为退出证据。回放沿用原有的 30 秒保护期。录制与回放同时运行时优先普通录屏画质。

游戏刷新率策略按执行身份单独保存操作凭据。只有适配的 Root 环境允许物理模式请求。分辨率与 DPI 逐项提交给原有看门狗。请允许「游戏显示确认」通知，在 15 秒内选择「保留」或「回退」。退出时也要确认恢复，超时会回到此次操作前的值。断电、断开授权或系统终止进程时不能保证立即恢复。恢复原通道并打开应用，核对显示安全状态和待恢复项。不要清除应用数据。

## 数据与统计口径

- 硬件批量读取复用电池通道。CPU 取 /proc/stat 相邻计数差，扣除 idle 和 iowait，不重复累加 guest。核心频率读取 scaling_cur_freq，单位 kHz。GPU 优先使用高通 KGSL 的频率、型号和 gpu_busy_percentage。没有 KGSL 时，仅在明确标识为 GPU 或 Mali 的 devfreq 目录中尝试读取频率。温度只认明确的 CPU、GPU 热区，毫摄氏度转为摄氏度，同类多区取最高值。PSS 来自目标包的 meminfo，按 MiB 显示。
- 低开销硬件读数的目标间隔约 1–2 秒。热区、PSS 和剩余能量分频采集。读数过慢时降低采样频率。初次连续缺测的节点暂停探测，已支持的节点短暂缺测保留位置。重新检测或重连后可更新能力。
- 只在连续、同一时间基准的电池放电段上对完整呈现帧区间积分，跨越缺口、重复帧和区间平均功率不参加配对。相邻放电读数最多相隔 3.5 秒。FPS/W 为有效帧数除以同期焦耳数，mJ/帧为反向比值乘 1000。整机续航优先用系统剩余能量计数器（nWh），除以近期 60–90 秒连续有效的平均放电功耗，波动系数超过 40% 或能量无效时不显示。返回能效页时，可查看最近 60 秒内的放电采样，标注来源和距今秒数。该快照不参与统计。
- 评分只使用隔离采样记录和记录时明确配置的游戏目标 FPS。至少 30 秒逐帧时间、70% 时间覆盖、300 帧、15 个有效帧率读数、5 个温度样本，且需具备 1% Low。各项线性计分，限制在零到满分之间。

| 项目 | 满分 | 计分 |
|---|---:|---|
| 帧率达成率 | 30 | 平均 FPS / 目标 |
| 帧率稳定性 | 25 | 变异系数从 0 增至 30% 时由满分降到 0 |
| 1% Low | 20 | 最慢 1% 帧的平均间隔换算 FPS / 目标 |
| 卡顿 | 15 | 每分钟间隔 ≥50 ms 的帧从 0 增至 30 次时降到 0 |
| 发热 | 10 | 最高电池温度从 38 增至 48 ℃ 时降到 0 |

总分四舍五入，95、90、80、70、60 分依次为 S+、S、A、B、C 的下限，低于 60 为 D。不同目标或统计口径不直接比较评分。能效和 GPU 读数不参与评分。

异常事件标出低于目标或有效均值 75% 的帧率、相邻两秒内重复出现的长帧，以及高于平均放电功耗 1.6 倍且超出均值 2 W 的采样。硬件共现只作线索。游标列出附近读数及其各自的实际采样时刻。

数据库从 v5 增量升级到 v6，新增可空硬件 JSON 与目标帧率。此前的升级路径保留。原始 CSV 末列增加 hardware_json，旧记录留空。游戏配置另存，未覆盖的选项仍从原有偏好读取。

## 交付与验证

- 正式包为 [MoPulse-2.2.3.apk](https://github.com/denglongfa831-cmyk/Mo-Pulse/releases/download/v2.2.3/MoPulse-2.2.3.apk)，8,324,900 字节，ARM64，最低 API 33，目标 API 37。包名 `com.moqiu.monex.pulse`，版本代码 227，上一版为 226。
- 文件 SHA-256 为 `cf10e3510a03c02267499d9501fb3e265c619f092b33c841e5104920fe313b74`。
- APK v3 签名证书 SHA-256 为 `62b7df24237b3e451aaafb3665c474a4abbf969ff9124e6bded14bcb2cb8bc94`，与 2.2.2 相同。由原 main 工作流使用 GitHub Secrets 签名。使用 Build Tools 37.0.0 检查包信息、签名和 zipalign -P 16，并检查 4 个原生库的 ELF LOAD 段。全部通过。[附件上传与回读校验](https://github.com/denglongfa831-cmyk/Mo-Pulse/actions/runs/52508297878)通过。
- 本地 JVM 测试 34 个类、176 项通过，包含身份校验、频率和温度单位、CPU 计数回退、短时缺测、进入和退出游戏、功耗缺口、评分门槛与续航。最终构建提交在 GitHub Actions 重新通过 testDebugUnitTest、lintRelease 与 assembleRelease，保留 R8 与资源裁剪。
- 本地 Release Lint 为 0 错误、88 警告。46 项为 KTX 写法建议，另有 libadb-android 3.1.1 的证书信任检查警告、绘制时分配和回放对象静态引用提示。回放对象保存 applicationContext，服务销毁时清理引用。仍需真机检查长时内存和后台释放。
- 主机 SQLite 测试覆盖 v1 至 v5 分别迁移到 v6，核对旧数据、收藏、备注、CSV 查询与级联删除。可运行 `python tools/verify-capture-migration.py` 复查。
- 模拟硬件节点和 dumpsys 测试覆盖 UID 0、2000 和身份不符。四种授权身份分别运行显示回退脚本，覆盖超时、部分写入、进程退出、用户改动和启动标识变化。对正式 APK 内的刷新率脚本执行了模拟读写和恢复测试。以上结果仅适用于模拟数据源。
- 录制偏好迁移和分开存储检查通过。128 MiB JVM 堆下，关闭回放环形缓存后逐帧读回两个模拟快照，每个快照 120 秒、14,401 帧、1,200,480,000 字节。此测试不涉及硬件编码、音视频同步或实际耗电。
- 128 MiB JVM 堆下，四种特权身份各模拟 1 小时、8 核、120 FPS、4 W，包含 UID 不符、重复时间戳、频率暂缺、重复帧和 3 秒功率缺口。各组都只配对 431,640 帧，结果均为 30 FPS/W、约 33.33 mJ/帧。模拟时间不代表实际后台运行时长。

### 重复运行

在 JDK 21 与项目指定的 Android SDK 环境中运行。录制缓存测试需要约 3.5 GB 空间。脚本使用隔离的模拟节点与系统服务。

```sh
./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease
./gradlew -I tools/verify-monitoring.gradle :app:verifyMonitoring
./gradlew -I tools/verify-recording.gradle :app:verifyRecording
python3 tools/verify-capture-migration.py
python3 tools/verify-hardware-read.py
python3 tools/verify-refresh-policy.py --apk releases/MoPulse-2.2.3.apk
python3 tools/verify-display-guard.py
python3 tools/verify-display-guard.py --shizuku
python3 tools/verify-display-guard.py --adb
python3 tools/verify-display-guard.py --shizuku --adb
```

### 安装与界面检查

首轮 [Android 14 测试](https://github.com/denglongfa831-cmyk/Mo-Pulse/actions/runs/52454979585)完成覆盖安装，随后截图时 ADB 中断。[Android 13 测试镜像](https://github.com/denglongfa831-cmyk/Mo-Pulse/actions/runs/52455833323)只支持 x86_64，无法安装 ARM64 包。

[Android 14 Vulkan 复测](https://github.com/denglongfa831-cmyk/Mo-Pulse/actions/runs/52456254098)在普通模式下通过。检查了首页、游戏配置、设备能力、深色大字体和录屏磁贴截图。发现窄屏上包名占用名称区域，部分画质选项需要横向滑动。随后将名称和摘要分行、较长的选项组改为自适应网格。

[Android 14 普通模式操作测试](https://github.com/denglongfa831-cmyk/Mo-Pulse/actions/runs/52505749472)在第一轮布局修正后通过。使用模拟器自带的 Calendar 作为配置对象，确认添加、节能画质、强停重开后的保留与移除，并打开录制页和监测页。[Android 17 首轮](https://github.com/denglongfa831-cmyk/Mo-Pulse/actions/runs/52506207000)覆盖安装、保存和强停重开后读取成功，脚本未找到下方的移除项。大字体截图中配置摘要被固定高度裁掉，已改为内容自适应行高，并收紧编辑页标题区域。

[最终 APK 首轮双系统复测](https://github.com/denglongfa831-cmyk/Mo-Pulse/actions/runs/52507381070)均完成 226 → 227 覆盖安装。Android 14 录屏预设点击保存后仍停留在编辑页，强停重开后未保存。Android 17 保存并重开后，深色 1.3 倍字体下摘要已完整显示。滚动后截图能看到移除按钮，但 UI 自动化返回了底层列表。首轮未全程通过。

以下截图来自 Android 17 模拟器上的 2.2.3 签名包。使用普通模式，配置对象为测试镜像自带的日历应用。

| 首页 | 独立录制预设 | 重启应用后，深色与 1.3 倍字体 |
|---|---|---|
| ![首页](2.2.3/home.png) | ![配置编辑](2.2.3/profile.png) | ![配置摘要](2.2.3/reload.png) |

[按控件复测](https://github.com/denglongfa831-cmyk/Mo-Pulse/actions/runs/52508793999)使用上述 SHA-256 的正式包，API 34 和 37 两个任务均通过。确认版本从 226 更新至 227。保存前等待滚动结束，确认返回配置列表、强停重开后仍显示「节能」，点击移除后列表恢复到 0 项。检查了普通模式设备能力页与横向布局。两台模拟器均未预置真实用户的历史记录。

![Android 17 普通模式，横向显示设备能力](2.2.3/wide.png)

[另一组坐标点击测试](https://github.com/denglongfa831-cmyk/Mo-Pulse/actions/runs/52508873934)在两台模拟器上均未通过移除后重启的空列表断言。Android 14 截图显示移除项在取坐标和点击前后发生了垂直位移。此组无法确认点击生效，移除后的持久性与滚动中的触控仍待真机验证。

### 一加 13 / Android 17 / ColorOS 17 待验收

本次没有连接真实手机。模拟器使用 x86_64 镜像的 ARM64 转译，未覆盖厂商系统或真实游戏负载。以下项目尚未完成真机验收。

| 场景 | 重点核对 |
|---|---|
| 存量安装 | 在有自定义预设、游戏名单、收藏、备注、视频和长记录的 2.2.2 上覆盖安装。核对记录数量、历史曲线和视频路径 |
| 直接 Root 与两种 Shizuku、无线 ADB | 切换及断开重连，核对各通道执行 UID、旧凭据隔离、能力重新检测和悬浮窗补位。普通模式检查录屏与回放 |
| 游戏进退 | 双游戏切换、通知栏、画中画、闪退、锁屏、重启和权限中断。核对只恢复本次改动，手动监测和显示设置不被覆盖 |
| 显示 | 逐项验证进入与退出时的确认、15 秒超时回退、断连后恢复。分别核对刷新率策略读回和物理模式，保留用户主动调整的值 |
| 数据准确度 | 对照系统逐帧时间、CPU 计数、KGSL 节点、热区、进程 PSS 和双电芯放电数据。测量缺口、边充边玩、不同帧率目标和长时间稳定放电 |
| 回归与资源 | 验证硬件编码、内录、回放、磁贴、开机识别、联动报告、2～4 条对比、长图、CSV、批量导出与分享。长时游戏对照监测开关前后的资源占用、耗电和退出后后台释放 |
