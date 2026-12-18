# MoPulse

## ⬇️ 下载 APK

**[点击下载 MoPulse 2.1.3（ARM64，约 9 MB）](https://github.com/denglongfa831-cmyk/Mo-Pulse/raw/main/releases/MoPulse-2.1.3.apk)**



## ADB 免 Root 源码版

[无线调试授权教程、三种模式对照、测试范围与许可证](docs/ADB.md)

基于 2.00 源码新增本机无线调试。此源码交付不含安装包。此前发布的 2.00 不含本次变更。

[预测性返回专项说明与验收](docs/PREDICTIVE-BACK-r12.md)

[液态玻璃移植、组件覆盖与测试](docs/STAGE6-GLASS.md)

MoQiu 开发的 Android 显示管理和专业性能分析工具，原名 MONEX Pulse。正式版本号为 2.1.3，应用包名为 `com.moqiu.monex.pulse`，支持 Android 13/API 33 及以上。验收安装包为 ARM64。

[第六阶段视觉与回归说明](docs/STAGE6.md)

## 功能

| 页面 | 功能 |
|---|---|
| 首页 | 实时仪表、刷新率、设备与电池、权限状态和专业模式快捷入口 |
| 显示 | 原生档位即时刷新率控制、实际刷新率只读、逻辑分辨率和 DPI、比例锁定、自定义方案和独立 15 秒回退 |
| 监测 | 前台应用的实际呈现帧率、帧时间、电池侧功耗、电流、电压和温度 |
| 悬浮监视窗 | 九种预设、实时预览、位置锁定、迷你悬浮窗和通知快捷操作 |
| 性能记录 | 独立历史、搜索、筛选、收藏、备注、批量选择与管理 |
| 性能报告 | 帧率、帧时间、能耗、温度和覆盖率，六类联动曲线及 2～4 条记录对比 |
| 导出 | 高清报告长图、原始 CSV、批量 ZIP、系统分享 |
| 系统控制中心 | 性能记录、悬浮监视窗两个磁贴 |

普通模式可查看基础设备信息。Root 模式在 Shell 实测 UID 0 和系统权限均通过后启用专业功能。ADB 模式校验 Shell UID 2000 后按系统能力开放功能。功耗为电池侧整机读数，刷新率与应用 FPS 各自独立。

## 构建

环境为 JDK 17 以上、Android SDK Platform 37.1、Build Tools 37.0.0、Gradle Wrapper 9.4.1。目标 SDK 为 API 37。官方引擎的原生库随 AAR 提供，构建项目无需 NDK。

```sh
./gradlew :app:assembleAcceptance :app:lintAcceptance :app:testDebugUnitTest
```

验收 APK 位于 `app/build/outputs/apk/acceptance/app-acceptance.apk`。该构建沿用前期交付签名配置并启用 R8、资源裁剪。源码压缩包只提供构建输入和项目文档。使用不同机器自建时，签名取自本机调试证书。使用 `assembleRelease` 可获得待由发布方正式签名的 APK。

项目与依赖锁位于 [app/gradle.lockfile](app/gradle.lockfile)。Glasmio 上游 AAR 校验值和资源过滤规则见 [tools/prepare-glasmio.py](tools/prepare-glasmio.py)。完整依赖、作者和用途见 [第三方清单](app/src/main/assets/opensource/NOTICE.txt)。

## 液态玻璃

当前验收版为 1.000 r12。六个 Glasmio 模块均锁定在 0.1.6。页面、控件、导航与模态窗口共用官方玻璃体系。显示和报告使用同一套原生分段选择组件。悬浮监视窗只采样应用自有界面，跨应用读数沿用轻量 View。安装前请核对签名，避免卸载导致本地记录丢失。

[集成说明](docs/GLASMIO.md) · [发布说明](RELEASE-NOTES.md) · [开发进度](PROGRESS.md) · [路线图](ROADMAP.md)
