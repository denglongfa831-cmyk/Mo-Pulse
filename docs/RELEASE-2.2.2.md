# MoPulse 2.2.2 发布核验

[录制模块源码](https://github.com/denglongfa831-cmyk/Mo-Pulse/tree/5f0ee1faf73f6ecb9b9314666b4723b52094918f/app/src/main/java/com/moqiu/monex/pulse/recording) · [正式构建](https://github.com/denglongfa831-cmyk/Mo-Pulse/actions/runs/52287138776) · [2.2.1 基线](https://github.com/denglongfa831-cmyk/Mo-Pulse/tree/v2.2.1)

## 覆盖升级

包名 `com.moqiu.monex.pulse`，版本代码由 225 升为 226。保留原有 `screen_video` 和 `screen_replay` 文件、时长、分辨率、帧率、自动开启开关和游戏名单。旧配置缺少预设键时读为自定义，原来没有手动码率键时使用自动码率。未改动性能数据库或相册路径。

## 验证范围

- 在主机 JVM 上用 128 MiB 堆，按 80 Mbps、120 FPS、每秒一个大关键帧的分布写入磁盘环。保留两份相隔一秒的快照，关闭环后分别批量读回并检查每帧序号。每份时长 120 秒、14,401 帧、1,200,480,000 字节，关闭快照后目录为空。测试使用合成字节，未调用硬件编码器和 Android MediaMuxer。
- 显示保护与刷新率脚本通过主机模拟检查，覆盖分辨率与 DPI 独立回退、Root 锁定与恢复、ADB UID 与权限失效。
- JVM 单元测试共 33 个测试类、168 项通过，无失败、错误或跳过。另用模拟 SharedPreferences 验证旧设置读取、两种模式独立保存、恢复手动码率，以及冷启动读取指定游戏名单。
- GitHub Actions 在 main 上执行 testDebugUnitTest、lintRelease、assembleRelease、R8 和资源裁剪，使用原有 Secrets 正式签名。另用正式 APK 内的刷新率策略脚本复测通过。
- [附件上传与回读](https://github.com/denglongfa831-cmyk/Mo-Pulse/actions/runs/52288094829)通过。版本 2.2.2，ARM64，8,242,980 字节。复核 APK v3 签名、16 KB ZIP 对齐和 4 个原生库的 ELF 加载段对齐。
- APK SHA-256 `df962b233a7ae649e5c2b9930c42d665254d27e5a9d6f5d390dc4944615e77a0`
- 证书 SHA-256 `62b7df24237b3e451aaafb3665c474a4abbf969ff9124e6bded14bcb2cb8bc94`，与 2.2.1 一致。
- 本地 Release Lint 共 0 错误、85 警告，包含存储空间查询、旧 API 和 KTX 写法提示。已核对 APK 清单含开机权限和接收器。
- [Android 14 覆盖安装](https://github.com/denglongfa831-cmyk/Mo-Pulse/actions/runs/52287267020)成功。旧版首次引导出现无响应。升级后录屏磁贴可打开快捷弹窗，从自定义切换到极致、关闭再打开仍选中极致，显示目标 50 Mbps。已检查竖屏两种状态的截图。请求旋转后仍为竖屏，进入主界面时 ADB 断开。
- [Android 15 全新安装](https://github.com/denglongfa831-cmyk/Mo-Pulse/actions/runs/52287634457)成功。点击首次引导后模拟器连接中断，未完成界面检查。两轮脚本均未全程通过，无法从现有日志确定中断原因。

- [Android 14 Mesa 复测](https://github.com/denglongfa831-cmyk/Mo-Pulse/actions/runs/52288474640)在 ScreenDialog 发生输入超时（ANR）。未能复现首轮竖屏交互成功的结果，原因未定。录制主页面、横屏、深色及字体缩放尚未完成验收。

## 重复运行缓存与升级检查

在 JDK 21、已配置 Android SDK 的环境中，保留至少 3.5 GB 临时空间，执行 `./gradlew -I tools/verify-recording.gradle :app:verifyRecording`。该任务使用 JVM 单测类路径，不读取设备上的真实设置。

## 一加 13、Android 17、ColorOS 17 待验

1. 覆盖安装后检查真实游戏名单、历史记录、相册视频，切换两种模式与五种预设，复查横竖屏、深浅色、大字号和底部导航。
2. 分别验证普通模式、Root、Shizuku Root/Shell 和无线 ADB 首次解锁后的游戏识别，检查权限失效、通知回退、拒绝、断线恢复和系统自启动限制。
3. 检查原画、120 FPS、DYN、2–80 Mbps 的实际编码输出、音画同步、温控降档与恢复、功耗和长时间稳定性。
4. 同时开启录屏和回放，验证游戏退出 30 秒保护、两分钟回放连续保存、空间不足、撤销共享和异常退出清理。
