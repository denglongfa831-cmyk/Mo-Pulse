# MoPulse 本机无线调试

本次权限管理重构基于 Mo-Pulse 默认分支 5da70170e8179ccb0f25aece18bbf79757b67958。仅交付源码。

## 首次授权

1. 连接可信 Wi-Fi，启用系统开发者选项。在权限管理选择 ADB 模式，允许通知。若单独关闭了「无线调试配对」通知类别，请在系统中重新启用。
2. 点「打开开发者选项」。Android 17 如提示本地网络权限，请允许。应用启动最长 150 秒的配对前台服务，发送通知后进入系统设置。
3. 打开无线调试。若已配对，应用会优先尝试重连。首次使用或授权失效时，选择「使用配对码配对设备」，保持窗口开启，在通知中回复六位数字。配对成功后应用重新发现连接服务并验证 Shell UID 2000。
4. 发现超时会自动重试。配对码错误或过期时，重新打开系统配对窗口并回复新码。整个会话超时后可再次点「打开开发者选项」。
5. 关闭系统无线调试或切换工作模式可断开。要撤销授权，请在系统无线调试中忘记 MoPulse。密钥保存在 Android Keystore 中，重连仍须验证 UID。

## 功能边界

| 功能 | Root | ADB | 普通 |
|---|---|---|---|
| 基础设备、电池、实际刷新率 | 读取 | 读取 | 读取 |
| 分辨率、DPI、预设、自动匹配、方案及恢复 | UID 0 看门狗 | UID 2000 独立看门狗通过后 | 不写入 |
| 原生刷新率档位与默认恢复 | 保留原五字段与 1035 路径 | 检查 Shell 权限，写入并回读 system 最小值、峰值，核对物理模式 | 只读 |
| FPS、电流、电压、温度、功耗和曲线 | 依数据源 | 依数据源 | 无专业采样 |
| 自定义时长、历史报告、对比及导出 | 专业模式 | 专业模式 | 不开放 |
| 悬浮及顶部迷你监视窗、通知控制、磁贴 | 授权及系统检查 | 需活动连接和系统检查 | 不开放 |

## 实现与安全

- PermissionManager 分开维护 Root 和 ADB。Backend 统一只读、显示事务、监测与收起通知栏。ADB 仅用 Android NSD 查找本机 _adb-tls-pairing 与 _adb-tls-connect，连接目标固定 127.0.0.1。无入站网络服务，不接受自定义命令。通知回复使用显式、非导出的短时前台服务，配对码不进偏好、日志和可保存的 Compose 状态。
- 使用 Android Keystore 应用专属 RSA 2048 位密钥和证书，libadb 负责配对与会话。命令通过固定的原始流入口发送，参数逐个引用，随机尾标校验完整性，检查返回值、权限错误与输出上限。后台执行并复用连接，建连、打开采样通道及心跳实际执行 id -u。失败后清除 ADB 授权，停止依赖会话的操作。应用侧超时会取消等待，底层库若阻塞在不可中断的套接字读取，线程释放可能延迟。
- 分辨率和 DPI 使用同一经过测试的事务协议，Root 目录保持不变。Shell 仅用 /data/local/tmp/mopulse-display-shell，检查所有者和 0700 权限，拒绝链接与不明确的原始快照。使用 setsid、忽略挂断信号和脱离标准输入输出的工作进程。先备份实际覆盖值，核验 PID、会话、启动时刻和开机标识，写入前同步，再写入并回读。未确认时工作进程自行回退。若系统同时杀掉看门狗或整机重启，无法保证即时回退，应恢复原模式授权，打开显示安全页核查日志并重试。存在未完成事务时勿清除应用数据。
- 刷新率策略与 15 秒事务分离。ADB 不调用 SurfaceFlinger 1035。可选档位来自当前物理尺寸的 Display.Mode。点选后在后台校验权限并备份，按预期值比较后修改，回读两字段。仅在当前分辨率、SurfaceFlinger 活动模式和系统报告频率吻合时确认当前物理档位。这不能证明游戏 FPS 或持续全局锁定。切换特权模式前请用原模式恢复系统默认。ADB 恢复保留已被外部改动的字段。
- 监测沿用前台应用和图层归属、SurfaceFlinger latency、TimeStats 增量、Perfetto FrameTimeline、适用时的 HWUI FrameStats。电池采集复用 BatteryManager、系统广播、可读的 power_supply 节点和电荷计数。缺失样本不进入统计。应用历史与方案没有执行破坏性迁移。
- Glasmio 0.1.6 的调用关系见 [GLASMIO.md](GLASMIO.md)。未改主题、采样、折射、动画或本地 Maven 包。

## 依赖与再分发

直接引入 libadb-android 3.1.1（选 Apache-2.0，保留 BSD、MIT 等声明）和 Conscrypt Android 2.5.3（Apache-2.0）。传递引入 bcprov-jdk15to18 1.81（Bouncy Castle License）和 spake2-android 2.2.1（LGPL-3.0）。均未修改。项目详情、许可证和 NOTICE 见 app/src/main/assets/opensource。未引入 Shizuku。

SPAKE2 对应源码为 [spake2-java 2.2.1](https://github.com/MuntashirAkon/spake2-java/tree/2.2.1) 及其 [spake2-c 子模块](https://github.com/MuntashirAkon/spake2-c/tree/0d15933e5ba3e662cb01245a7ac0dc9fca3eac31)。允许为调试修改版库进行逆向工程。可递归获取对应源码，在本地构建修改后的 Android 库，替换传递依赖并更新锁文件后用本项目源码重新链接。若后续分发二进制，请同步提供相应库源码、重新链接所需材料及 LGPL/GPL 文本。

## 非 APK 验证与设备验收

容器没有 Android 真机。Gradle Wrapper 下载连接受阻，改用独立 Kotlin 2.4.10、Compose 编译插件、Android 17 的 Robolectric android-all 及锁定的编译依赖，使用临时 R 和 BuildConfig 常量替代构建生成类。主源码和测试源码通过独立编译，JUnit 4.13.2 共 77 项测试通过。此检查不覆盖 AGP 资源合并、签名、R8 或安装。未构建 APK。

可在项目根目录运行以下隔离测试，均不访问真实设备。

```sh
python3 tools/verify-display-guard.py
python3 tools/verify-display-guard.py --adb
python3 tools/verify-refresh-policy.py
```

已验证两种身份隔离、分辨率单独撤销、DPI 超时、组合确认、进程死亡和开机标识变化后的恢复、部分写入失败以及 Shell 异常快照拒绝。刷新率夹具覆盖两种字段、原 Root 五字段、ADB 拒绝写入、外部修改、回读与恢复。ARM64 原生库检查显示 Conscrypt 和 SPAKE2 的 ELF LOAD 段按 16 KiB 对齐。

仍需 Android 13、Android 17 和 ColorOS 17 真机逐项验收。

- 通知配对、回复早于发现、错误码后重试、端口轮换、Keystore 签名、撤销重连、拒绝权限、断网和切换模式。
- 在有独立恢复途径的测试机上验证 SELinux、主用户限制、断开无线调试、强停应用、杀看门狗及重启。分别核对原始 wm 覆盖值、15 秒超时与确认保留。
- 一加 13 回归原 Root 锁定。ADB 下分别记录请求、策略回读、Display.Mode、SurfaceFlinger 活动模式及跨应用行为。
- 对照真实游戏逐项验证帧源、功耗方向与单位、缺测、后台采样、录制时长、历史对比及导出。检查悬浮窗、通知、磁贴及 Glasmio 深浅色和按压拖动效果。
