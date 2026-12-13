# MoPulse 1.000 r11 · 第六阶段迁移与验收

MoQiu · com.moqiu.monex.pulse · versionCode 24 · API 33 起 · ARM64

## 更新日志与删除清单

- 删除 LiquidOptics.kt 及内置 AGSL、编译探针、卡片折射与色散、独立场景绘制、travelLens、pullGlass、resist 和 continuousSlot。删除旧分段命中计算 segmentAt、开关拖动逻辑、弹性点击缩放、旧浮层入场和页面位移动画。
- 删除旧着色器主机工具 check-liquid-optics.py、归档引用、独立 WebGL 移植的许可证文件及设置清单条目。保留 Glasmio 自身许可和传递来源。未发现需要另外卸载的独立 MeiLoX 模块或玻璃 AAR。
- 复用六个锁定的 Glasmio 0.1.6 模块。库校验、采样分层和官方静止态行为见 [集成说明](GLASMIO.md)。应用只组织颜色、布局、内容、状态和业务回调。
- 版本从 r10 / 23 增至 r11 / 24，沿用 acceptance 的调试签名配置。当前云环境生成的证书不能保证与以往版本相同。签名不一致时请用原证书重新构建。不要卸载有历史数据的应用来绕过签名检查。

## 组件与覆盖对照

以下为代码路径核对结果，视觉和触摸行为仍须设备验收。

| 页面或区域 | 官方组件与接入位置 |
| --- | --- |
| 全局主题、首启、权限模式 | Design、PulseApp、SettingsPages 使用 GlasmioTheme、GlasmioBackdropHost、GlassSurface、GlasmioPreferenceEntry 和 GlasmioButton |
| 首页设备、电池、权限、实时读数 | Dashboard 的 DisplayCard 和 Panel 走 GlassSurface，入口使用 GlasmioListRow 或 GlasmioPreferenceEntry |
| 刷新率、分辨率 | RefreshRateCard 与 DisplayPage 共用 DisplayWidgets 的 GlasmioSegmentedControl。按标签测宽，单行溢出滚动，滚动定位选中项。按下和拖动交给库，deferSelection 保留业务状态决定权，提交前校验范围、权限和可用性 |
| DPI、自动匹配、自定义输入 | GlasmioSlider、GlasmioSwitch、GlasmioTextField。数字过滤、方案长度和 RGB 校验保留 |
| 性能监测、详情、实时图表 | MonitorPage、MonitorChart 共用 GlassSurface 和分段控件。读数及曲线前景直接绘制 |
| 记录、历史、筛选与备注 | HistoryPage 每条记录使用 GlassSurface，长按仍选择。GlasmioEditableText 支持多行，ReportControls 复用 GlasmioIconButton、GlasmioButton、GlasmioMenu |
| 报告、对比、预览、导出 | RecordDetailPage、ReportComparison、ReportImage 与 ReportCharts 共用采样卡片和独立报告窗口。ReportFiles 使用 GlasmioAlertDialog |
| 设置、权限管理、安全确认 | GlasmioGroupedList 配合官方 navigationGlassBackground、GlasmioPreferenceEntry 和 GlasmioSwitch。ProfessionalSetup、DisplaySafetyUi 及普通确认走 GlasmioAlertDialog。倒计时仍读取控制器的单调时钟截止时间 |
| 导航及浮层 | GlasmioNavigationScaffold、GlasmioNavDisplay、GlasmioNavigationBar、GlasmioPinnedPage、GlasmioMenu、GlasmioBottomSheet |
| 悬浮监视窗 | 配置、颜色输入、预览容器、快捷控制使用 Glasmio。实际跨应用 HudContent 与预览中的读数本体仍是原生 View，保留透明度、锁定、拖动和样式。未实现跨应用折射 |

## 功能保护和性能边界

刷新率仍走原系统策略和 Root 控制器，没有窗口级替代。UID 验证、系统最高和最低值、恢复凭据、物理模式及既有 ColorOS 限制见 [r10 专项](REFRESH-RATE-r10.md)。尤其要检查恢复默认后系统是否重新接管动态调度。分辨率和 DPI 的独立看门狗、采样、数据库、偏好与磁贴实现保持原样。

监测页把高频状态收集限制到 LiveMonitorSummary，首页保持 LiveInstruments 独立订阅。每条历史记录单独限制采样边界，降低超高纹理风险，但大量条目会增加图层数量。未增加常驻帧循环、屏幕回读或自建着色器。实际 GPU 帧耗、内存峰值、温升、功耗、长列表滚动与后台采集扰动均未测量。没有设备证据可确认无闪退、无 ANR 或与官方 Sample 达到 1:1。

## 真机待验收

- API 33 与目标厂商系统分别覆盖冷启动、普通与 Root 模式切换、撤权、深浅色、大字体、横竖屏和预测返回。检查首启与已有数据升级。
- 与同版本 Sample 并排录屏，检查选择器点按、拖动、取消、溢出横滚、回弹和透镜折射。检查菜单、底栏、顶部渐变模糊、输入法和二级窗口是否有黑屏或自采样。
- 在桌面与游戏核对实际刷新率、最低及最高值、恢复默认。分别对分辨率和 DPI 验证保留、手动恢复、15 秒超时、进程退出、重启与权限异常。
- 验证 FPS、功耗、连续采样、历史升级、报告联动、CSV 与图片导出、两个系统磁贴和悬浮窗。相同设备亮度和负载下比较 r10、r11 与关闭界面时的帧时间分位数、采样缺失率、内存与能耗。长时间切页及旋转后复查图层释放与崩溃日志。

## 本次已验证

| 检查 | 实际结果 |
| --- | --- |
| 输入与依赖 | main 再次查询仍为 3625f46。Glasmio 六个模块校验通过。项目的显示、设备、监测、偏好、权限和磁贴目录下共 36 个 Kotlin 文件，以及 Manifest、两个控制脚本、依赖锁均未改动 |
| 源码和编译结果 | 检查 5 个分段入口共用同一个官方调用点，核对 acceptance 类文件含官方控件、独立历史卡片、导航与快捷面板。APK 未发现旧光学代码标识 |
| JVM 回归 | 15 个套件，共 71 项通过，0 失败、0 错误、0 跳过。覆盖显示、档位和凭据、帧率、功耗、历史报告统计、监视窗预设、磁贴状态等。移除 5 项旧透镜数学测试，新增 5 项分段提交条件测试。没有模拟实际手指与 GPU |
| 包内刷新率脚本 | verify-refresh-policy.py --apk 通过。模拟 Root 与用户、系统和安全设置上下限、分数档位、回读、原值与缺失键恢复、部分失败回滚、外部修改保护、物理模式 ID 和异常输入 |
| 包内显示守护脚本 | verify-display-guard.py 通过。模拟分辨率独立恢复、DPI 到期回退、联合保留、守护进程退出、重启身份变化、权限丢失和部分写入失败。15 秒截止时间未改，主机观察到 DPI 恢复完成耗时 16.44 秒，含执行与轮询延迟，真机时延未知 |
| APK | 5,162,539 字节，minSdk 33、targetSdk 37，原生库仅 arm64-v8a。apksigner v2 校验、zipalign -c -P 16 -v 4、ZIP 完整性通过。包内两份脚本与源码一致，保留 Glasmio 许可证和原生菜单库 |
| 下载 | 私有下载服务在本机 GET 返回 200 和 attachment，下载结果与 APK 字节一致。未在用户手机或用户登录会话验证远端下载 |

APK SHA-256 为 `b12a9a920aab00d1cc01310dea8f7e757ec5ed0b70f0f920170c7af1864026e2`。

验收签名证书 SHA-256 为 `021ad20a27e89866c08fcb32d19669da1c86ff694d965c4f579364cb8416a88f`。

本机无 Android 设备连接，也没有 KVM。以上均为构建、静态检查和主机回归结果，未执行安装、手机端性能基准或稳定性压力测试。

验收命令 `./gradlew :app:assembleAcceptance :app:lintAcceptance :app:testDebugUnitTest --max-workers=2` 成功，耗时 11 分 49 秒。Lint 0 错误、54 警告，其中 31 条为 KTX 用法建议，其他包括可变集合状态、Modifier 参数、触摸无障碍、绘制时分配和 SDK 检查等，详见测试附件。未禁用 Lint 规则。构建日志有本机客户端套接字结束消息超时提示，最终 Gradle 退出码为 0。
