# Android Session Replay 实施路线图

## 1. 文档目的

本文档定义 Android Session Replay 从当前状态到可供开发者实际使用的 MVP，再到生产化版本的实施顺序、交付物、验收标准和风险控制。

## 2. 当前状态

当前已完成并验收：

- Android 端可以生成 `.replay` 文件。
- Windows Player 可以正常打开并播放 Android 生成的文件。
- Android Recorder 与 Windows Player 的跨项目 fixture 自动化验证已通过。
- 文件格式、版本、时间戳、Full Snapshot、事件和隐私字段已有自动化校验。
- 大文件性能测试框架已建立；真实设备性能测试暂缓。

当前阶段：**`v1.0.0-rc.1` 发布候选已冻结；进入稳定性观察。下一开发周期转向 Recorder SDK 化，不修改已冻结的 Format v1 语义。**

> 决策（2026-09-09）：发布前最终清理与版本冻结完成。暂不执行真实设备性能、长时间 soak、容量基线和丢帧压力测试。该专项保留在路线图中，作为稳定性观察结束后的优先候选，但不阻塞本 RC。服务器上传仍暂不实施。

进度：

- 阶段 A / B / C：播放器 MVP、分析闭环、跨项目 fixture（含 `recycler-scroll`、`screen-navigation`）与 Format v1 兼容规则已完成。
- 已完成并真机验证：异常退出恢复与 Replay 文件完整性校验（见 [IMPLEMENTATION_RECOVERY_INTEGRITY.md](IMPLEMENTATION_RECOVERY_INTEGRITY.md)；TCL ak30a5 / API 28）。
- 已完成：文件大小、录制时长和磁盘空间限制（见 [IMPLEMENTATION_RECORDING_LIMITS.md](IMPLEMENTATION_RECORDING_LIMITS.md)）。
- 已完成并真机验证：传统 View 与 Compose 隐私（见 [IMPLEMENTATION_VIEW_PRIVACY.md](IMPLEMENTATION_VIEW_PRIVACY.md)、[IMPLEMENTATION_COMPOSE_CAPTURE_PRIVACY.md](IMPLEMENTATION_COMPOSE_CAPTURE_PRIVACY.md)）。
- 已完成：ASRENC01 跨设备加密、Player 解密、Demo 默认加密、release APK 人工闭环（见 [IMPLEMENTATION_PORTABLE_REPLAY_ENCRYPTION.md](IMPLEMENTATION_PORTABLE_REPLAY_ENCRYPTION.md)、[IMPLEMENTATION_R8_RELEASE.md](IMPLEMENTATION_R8_RELEASE.md)、根目录 [CHANGELOG.md](../../CHANGELOG.md)）。
- **非阻塞待办**：API 24–25 `Os.link`/`Os.remove` 的 `moveIfAbsent` / plaintext promote 真机补测（当前真机为 API 28；已用 `@SdkSuppress(maxSdkVersion = 25)` 预留 `ReplayApi24AtomicPromoteInstrumentedTest`，Host JVM 覆盖 NIO 竞态与 recovery）。
- 已暂缓：PixelCopy/Screenshot Frame 与像素级 Mask/Block；阶段 D 性能/内存/丢帧；服务器上传与数据生命周期。
- **稳定性观察期间**：仅修阻塞缺陷与文档；不扩展加密链路、不提升 Format 主版本、不开新功能专项。
- **观察结束后优先候选**：真实设备性能/内存/丢帧专项；或（产品需要时）服务器上传与数据生命周期设计。
- **新增优先级决策（2026-09-09）**：后续特性按 P0 SDK 化、P1 抗打断、P2 二进制格式、P3 Dialog/Popup、多 Window、P4 实时流媒体执行。详细实施方案见 [IMPLEMENTATION_RECORDER_SDK.md](IMPLEMENTATION_RECORDER_SDK.md)。
- **M1 已收尾并发布（2026-09-09）**：Demo/`PerformanceActivity` 切 `SessionReplay`；instrumented 迁公开 API；`DefaultReplayRecorder` `internal`；生命周期 recreate/跨页测试；consumer R8 修正为 `ReplayComposeModifiersKt`；Dokka 2.2.0 与 GPG 签名完成；SDK `0.1.2` 已发布到 Maven Central。见 SDK 文档 §11。下一步为稳定性观察后的真实性能专项。
- **P1 抗打断测试矩阵（2026-09-10）**：Activity background + pending recovery；`stop → release` 单次 callback；明文 recovery 竞态 / atomic promote（JVM）；API 24–25 instrumented 预留。未改核心状态机。见 SDK 文档 §11。
- 回归门槛：:shared:jvmTest + :desktopApp:test（Compose UI）；Android `:app:testDebugUnitTest` / `:app:testReleaseUnitTest`；`assembleRelease`（R8）；加密 instrumentation 真机（API 28）已通过；抗打断 lifecycle/release instrumented（API 28）已通过。

## 3. 产品边界

### 目标

实现离线 Visual Replay：按录制时的时间轴重建真实 UI 状态，辅助开发者定位页面、交互和视觉问题。

### 非目标

- 不重新执行网络请求、ViewModel 或业务逻辑。
- 不把 replay 当作 UI 自动化脚本。
- 不承诺仅依靠结构化节点还原所有 Canvas 像素。
- 第一版不追求视频级 30/60 FPS。

## 4. 实施阶段

### 阶段 A：播放器 MVP

目标：开发者可以打开一个 Android 录制文件并完成基本分析。

交付内容：

- 播放、暂停、停止。
- 时间轴拖动。
- 当前时间和总时长显示。
- 0.5x、1x、2x、4x 倍速。
- 上一帧、下一帧。
- Full Snapshot 和 Diff Frame 的当前状态显示。
- 节点矩形、文字、层级和基础属性渲染。
- 点击点和滚动事件标记。
- 分辨率缩放和窗口适配。

验收标准：

- 可打开已验收的 Android replay 文件。
- 播放顺序和文件时间戳一致。
- 拖动到任意合法时间点不会崩溃。
- 暂停后状态保持不变，继续播放不会跳帧到错误位置。
- 0.5x 和 2x 播放的状态顺序与 1x 一致。
- 窗口尺寸变化不会导致画面变形或越界。

### 阶段 B：分析能力

目标：从“能播放”升级为“能定位问题”。

交付内容：

- 节点选择和高亮。
- 节点检查器：类型、文本、bounds、visibility、alpha、父子关系。
- 当前时间点的事件列表。
- 点击、滚动、生命周期事件跳转。
- Full Snapshot / Diff / Event 的时间轴图例。
- 节点首次出现和最后出现时间。
- 当前帧 JSON 或结构化数据查看。

验收标准：

- 点击画面节点可以在检查器中看到对应属性。
- 点击事件可以跳转到对应时间点。
- 节点检查器与当前时间点状态一致。
- 不存在的节点、空文本和损坏字段能安全显示。

### 阶段 C：回放覆盖与格式稳定

目标：扩大真实场景覆盖，冻结 Replay Format v1 的行为契约。

必须覆盖：

- 页面切换。
- 动态文字变化。
- 点击和滚动。
- pause/resume。
- RecyclerView 或长列表。
- Diff 后恢复 Full Snapshot。
- 缺失 Diff、未知字段和损坏文件。
- 隐私脱敏后的输入框。

每个场景应包含：

```text
<scenario>.replay
manifest.json
expected.json
```

所有 fixture 必须通过：

```powershell
cd SessionReplayPlayer
.\gradlew.bat :shared:jvmTest --no-daemon
```

### 阶段 D：Recorder 生产可靠性（SDK 化前置）

> 当前决策：本阶段整体暂缓，尤其是性能基线、长时间录制、内存/队列压力和低端设备验证。恢复时应从真实设备基线测试开始，并重新确认验收指标。

目标：保证真实 Android 设备上的录制稳定、可控、低侵入，并为 SDK 发布建立可靠性基线。

交付内容：

- 自适应采样。
- 有界队列和背压。
- 处理不过来时允许丢帧。
- ~~文件大小、录制时长和磁盘空间限制。~~（已在可靠性专项完成，见 [IMPLEMENTATION_RECORDING_LIMITS.md](IMPLEMENTATION_RECORDING_LIMITS.md)）
- ~~异常退出后的文件恢复。~~（已在可靠性专项完成，见 IMPLEMENTATION_RECOVERY_INTEGRITY.md）
- Activity、Window、Dialog 和 Popup 跟踪。
- 录制耗时、丢帧、队列深度和文件大小指标。
- Android 7.0 及以上兼容性回归。

SDK 化、抗打断、二进制格式、Dialog/Popup 和实时流的具体优先级，不再在本阶段混合实现，按 [IMPLEMENTATION_RECORDER_SDK.md](IMPLEMENTATION_RECORDER_SDK.md) 的里程碑执行。

验收标准：

- 主线程不执行 JSON 序列化、压缩和文件 IO。
- 录制期间无无限队列和明显 Activity 泄漏。
- 低端设备会降低实际采样压力，而不是持续积压任务。
- ~~异常退出后尽可能保留可播放文件。~~（完整性校验 + `.replay.tmp` 恢复已落地；性能相关验收仍暂缓）

### 阶段 E：隐私与发布准备

目标：满足内部试用和生产接入的安全要求。

交付内容：

- ~~密码和输入框默认脱敏。~~（已完成）
- ~~View 级 `mask/unmask/block`。~~（已完成）
- ~~Compose 脱敏 Modifier。~~（已完成）
- 敏感图片占位（随截图专项；当前暂缓）。
- ~~文件访问控制或加密。~~（已完成：portable envelope + Demo 默认加密）
- **R8/ProGuard 规则与 release 真机闭环（当前专项）。**
- 服务器上传、分片和失败重试（当前暂缓，需单独立项）。
- 服务端数据保留和删除策略（当前暂缓，与上传同期设计）。

验收标准：

- 敏感文本不会出现在 replay 原文、解码模型或资源数据中。
- block 区域尺寸和布局保持稳定。
- 脱敏配置不改变原 App 行为。
- 未授权用户无法读取 replay 文件。

## 5. 推荐开发顺序

按以下顺序逐项完成：

1. 冻结当前跨项目 fixture 和自动化测试。
2. 完成播放器时间轴、播放控制和倍速。
3. 完成节点渲染、点击点和滚动轨迹。
4. 完成节点检查器和事件跳转。
5. 增加复杂场景 fixture 和损坏文件测试。
6. 暂缓 Recorder 性能、内存、丢帧和长时间录制专项；异常退出恢复与文件完整性已单独完成。
7. ~~完成隐私与本地加密。~~ ~~发布硬化已完成。~~ **`v1.0.0-rc.1` 已冻结**；服务器上传与保留策略暂不实施；进入稳定性观察。加密链路不再修改。

RC 稳定性观察结束后的新功能顺序：

1. 发布 `session-replay-api`、`session-replay-core` 和 `session-replay-file`，完成 SDK 化。
2. 增量持久化、崩溃/OOM/UI 卡顿降级、watchdog 和恢复测试。
3. 在兼容 v1 JSON 的前提下，引入分块 Protocol Buffers 文件格式。
4. 引入 `WindowRegistry`，支持 Dialog、DialogFragment 和 PopupWindow 显式接入。
5. 最后实现可选 WebSocket 结构化实时流；像素级远程播放另行评估 MediaProjection/WebRTC。

PixelCopy/Screenshot Frame 与像素级 Mask/Block 当前暂缓。API 24–25 `Os.link`/`Os.remove` 标为非阻塞兼容性待办。

每个阶段都应保持 Android → `.replay` → Windows Player 的回归测试通过。

## 6. 测试策略

### 单元测试

- JSON 编解码。
- 版本校验。
- Diff 应用和 Full Snapshot 恢复。
- 时间轴定位。
- 坐标缩放。
- 损坏数据和未知字段。

### Fixture 测试

- 使用 Android 真机生成文件。
- 通过 manifest 和 expected 描述契约。
- 验证事件、节点、时间戳和隐私内容。

### 播放器 UI 测试

- 播放/暂停状态转换。
- 时间轴拖动。
- 倍速。
- 空文件、损坏文件和超大文件。
- 窗口尺寸变化。

### 设备测试

- Android 7、低端设备、中端设备和高端设备。
- 传统 View、Compose 和混合页面。
- 长列表、动画、Dialog、Popup 和自定义 View。

## 7. 版本与变更规则

- Replay Format v1 的字段语义保持向后兼容。
- 新字段必须允许旧 Player 忽略。
- 破坏性变更必须提升格式版本。
- 每次格式变更必须新增或更新跨项目 fixture。
- 未通过 Player 回归测试，不得合并 Recorder 格式变更。

## 8. 当前最近一个里程碑

### Windows Player MVP 可用

完成定义：

- 打开 Android 生成的 `.replay`。
- 播放、暂停、拖动和倍速。
- 显示 Full/Diff 状态。
- 显示 UI 节点、点击点和滚动事件。
- 自动化测试和至少一个真实 Android 文件回归通过。

完成该里程碑后，项目即可用于内部 Bug Replay 分析。性能专项暂缓；后续优先推进隐私、文件访问控制和上传前的数据安全能力。异常退出恢复与文件完整性校验已完成。
