# MoPulse 2.2.4 发布核验

[2.2.3 基线](https://github.com/denglongfa831-cmyk/Mo-Pulse/tree/v2.2.3) · [构建源码](https://github.com/denglongfa831-cmyk/Mo-Pulse/commit/99ce2b6fbd83250ed6f9d8204714e33d825d7f11) · [正式构建](https://github.com/denglongfa831-cmyk/Mo-Pulse/actions/runs/52787082216)

## 硬件页

CPU、GPU 默认并排。字体或窗口限制双列宽度时可以换行。CPU 主频取当前可读核心中的最高值，GPU 仅可读频率时直接突出频率。权限不足时隐藏不支持的项，已支持的项短暂缺测显示占位。内存区按 MiB 显示可用量和可读取的前台应用 PSS。点击卡片展开，点核心行可切换该核心的负载和频率曲线。

数据仍来自原有的 HardwareSampler、DeviceAbilities 和 MonitorRuntime。折叠后移除详情和曲线，切换指标时只绘制当前曲线。原有授权、游戏配置、温控、自动恢复、智能记录、性能评分和报告逻辑不变，数据库维持 v6。依赖与开源清单无变化。

## 回放裁剪

- 沿用 Movies/MoPulse 目录、文件名和系统相册变更监听。原片只读。导出使用独立待发布条目，取消和异常时清理，进程重启时按所有者与待发布状态核查遗留条目。保留 2.2.3 的待处理记录恢复能力。
- 时间轴按宽度异步取 4 至 14 张缩略图，单张目标尺寸不超过 160 × 100 像素。缩略图使用邻近关键帧。精确定位请看播放预览。
- 起点匹配关键帧时通过 MediaExtractor 和 MediaMuxer 复制样本。否则从前一关键帧开始解码，使用 SurfaceTexture 和 EGL 逐帧传给 MediaCodec，优先以原编码格式和原尺寸重编码视频。HEVC 编码器无法配置时尝试同分辨率 AVC。旋转只应用一次。内存按包复用，不保存整段视频或原始图像序列。
- 音视频共享首个保留画面的时间原点，AAC 按完整包复制，保留首包相对偏移。选区终点不包含落在该时刻的样本。10 毫秒为界面调整步长，实际边界受视频帧和音频包限制。非关键帧起点需要设备同时提供对应解码和编码能力。设备能力不足时可用「起点对齐关键帧」后重试。
- 音量键方案未上线。Android 普通应用在其他游戏拥有焦点时没有可靠的全局音量组合键回调。Root 即使被动读取设备按键也无法保证与系统组合操作互斥，ADB 受设备节点和系统访问策略限制。没有引入无障碍依赖、修改系统按键策略或添加无效开关。请通过通知或磁贴保存。

## 验证范围

- GitHub Actions 在 main 运行 testDebugUnitTest、lintRelease 和 assembleRelease，使用原 Secrets 和固定指纹签名。[草稿上传及回读作业](https://github.com/denglongfa831-cmyk/Mo-Pulse/actions/runs/52788490470)校验构建提交、文件摘要、包信息、证书和对齐，并对重新下载的文件逐字节比较。
- [正式包覆盖安装](https://github.com/denglongfa831-cmyk/Mo-Pulse/actions/runs/52787146641)在 Android 14 和 Android 17 Google APIs 模拟器通过。在 2.2.3 新增一个应用的节能配置，安装正式包后确认仍有一条配置且保留节能预设，进入录制、监测和记录页。使用普通模式。模拟器不代表 ColorOS 真机。
- SQLite v1 到 v5 分别升级至 v6、CSV 查询与级联删除检查通过。模拟硬件节点覆盖 UID 0、2000 和断开授权。显示回退脚本在四种模拟身份下通过超时、部分失败、外部改动和重启凭据检查。正式 APK 内的刷新率脚本通过模拟 Root 和 ADB 检查。
- 128 MiB JVM 堆下模拟 4 种执行身份各一小时，每组匹配 431,640 帧。回放环形缓存关闭后，分别读回两份 120 秒、1,200,480,000 字节的模拟快照，录制偏好分离和保留测试通过。以上只验证数据与缓存逻辑。
- 硬件组件在 Android 17 模拟器上使用隔离测试数据检查。确认 CPU、GPU 并排、切换详情、收起和无 GPU 时的 CPU 自动扩展。截图里的读数仅用于验证布局，不代表设备实测。验收入口只在独立测试分支，正式包不含测试数据。

| [浅色概览](2.2.4/overview.png) | [CPU 详情](2.2.4/cpu.png) | [GPU 详情](2.2.4/gpu.png) | [暗色 ADB 大字体](2.2.4/adb.png) |
|---|---|---|---|
| ![概览](2.2.4/overview.png) | ![CPU](2.2.4/cpu.png) | ![GPU](2.2.4/gpu.png) | ![ADB](2.2.4/adb.png) |

## 裁剪与兼容性

[媒体与界面复测](https://github.com/denglongfa831-cmyk/Mo-Pulse/actions/runs/52787077429)在 Android 14、16、17 的 x86_64 模拟器使用独立调试入口，生产代码与构建提交一致。输入均为 4 秒合成画面与 AAC 音频。每个系统各导出下列四个片段，12 个文件均通过 FFmpeg 完整解码。另检查了取消后的待处理条目清理、相册列表更新、选区拖动、预览和横屏另存。

| 输入 | 起点至终点（秒） | 导出 | 视频时长（秒） | AAC 首包相对画面 |
|---|---|---|---|---|
| AVC 640×360 60 FPS | 1.00 至 3.46 | AVC 快速复制 | 2.460000 | +21.701 ms |
| AVC 640×360 60 FPS | 1.23 至 3.46 | AVC 重编码 | 2.226667 | +20.499 ms |
| HEVC 2560×1440 120 FPS 目标 48 Mbps | 1.00 至 3.46 | HEVC 快速复制 | 2.460000 | +21.701 ms |
| HEVC 2560×1440 120 FPS 目标 48 Mbps | 1.23 至 3.46 | 同尺寸 AVC 重编码 | 2.226667 | +20.499 ms |

Android 17 模拟器默认解码器提交输入失败后，应用在写入首个轨道前从前一关键帧改用系统软件解码器重试一次。软件解码可能增加耗时和功耗。关键帧快速复制不需要解码。

[竖屏选段](2.2.4/end.png) · [横屏预览](2.2.4/wide-editor.png)

183 项单元测试全部通过。Release Lint 为 0 个错误、88 个警告。上述音视频时间来自容器时间戳。尚未在一加 13 和 ColorOS 17 真机检查主观音画同步、旋转元数据、真实 Root 和 ADB、权限中断、低存储、异常退出、持续功耗及完整功能回归。

## 安装包

[MoPulse-2.2.4.apk](https://github.com/denglongfa831-cmyk/Mo-Pulse/releases/download/v2.2.4/MoPulse-2.2.4.apk) · 8,374,052 字节 · 7.99 MiB

- 包名 `com.moqiu.monex.pulse`，versionCode 228，高于 2.2.3 的 227。ARM64，最低 API 33，目标 API 37。
- SHA-256 `dab24993163eb762f5a31f92d3b93923616c24538f9133c791e0dcd1a68529b1`。
- APK v3 签名证书 SHA-256 `62b7df24237b3e451aaafb3665c474a4abbf969ff9124e6bded14bcb2cb8bc94`，与 2.2.3 相同。Build Tools 37.0.0 的 apksigner、zipalign -c -P 16 4 和 4 个原生库的 ELF LOAD 对齐检查通过。
