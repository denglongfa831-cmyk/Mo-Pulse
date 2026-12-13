# MoPulse 1.000 r4 原生刷新率控制

## 控制与读数

显示页从 Android 的 `Display.Mode` 取实际活动物理分辨率及原生档位。首页、监测与悬浮监视窗采用同一活动模式读数。性能记录捕获开始时的读数，既有报告继续读取历史快照。WindowManager 逻辑分辨率覆盖和物理模式是不同的数据，逻辑覆盖会触发刷新；只有活动物理模式变化时才需要更换其原生档位组。小数档位保留原始参数。LTPO 面板未上报的瞬时内部帧率无法从标准 Display API 获取。

点击在工作线程调用经 UID 0 验证的 Root Shell。AOSP DisplayModeDirector 监听 SettingsProvider 的 `peak_refresh_rate` 和 `min_refresh_rate`，并生成系统级显示模式投票。akiHz 的厂商条目只处理既有且能识别格式的键，兼容性取决于设备系统。策略可以随应用退出继续保留，系统仍可能因其他显示投票、厂商逻辑、省电和热状态选择别的刷新率。屏幕当前数字始终来自活动模式。只有策略回读相符且活动模式达到目标时，界面才选中对应档位。匹配的是面板模式读数，游戏 FPS 另取帧采样服务。

应用保存修改前的值及写入凭据。系统默认只恢复仍匹配过往写入的字段，保留其他软件更改。部分失败时脚本尝试恢复本次已写入的字段；进程中断后仍可使用收到的凭据执行恢复。新的档位选择覆盖尚未执行的旧选择，执行中的命令结束后按最新请求处理。没有刷新率后台重写或倒计时，分辨率及 DPI 继续运行原独立看门狗。

[AOSP Android 16 DisplayModeDirector](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-16.0.0_r1/services/core/java/com/android/server/display/mode/DisplayModeDirector.java)

## 开源源码

| 来源 | 版本及文件 | 采用范围 |
|---|---|---|
| akiHz，anlaki，MIT | `bba20c7569b2f73f38e6f2ced64d727a3122c21e` 的 `OemSettingsStrategy.kt`、`OemKeyCatalog.kt`、`RefreshRateSettingValue.kt` | 直接改编厂商路由、原生锁定键及模式值映射至 `NativeRateKeys.kt`。只取支持范围内的键，并扩展为保留原生小数档位。继续使用 MoPulse 的 Root 后端、显示读数和 Glasmio。原始 MIT 许可证已随 APK 和源码附带。 |
| Dfps，Apache-2.0 | `f84866c1ff1518da72037056844cb0917a941904` 的 `source/utils/misc_android.cpp`、`source/modules/dynamic_fps.cpp` | 评估。其 SurfaceFlinger 路径使用固定事务号 1035/1036，Android 13 及以上的厂商兼容性不足。未集成。 |
| OnePlus XHigh | `5c42e660e8f3f0223d55dbc9a17312f348cc8a5c` 的 `RefreshRateVoteCli.java`、`RootGuardController.java` | 评估。依赖 Oplus 屏幕模式服务、机型专用 vote，以及部分场景的固定事务号。所查提交未找到明确源码许可证。未集成。 |

[akiHz 源码](https://github.com/anlaki-py/akihz/tree/bba20c7569b2f73f38e6f2ced64d727a3122c21e) · [Dfps 源码](https://github.com/yc9559/dfps/tree/f84866c1ff1518da72037056844cb0917a941904) · [OnePlus XHigh 源码](https://github.com/JaxsonWang/OnePlus-XHigh/tree/5c42e660e8f3f0223d55dbc9a17312f348cc8a5c)

## 兼容性

- AOSP／Pixel 及其衍生系统使用公开系统策略键，实际面板是否达到目标根据活动模式判断。
- OnePlus、OPPO、realme、Samsung、Xiaomi 按 akiHz 策略尝试附加已知键。未识别的模式枚举和缺失的厂商键保持原样。某些 ColorOS／OxygenOS 系统会在桌面、特定应用、解锁或低亮度下施加更高优先级的限制。相关机型的物理刷新率控制仍待逐台实测。
- 对于无法访问系统策略、未授权、单档位及其他显示器，页面提供实际读数及原因提示。

## 构建与测试结果

| 检查 | 结果 |
|---|---|
| ARM64 验收构建 | 版本 `1.000 r4`，版本代码 17，最低 Android 13，目标 API 37。R8 构建及 16 KB 对齐通过，签名与 r3 相同。 |
| JVM 单元测试 | 59 项通过。新增覆盖原生档位过滤、59.94／60 区分、厂商枚举与小数设置、默认恢复保留外部写入。 |
| Android Lint | 0 个错误、46 个警告。 |
| APK 内的刷新率脚本 | 宿主机上用隔离 SettingsProvider 替身验证 Root 和用户检查、参数校验、读回小数、冲突保护、部分写入失败恢复。 |
| 原有安全机制 | APK 内的 DPI／分辨率和旧版恢复脚本与 r3 一致。DPI 宿主回归在 15.02 秒后独立恢复，分辨率单独恢复、合并确认、进程异常、权限异常和部分写入回退通过。 |
| 开源及原生库 | 核对 APK 内 akiHz MIT 正文与原仓库一致。现有 Glasmio 与 AndroidX 的 ARM64 原生库和 r3 字节一致。 |

ARM64 APK 路径为 `/workspace/shared/downloads/MoPulse-1.000-arm64-r4.apk`，SHA-256 为 `2991940b1cb07730bf9d3797a29b32e278138eec1cf3e1b9709144bfcfe6fbf1`。

宿主复测命令如下。

```sh
python3 tools/verify-refresh-policy.py --apk MoPulse-1.000-arm64-r4.apk
python3 tools/verify-display-guard.py MoPulse-1.000-arm64-r4.apk
```

## 设备端验证边界

Android 13 x86_64 软件模拟器可返回 SurfaceFlinger 显示器 ID 和 16,666,666 ns 周期。PackageInstaller 在两次安装尝试中均因系统内部 `PackageManagerInternal.freeStorage` 服务为空而失败，未运行 MoPulse，未取得页面实际运行截图。云端未连接 ARM64 真机。

待真机验证项目包括 Root 实际授权、正常与小数档选择、分辨率变化后档位更新、桌面／游戏／其他应用与锁屏解锁的全局维持、恢复系统默认、前后台和快速点击，以及真实物理刷新率的交叉验证。ColorOS、OxygenOS 及其他厂商的策略兼容性尚未验收。
