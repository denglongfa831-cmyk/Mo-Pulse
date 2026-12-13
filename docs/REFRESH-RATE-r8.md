# MoPulse 1.000 r8 · 第六阶段全局刷新率专项验收

## 查到的事实

r7 主工程没有使用 preferredRefreshRate、preferredDisplayModeId 或 Surface.setFrameRate 设置刷新率。它本来就写入 Settings.System 的上下限，但只允许用户 0，还同时设置了不持久化的默认屏幕偏好，并用应用前台的 Display.Mode 观察结果。仅凭这些不能证明跨应用生效。没有 PJZ110 现场的系统投票及后台读数，不能断言这条临时偏好就是返回 120 Hz 的原因。

## 本次变更

- RefreshRateController.kt、NativeRateKeys.kt、PrivilegedCommands.kt、refresh-rate-policy.sh。沿用 su、libsu 和 UID 0 检查。将应用所在 Android 用户和 am get-current-user 交叉核对，每次写入前复查。用户不符时拒绝，非所有者禁止更改全局命名空间和其他用户的偏好。
- 使用活动物理分辨率对应的原生模式，不推算 LTPO 档位。点击直接请求系统限制，两个键均以原生 Hz 为目标，已经相等的字段免写。先降或清除下限再降上限，升档先提升上限再提高下限。新请求不再设置临时显示偏好，保留旧版凭据的恢复路径。
- 在应用私有 SharedPreferences 持久化初始快照与每个字段的原值、目标值和待处理标记。恢复时仅处理仍匹配凭据的值，原缺失键执行删除。局部失败按逆序撤销本次写入，晚到的系统覆盖会触发复核并尝试撤销剩余写入。外部修改不强制覆盖。Root 丢失、进程中断或无法核对时可能需要在重新授权后点系统默认完成恢复。
- 将请求值、系统策略回读、DisplayManager 活动模式分别呈现。读取 SurfaceFlinger 的 Pacesetter Display activeMode.vsyncRate 作交叉检查，无法识别则仅使用 Display.Mode。模式和垂直同步频率均不能充当游戏 FPS 或面板瞬时物理测量。
- MainActivity.onStop 在已取得控制凭据时安排一次约 1.4 秒后的只读检查。若进程仍在、屏幕亮起且没有修改任务，尝试记录后台不一致，下次检查提示。没有循环写入、常驻服务或额外悬浮窗。进程结束不主动清除系统字段，也无法阻止系统重新调度。
- 保留 Glasmio、Liquid Glass 选择条和所有页面布局，刷新率不经过显示安全确认。分辨率与 DPI 的守护脚本未改。

## 厂商适配和来源

继续使用 anlaki 的 [akiHz](https://github.com/anlaki-py/akihz/tree/bba20c7569b2f73f38e6f2ced64d727a3122c21e) 已移植的键目录和数值映射子集，MIT 许可和署名保留在 assets/opensource。未引入新依赖。

对照本地 AOSP DisplayModeDirector.java、DisplayManagerShellCommand.java，以及 OnePlus-XHigh 5c42e660、Force165hz-Oneplus-15-NoRoot 76f907bd 和 refresh-rate-switch 384270f3 的源码。仅研究，未移植其代码。Oplus 有单独的配置表和应用策略，私有模式枚举的对应关系并不通用。对 OPPO、OnePlus、Oplus、realme 探测系统及安全命名空间的 user_refresh_rate，仅在已存在且原值匹配当前原生档位时才尝试按 Hz 写入。该判据仍需真机确认。oplus_customize_screen_refresh_rate 仅备份读取，遇到冲突引导核对系统应用设置。没有改写配置表、私有枚举、温控、驱动或固定 Binder 编号。厂商投票、低电量、温控或动态刷新可能优先于用户限制，不能保证强制覆盖。

## 参数前后对照

下表为 tools/verify-refresh-policy.py 的主机隔离测试，使用 Android 服务替身。每行独立执行，用户 10。单位 Hz，顺序为最低值 / 最高值。

| 请求 | 原始 | 写入后 | 恢复默认后 | 真机实际 |
|---|---|---|---|---|
| 60 | 缺失 / 120 | 60 / 60 | 缺失 / 120 | 未测 |
| 90 | 缺失 / 120 | 90 / 90 | 缺失 / 120 | 未测 |
| 120 | 缺失 / 120 | 120 / 120 | 缺失 / 120 | 未测 |
| 119.88 | 缺失 / 120 | 119.88 / 119.88 | 缺失 / 120 | 未测 |

## 真机验收

本次没有连接 Android 真机。所有档位的 Root 写入、实际面板读数、桌面滑动、系统设置、通知中心、第三方应用、游戏、最近任务、后台、锁屏解锁、结束进程、重启应用后恢复原值均未验证。应只测试设备实际列出的选项，用独立于 MoPulse 前台的显示探针观察系统模式与设置回读。若退出后立即恢复 120 Hz，跨应用验收失败。未测试真实设备能耗及长时间稳定性。

## 构建和校验

Gradle 验收构建成功。68 项 JVM 测试通过，无跳过。Lint 为 0 个错误、46 个警告，包含 SharedPreferences 编辑风格建议。APK 的签名证书与 r7 一致，16 KB 对齐通过，原生库和安全守护脚本与 r7 逐字节一致。成品脚本隔离测试通过，单独 DPI 在主机替身环境下 15.23 秒恢复。APK SHA-256 为 5a1c9e961ca8b210727e99e95c723b1afc7456a056cceabe14ef73f80fcc0397。
