# MoPulse 1.000 r10 · ColorOS 智能模式专项验收

r8 真机反馈为系统 min/peak 已到 60，退到桌面被改写为 120。未能从云端确认是否由桌面独立配置触发。r9 为内部中间构建，交付 r10，版本代码 23。

## 控制路径

经用户本轮明确授权，1035 仅在 Android 17、Oplus 系列、主用户、有 Root 且前台用户匹配时使用。见 display/PhysicalRate.kt、RefreshRateController.kt、NativeRateKeys.kt 及 resources/refresh-rate-policy.sh。未增加依赖，延续 akiHz 的 MIT 授权键映射和 libsu。检查了 OnePlus-XHigh 的示例格式和 [AOSP Android 17 的 SurfaceFlinger.cpp](https://android.googlesource.com/platform/frameworks/native/+/refs/tags/android-17.0.0_r1/services/surfaceflinger/SurfaceFlinger.cpp)，没有拷贝该工具源码。

先依据 Display 支持的原生分辨率和刷新率验档，再从 SurfaceFlinger 的 Pacesetter Display 读取 activeMode 和 displayModes。按屏幕、尺寸和频率匹配，重复时优先同组的唯一模式。保存原始模式、目标模式及设置快照，Root 脚本在调用前重新比对模式表，只发送枚举出的 id。切换后核对活动 ID、屏幕及频率。已有外部覆盖时拒绝接管。未识别调试状态或不能唯一映射时只走系统设置路径。

Oplus 同步请求 system 和 secure 的 min_refresh_rate、peak_refresh_rate，并补写 system 的 user_refresh_rate。已存在的非 Hz 枚举不强改。写入采用顺序事务并读回校验，失败尝试回滚。系统默认仅恢复仍匹配写入凭据的键，原本缺失则删除。用于判断桌面配置的命令只查默认 HOME 包在两个设置空间中的明确映射，私有数据库、隐藏白名单和规则优先级无法核实。

ContentObserver 在进程存活且持有凭据时工作，事件合并 650 ms，针对向上改写重试，间隔至少 3 秒，每分钟最多 3 次。省电、屏幕关闭、温度状态达到中度、权限丢失、显示事务进行中均不重试。不保证被杀后继续监听。设置通知无法判别系统或用户，手动调高前请先恢复系统默认。

## 重要限制

再次向 1035 请求原始模式，能请求回到原物理 ID，但 AOSP 在成功时仍置调试覆盖标记，可能导致常规显示策略和节能调度不生效。未发送未枚举的 0 或 -1 作为复位命令。若提示覆盖未解除，请重启设备，再点系统默认检查。若无法还原原模式，请先重启再恢复默认。没有修改温控、驱动或内核。建议先短时试用，不要直接长时间锁定高刷。

## 验证范围

隔离测试使用替身，模拟 120 Hz 的物理 ID 为 83，60 Hz 为 14，验证目标请求和恢复请求，拒绝错误尺寸、失效的屏幕 ID、直接传入 Hz。模拟初始 system 下限和上限均为 120、其余三键缺失，写入后五键均为 60，恢复后原三键缺失。另测末键写入失败回滚、桌面显式映射、不同用户及小数档位。

云端无 PJZ110 真机。智能模式下选择 60 Hz 后回桌面滑动、应用切换、锁屏解锁、结束进程、恢复智能调度均未验证。其他原生档位同样待验，不能将替身结果作为实际屏幕读数。若仍恢复 120 Hz，专项验收失败。

编译成功，71 项 JVM 测试通过，Lint 0 错误、52 警告。验收包与 r8 同证书，原生库和显示守护脚本逐字节一致。打包后的脚本通过隔离回归，DPI 单独超时回退耗时 15.28 秒。未验证真机。SHA-256 为 2047465cc8b9a2067dc084bedd9875e467d7479efe55c396d9723f5047c05239。
