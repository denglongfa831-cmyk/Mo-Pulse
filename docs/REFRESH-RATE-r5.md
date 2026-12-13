# MoPulse 1.000 r5 · 刷新率底层返修

## 参考 APK 实际调用

用 JADX 1.5.5 反编译 `com.refreshrate.arc` 1.2，并用 Android SDK 的 `dexdump` 核对命令构造和执行入口。输入 APK 的 SHA-256 为 `05c972e17e934b7825808eeb7ea5fd9c4153d790ba4515a58c1ba151e894d0ed`。以下是对参考程序的分析记录。

1. `MainActivity` 枚举默认屏幕的 `Display.getSupportedModes()`，在排序展示前保存原枚举顺序中去重的刷新率。用户选择一个整数刷新率标签后，程序查找该标签在原序列中的零基索引 `i`。该索引来自应用数组，与 `Display.Mode.modeId`、SurfaceFlinger 的物理模式 ID 没有校验关系。
2. Root 和 Shizuku 分支均先发送 `service call SurfaceFlinger 1035 i32 <i>`，再依次发送 `settings put system user_refresh_rate <Hz>`、`settings put system peak_refresh_rate <Hz>`、`settings put system min_refresh_rate <Hz>` 和 `settings put secure miui_refresh_rate <Hz>`。选择 60 Hz 时，四项设置值均为整数 `60`。具体索引由设备上原始枚举顺序决定。
3. Root 分支向一个 `su` Shell 写入上述命令并等待退出。Shizuku 分支通过 `IUserService` 逐条调用 `Runtime.exec`。两条路径都缺少逐项的实际显示模式回读。APK 清单声明了 `ShizukuProvider` 与相关权限。控制路径未发现按 SDK 或厂商分支、刷新率维护循环，以及退出时复原策略的逻辑。
4. AOSP Android 17 中，1035 是 SurfaceFlinger 调试事务，受系统 UID 或 `android.permission.HARDWARE_TEST` 检查。第一个参数是 Int32 物理模式 ID。后续可选参数是 Int64 物理显示 ID 及两个 Float 渲染刷新率边界。缺省采用当前调度主显示和目标模式的帧率，并提交固定物理模式区间。成功后，SurfaceFlinger 会保留调试覆盖状态，常规显示策略请求会被拒绝。这能解释退出参考应用后仍可持续锁定的行为。Android 13 同号事务只读取模式 ID 和可选的显示 ID。现有材料无法确认 ColorOS 的对应实现、权限放行条件或 PJZ110 上具体接受了哪些命令。[AOSP 17 SurfaceFlinger](https://android.googlesource.com/platform/frameworks/native/+/refs/tags/android-17.0.0_r1/services/surfaceflinger/SurfaceFlinger.cpp) · [AOSP 13 SurfaceFlinger](https://android.googlesource.com/platform/frameworks/native/+/refs/tags/android-13.0.0_r1/services/surfaceflinger/SurfaceFlinger.cpp)

参考 APK 内未找到可供移植的开源授权，未引入该应用源码、资源或 Shizuku 依赖。

## MoPulse 实现

r4 通过 SettingsProvider 提交最低、最高和有限的厂商刷新率设置。这些设置属于系统的策略输入，系统仍可在切换应用时选择其他活动模式。PJZ110 上具体由哪条厂商策略覆盖需要设备日志确认。

r5 在保留原有系统刷新率策略输入的基础上，对明确声明支持 `STORE_MODE`、读取和恢复命令的系统调用 `cmd display set-user-preferred-display-mode W H Hz 0 false`。这是系统显示服务的默认显示器级偏好，与 MoPulse 的窗口生命周期独立。只使用当前活动物理尺寸及其原生档位，遇到其他分辨率的既有系统偏好时保留该偏好。缺少接口时仍使用 r4 的受限策略路径。该接口的 `false` 参数禁止写入 DisplayManager 存储的用户模式偏好，固件层面的行为仍取决于设备。[显示命令](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r1/services/core/java/com/android/server/display/DisplayManagerShellCommand.java) · [显示服务](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r1/services/core/java/com/android/server/display/DisplayManagerService.java)

在 Root 切换前读取 SurfaceFlinger 的已知调试字段。检测到外部调试覆盖时停止本次切换并说明原因。ROM 隐藏字段时状态为未知。应用不会设置或清除该调试覆盖。

「系统默认」仅在值仍与本应用写入凭据吻合时恢复。原偏好为空时调用显示服务的 reset 命令载入系统已存偏好，原偏好有值时恢复原值。部分失败执行有条件回退。刷新率偏好读回与 `Display.Mode` 当前活动模式分别核验，UI 仍区分目标与当前 Hz。LTPO 面板内部刷新行为由设备控制。

继续使用现有 Glasmio 0.1.6 及 r4 的 akiHz 兼容设置映射（MIT，`bba20c7569b2f73f38e6f2ced64d727a3122c21e`）。本次未新增第三方依赖。[原有开源复用](REFRESH-RATE-r4.md)

## 已执行的测试

| 检查 | 结果 |
|---|---|
| Gradle `assembleAcceptance`、`testDebugUnitTest`、`lintAcceptance` | 构建成功，61 项测试通过，Lint 0 个错误、46 个警告 |
| 从成品 APK 提取并运行刷新率脚本 | 验证 Root 与用户门槛、参数校验、接口探测、小数档位、外部变更保护、部分失败回退和系统默认恢复 |
| 从成品 APK 提取并运行显示守护脚本 | 分辨率独立恢复、DPI 独立超时回退、确认保留、异常恢复及部分写入回退通过。宿主测试中的 DPI 回退为 15.36 秒 |
| APK 签名、ABI、对齐与内容 | 包名延续，签名证书同 r4，仅 ARM64，16 KB ZIP 对齐通过。分辨率／DPI 守护脚本及原生库与 r4 一致 |

宿主测试中的 Android 服务由测试替身提供。APK 位于 `/workspace/shared/downloads/MoPulse-1.000-arm64-r5.apk`，SHA-256 为 `8bdd6a53152d9cddd2b7381ff99dfdf8862412429c2cf30761fae29338743833`。

## PJZ110 真机待验收

Android 17 + ColorOS 17 的实际显示服务能力、全局模式切换和物理刷新率未在当前环境验证。应在目标设备授权 Root 后选择 60 Hz，分别在桌面、第三方应用、系统设置、MoPulse 后台及解锁后核对活动刷新率。再测试其他原生档位与「系统默认」。若设备支持 `cmd display get-active-mode 0`，可用其活动模式读回与系统刷新率叠层交叉核验，并记录目标和活动值。仅 SettingsProvider 值变化不构成验收通过。
