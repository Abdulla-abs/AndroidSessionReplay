# Recorder SDK 化实施文档

## 1. 目标

将当前 `AndroidSessionReplay/app` 中的 Recorder MVP 提取为可发布的 Android SDK，使宿主应用通过稳定 API 快速接入录制能力，同时保持现有 `.replay` / Format v1 Player 兼容。

本计划不在第一阶段实现实时视频流，也不改变已冻结的 Format v1 字段语义。

## 2. 优先级和复杂度

| 优先级 | 特性 | 复杂度 | 依赖 |
|---|---|---:|---|
| P0 | SDK API、模块拆分、Activity 自动跟随 | 高 | 无 |
| P1 | 崩溃/OOM/UI 卡顿抗打断 | 很高 | P0 的生命周期和 Sink 边界 |
| P2 | Protocol Buffers / 分块二进制格式 | 高 | P0 API、P1 持久化模型 |
| P3 | Dialog、PopupWindow、多 Window | 中高 | P0 的 WindowRegistry |
| P4 | WebSocket/WebRTC 实时流 | 很高 | P0 Sink、P2 协议 |

执行原则：先稳定公共边界，再提升可靠性和空间效率；实时流作为可选模块最后接入。

## 3. 目标模块

> 本节的原始模块图是 M1 的实施计划。当前已落地的 SDK 边界以
> `AndroidSessionReplay/docs/MODULE_ARCHITECTURE.md` 为准：共有 ABI 位于
> `:session-replay-api-base`，现代与 API 19 运行时分别通过
> `:session-replay-api` 和 `:session-replay-api-legacy` 提供各自的
> `SessionReplay` 门面，core 只实现并注册 backend。

```text
:session-replay-api       // public API、配置、状态、错误、隐私标记
:session-replay-core      // capture、WindowRegistry、diff、queue、状态机
:session-replay-file      // 当前 .replay JSON、校验、原子写入、恢复
:session-replay-stream    // 后续 WebSocket 结构化实时流，可选依赖
:session-replay-compose   // 后续 Compose semantics 采集，可选依赖
:app                      // Demo 和集成测试
```

依赖方向：

```text
:app → :session-replay-api
:session-replay-core → :session-replay-api
:session-replay-file → :session-replay-api
:session-replay-stream → :session-replay-api
```

公共模块只暴露必要类型。`DefaultReplayRecorder`、`WindowCaptureSession`、`RecordingTaskQueue`、内部序列化模型和线程实现保持 `internal`。

## 4. 公共 API 草案

```kotlin
object SessionReplay {
    fun initialize(
        application: Application,
        config: SessionReplayConfig = SessionReplayConfig(),
    )

    fun start(
        session: ReplaySession = ReplaySession(),
        callback: (ReplayStartResult) -> Unit,
    )

    fun pause()
    fun resume()
    fun stop(callback: (ReplayStopResult) -> Unit)
    fun release()

    fun setScreen(name: String)
    fun attachWindow(window: Window, name: String, type: ReplayWindowType = ReplayWindowType.Other)
    fun detachWindow(window: Window)
}
```

首版配置包括采样间隔、Full Snapshot 间隔、最大时长、最大文件大小、坐标开关、输出目录和隐私策略。公共 API 不直接暴露 Kotlin `Result<T>`，应定义 Java 友好的 `ReplayStartResult`、`ReplayStopResult` 和结构化 `ReplayError`。

## 5. 生命周期和 Window 管理

SDK 初始化时注册 `Application.ActivityLifecycleCallbacks`：

```text
Activity.onResumed
  → WindowRegistry 注册 activity.window
  → 添加 OnPreDraw 和 Window.Callback 包装
  → 发送 activityChanged/windowAttached
  → 采集首个 Full Snapshot

Activity.onPaused/onDestroyed
  → 停止或解绑对应 Window 的监听器
```

当前单个 `session` 引用应改为：

```text
windowId → WindowCaptureSession
```

同一 Activity 内的 Fragment/Navigation 页面由 View Tree 变化自动反映；业务可调用 `setScreen()` 设置稳定业务名称。`DialogFragment` 可通过生命周期回调自动注册。普通 Dialog、PopupWindow 和第三方弹窗提供显式 `attachWindow()`，不使用 `WindowManagerGlobal` 反射。

## 6. 采集与输出边界

保留当前 `OnPreDraw → signature → Full Snapshot` 流程。首个 SDK 版本仍输出 Format v1 JSON，以保证现有 Player 和 fixture 不回归。

新增 `ReplaySink` 抽象：

```kotlin
internal interface ReplaySink {
    fun open(header: ReplayHeader)
    fun append(message: ReplayMessage)
    fun close(reason: RecordingStopReason)
}
```

当前文件写入迁移为 `FileReplaySink`。未来实时功能实现 `StreamingReplaySink`，不修改采集层。

## 7. 分阶段实施

### M1：SDK 骨架和 API（P0）

- 新建模块和 Maven publication 配置。
- 从 `app` 移动 Recorder package，保持行为不变。
- 实现 `SessionReplay` 门面和状态机。
- 构造入口从 `Activity` 改为 `Application`。
- 通过 `ActivityLifecycleCallbacks` 自动跟随 Activity。
- 保留手动 `attachWindow()` 作为多 Window 扩展点。

验收：新建 Sample 仅依赖 SDK 即可 start/stop；现有 Player 可打开输出文件；R8 release 构建通过。

### M2：生产可靠性（P1）

- append-only 分块写入和周期性 flush。
- 每块增加长度、sequence、时间戳和 CRC。
- 崩溃后只恢复最后一个完整块。
- OOM/队列积压时降低采样频率或丢弃普通 Diff。
- 主线程采集耗时预算和 watchdog。
- 低磁盘、进程被杀、Activity 销毁和长时间录制测试。

验收：异常退出不生成伪成功文件；可恢复文件可被 Player 打开；主线程无 JSON 编码和文件 IO。

### M3：二进制格式（P2）— **新增** `.replay.pb`，不替换 JSON

详细方案见 [IMPLEMENTATION_BINARY_PROTOBUF.md](IMPLEMENTATION_BINARY_PROTOBUF.md)。

核心决策：

- **新增** `.replay.pb`（`format = android-session-replay-pb`，独立版本号）；**保留** `.replay`（Format v1 JSON）与 `.replay.enc`（内层可为 JSON 或 Protobuf）。
- 新增模块 `:session-replay-protocol`（纯 JVM：`.proto` + 生成类 + framed chunk IO）；映射 / Sink 在 `:session-replay-file`；**不要**把 Protobuf 放进 `session-replay-core`；**不要**在 Player 另维护一份 `.proto`。
- `ReplayDocument` 仍是 Player 内部统一模型；Protobuf 只负责传输/持久化。
- 默认 `ReplayEncoding.JSON_V1`，避免 `0.1.2` 用户升级后无法读取。
- 第一阶段：未压缩 Protobuf 写出 + Player 解码 + 与 JSON **语义等价**；压缩、资源去重、随机定位优化放第二阶段。

验收（第一阶段）：Android 可写 `.replay.pb`，Desktop Player 可打开，且与同源 JSON 播放结果语义一致；旧 JSON / legacy / `.replay.enc` 不回归。

### M4：Dialog 和多 Window（P3）

- 引入 `WindowRegistry` 和 Window 类型。
- 自动支持 Activity、DialogFragment。
- 提供普通 Dialog、PopupWindow 显式接入 API。
- 发送 `windowAttached/windowActivated/windowDetached`。

验收：主页面、Dialog 和 Popup 在回放中层级、显示时段和切换顺序正确，监听器全部释放。

### M5：实时流（P4）

- 先实现 WebSocket 结构化流：Full Snapshot + Diff + Event。
- 增加 sequence、ACK、重连、关键帧请求、背压和抖动缓冲。
- 作为独立 artifact，不强制普通本地录制用户引入网络依赖。
- 若目标是像素级一致，再单独评估 MediaProjection + MediaCodec + WebRTC。

## 8. 隐私和安全要求

- 输入框、密码默认脱敏。
- View 级 `Mask/Block/Allow` 标记在采集端生效。
- 被 Block 的子树不得进入签名、队列、日志或网络。
- 网络模式只允许 HTTPS/WSS 和动态凭据提供器。
- 不录制其他 App，不使用 AccessibilityService。
- SDK 提供关闭、清理和数据保留策略回调。

## 9. 测试和发布门槛

- API 二进制兼容性检查和 Kotlin/Java 示例。
- 单元测试：状态机、WindowRegistry、隐私、队列、恢复和 Sink。
- Android 测试：Activity 切换、Fragment、Dialog、Popup、RecyclerView、低端设备和 R8。
- 性能指标：主线程 P95 采集耗时、队列峰值、丢帧率、文件大小、写入延迟。
- 发布 AAR、sources、KDoc、consumer ProGuard 规则和 Changelog。
- 版本规则：SDK 语义版本与 Replay Format 版本分离；破坏性格式变更必须升级 Format 主版本。

## 10. 第一批提交建议

1. 新建模块和空门面，不改采集行为。
2. 迁移现有 Recorder 和 File Writer，Sample 改为依赖 SDK。
3. 加入 `ActivityLifecycleCallbacks` 和 `WindowRegistry` 初版。
4. 固化隐私、错误、状态和输出 API。
5. 增加 release/R8/跨项目 fixture 验收。

完成这五步后，SDK 即具备内部试用条件；M2～M5 可在不破坏公共 API 的前提下继续演进。

## 11. M1 落地状态（2026-09-09）

已完成：

- 模块：`:session-replay-api` / `:session-replay-core` / `:session-replay-file`；`:app` 依赖 `:session-replay-core`。
- 公共门面：`SessionReplay`（含 `start` / `startEncrypted` / `pause` / `resume` / `stop` / `setScreen` / `attachWindow` / `setAutoStopListener` / `composeCaptureScope` / `scheduleRecoverPending`）。
- **Demo 主流程已切到 `SessionReplay`**：`MainActivity` / `ComposeControlsActivity` / `MixedViewComposeActivity` / `DetailActivity` / `PerformanceActivity`；跨页面依赖生命周期自动 `reattach`。
- Maven publication：共享脚本 `gradle/session-replay-publishing.gradle.kts`；三库坐标 `io.github.abdulla-abs:session-replay-{api,core,file}:0.1.2`，已发布到 Maven Central（**AAR + sources + javadoc + POM + GPG signatures**）。
- Dokka 2.2.0：显式 `org.jetbrains.dokka` + `org.jetbrains.dokka-javadoc`（**不用** AGP `withJavadocJar()` / Dokka 1.4.32）；`dokkaJavadocJar` 挂到 `release` publication；`--offline` 生成已验证。
- 外部消费者 fixture：`:session-replay-consumer-fixture` **仅依赖 Maven 坐标** `io.github.abdulla-abs:session-replay-core:0.1.2`（经 `build/maven-local`）；POM 传递 `api` + `file`；`testDebugUnitTest` 与 `assembleRelease`（R8）已通过。
- `ReplaySink` / `FileReplaySink`：录制期分段落盘（内部 segment + CRC），stop 时组装现有 Format v1；目标消除“录制越长 heap 越大”。
- **M1 收尾**：app instrumented 测试已迁到公开 `SessionReplay`；`DefaultReplayRecorder` / `ReplayRecorder` 已标 `internal`；白盒（`storageProbe` / 同步 start）在 `:session-replay-core` androidTest；新增 Activity 重建与跨页面 instrumented（`SessionReplayLifecycleInstrumentedTest`）；consumer R8 保留 `ReplayComposeModifiersKt`（非错误的 `replayCapture` 类名）。

说明：

- AGP `9.2.1` 为项目锁定版本（Google Maven 有发布）。若出现 `Plugin [id: 'com.android.library'] was not found`，检查网络能否访问 `google()`，并确认 `pluginManagement` 未过度过滤仓库（本仓库已改为未过滤的 `google()`）。
- 首次解析 Dokka 依赖时，Gradle 对 Maven Central 可能出现间歇 TLS handshake 失败；依赖缓存齐全后可用 `--offline` 稳定生成。
- 重新发布 SNAPSHOT 前应清空 `build/maven-local`，避免 fixture 解析到旧时间戳版本。

待续：

- **M3 二进制格式（进行中）**：提交 1–7 已落地（含 Player decoder 与 corruption/recovery/size 测试）；默认仍 JSON v1。第二阶段（gzip / 去重 / 随机定位）未开始。
- 15 分钟 soak / 10–50 MiB 容量 / 多设备对比（已明确跳过，不作为默认下一步）。
- 加密路径完整 decode → 流式内层校验（独立 P2）。

### P1 抗打断验证（2026-09-10）

已补测试矩阵（**未改核心状态机**）：

| 场景 | 覆盖 |
|------|------|
| Activity stop / background | `SessionReplayLifecycleInstrumentedTest.backgroundWhileRecording_doesNotCrash_andPendingTempRecovers`（API 28） |
| `stop → release` 单次 callback | `ReplayRecorderReleaseInstrumentedTest.stopThenRelease_invokesStopCallbackExactlyOnce`（API 28） |
| 明文 recovery 竞态 / atomic promote | Host JVM `PlaintextRecoveryConcurrencyTest` |
| API 24–25 Os rename / promote | `ReplayApi24AtomicPromoteInstrumentedTest`（`@SdkSuppress(maxSdkVersion = 25)`；设备可用时再跑） |

既有 recreate / 跨页 / release-while-recording|finalizing / pending recovery instrumented 仍作为回归门槛。
