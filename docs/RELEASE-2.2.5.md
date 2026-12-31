# MoPulse 2.2.5 发布核验

[源码](https://github.com/denglongfa831-cmyk/Mo-Pulse/commit/40b30da079adbbe87b7b522a069cc701cc5fb667) · [正式构建](https://github.com/denglongfa831-cmyk/Mo-Pulse/actions/runs/52948146188) · [模拟器回归](https://github.com/denglongfa831-cmyk/Mo-Pulse/actions/runs/52948328220) · [附件回读](https://github.com/denglongfa831-cmyk/Mo-Pulse/actions/runs/52949141086)

2.2.4 在回放暂停待命时已开始计时。两秒后视频先到且首个 AAC 包尚未到达时，RecordingSession 会将 audioTrackAbandoned 置为 true，音频线程退出，后续格式和样本均无法进入缓存。该路径能解释无声现象，未取得反馈设备的日志或原片。

2.2.5 将回放的等待起点移到活动视频到达时，暂停时重置。AudioRecord 在唤醒后启动，恢复时检查录制状态。视频因等待超时或缓存达到上限而先行写入后，回放仍接收迟到的 AAC。回放不注入静音。沿用原有 TrackClock、ReplayRing、ReplayOutput 和裁剪逻辑，无 UI 或依赖变更。

- 主分支 testDebugUnitTest、lintRelease、assembleRelease 通过。单元测试用模拟时间覆盖一小时待命、暂停恢复和普通录屏等待策略，检查不同游戏缓存隔离、未确认尾部丢弃及重叠快照。
- Android 14 和 17 模拟器使用独立测试构建，模拟待命 3.1 秒，首帧后延迟 2.2 秒输入 48 kHz 双声道 800 Hz 测试音。经应用 AAC 编码、回放缓存、MP4 封装，每台连续保存三次并分别从关键帧和非关键帧裁剪。10 个文件均解码出约 796 至 800 Hz 的非静音音频，裁剪后首包偏移为 2.708 和 4 毫秒。
- 正式 ARM64 包名 com.moqiu.monex.pulse，版本代码 229。签名及 16 KB 对齐通过。两台模拟器均从正式版 2.2.4 覆盖安装成功。新旧证书 SHA-256 均为 `62b7df24237b3e451aaafb3665c474a4abbf969ff9124e6bded14bcb2cb8bc94`。
- 测试音从 PCM 入口送入，未覆盖真机 AudioPlaybackCapture、实际游戏切换与长时间待命、系统相册播放或普通录屏实录。游戏或系统禁止采集时无法获得内部声音。
