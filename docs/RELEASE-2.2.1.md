# MoPulse 2.2.1 发布核验

[源码提交](https://github.com/denglongfa831-cmyk/Mo-Pulse/commit/6a777875509fcfb30c80ff3434da0da7d7b1b580) · [正式构建](https://github.com/denglongfa831-cmyk/Mo-Pulse/actions/runs/52231159069) · [2.2.0 基线](https://github.com/denglongfa831-cmyk/Mo-Pulse/tree/v2.2.0)

## 覆盖安装

包名 `com.moqiu.monex.pulse`，版本代码从 224 增至 225。Android 13 及以上，ARM64。保留原设置键、性能记录数据库、相册目录和旧回放命名识别。新增振动权限，未增加存储权限和第三方依赖。

- APK 大小 8,226,596 字节（7.85 MiB）
- APK SHA-256 `8fdc8fdac096e9705f8bd99cb671267243e173b64f5cf3bd5ee2a66589a46a5c`
- 与 2.2.0 相同的签名证书 SHA-256 `62b7df24237b3e451aaafb3665c474a4abbf969ff9124e6bded14bcb2cb8bc94`

## 验证范围

- 32 个 JVM 测试类共 163 项通过，无失败、错误或跳过。覆盖磁贴操作与状态、指定应用筛选、授权请求抑制、锁屏与短切、缓存到期、游戏切换、延迟焦点、连续快照和新旧回放文件名。
- Release Lint 报告为 0 个错误、81 个警告。主分支完成测试、R8 压缩、正式签名与校验。签名包解压后复核 APK v3 签名、包名、版本、ABI、16 KB ZIP 对齐和 4 个原生库的 ELF 加载段对齐。
- 主机模拟脚本验证分辨率和 DPI 独立回退、Root 刷新率策略、ADB 权限失效与恢复。另对正式 APK 内的刷新率脚本复测通过。
- [Release 附件上传和回读](https://github.com/denglongfa831-cmyk/Mo-Pulse/actions/runs/52233560253)使用上述主分支构建的签名产物。上传后重新下载，与原文件逐字节一致。
- [Android 14 模拟器](https://github.com/denglongfa831-cmyk/Mo-Pulse/actions/runs/52232912807)使用支持 ARM64 转译的 Google Play 镜像。2.2.0 覆盖升级至 2.2.1 成功。冷启动高能回放磁贴可进入系统共享授权，取消后返回。该轮出现应用无响应提示，未完成全部界面脚本。Android 13 镜像仅支持 x86_64，无法安装 ARM64 包。
- [小屏复测](https://github.com/denglongfa831-cmyk/Mo-Pulse/actions/runs/52233453334)也完成了覆盖安装。界面脚本未通过，收集 ADB 日志时停滞，已请求取消。无法确认无响应的具体原因。

## 真机待验

本次未连接真机。仍需在原生 Android 和 ColorOS 核验长按入口、录屏弹窗响应、游戏前台授权与通知回退、后台限制、短切和锁屏时的画面隔离、30 秒保护期内实际导出和触感反馈。回放播放、横屏拖动、分享、确认删除和相册同步，以及升级前已有设置、记录与视频的完整留存未完成端到端验证。未实测长时间功耗、内存、温控和 Root、Shizuku、无线 ADB 硬件通道表现。
