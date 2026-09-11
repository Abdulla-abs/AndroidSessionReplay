# Android Session Replay

为 Android 应用提供**可视化会话回放**：用户授权后，SDK 记录应用界面在真实使用过程中的状态变化和交互事件，导出回放文件；播放器再按原始时间轴重建界面。

它记录的是已经发生的视觉状态，而不是自动化脚本或业务流程。因此回放时不会重新请求网络、执行 ViewModel、调用接口，或触发原 App 的业务逻辑。

```text
Android Recorder SDK
  View / Compose 采集 · 触摸与滚动 · 生命周期 · 隐私过滤
                              │
                 快照 + 差量帧 + 时间轴事件
                              │
           .replay / .replay.pb / .replay.enc
                              │
       Kotlin Multiplatform Player（Desktop 优先）
```

当前开发基线为 **0.2.0**。详细变更请参阅 [CHANGELOG.md](CHANGELOG.md)。

## 实机运行对比

| |
| :---: |
| **实机界面**<br>![实机界面](screenshot/origin1.png) |
| **Player 回放**<br>![Player 回放](screenshot/player1.png) |

## 能力概览

- 采集传统 View、Jetpack Compose，以及混合页面的结构化 UI 状态。
- 记录点击、滚动、页面切换和生命周期等时间轴事件。
- 使用完整快照与差量帧降低录制体积；采样与序列化解耦，允许在繁忙时丢帧以避免阻塞主线程。
- 支持 JSON v1 和 Protobuf v1 载荷，以及带可移植密钥的 AES-256-GCM 加密封装。
- 支持敏感文本、输入内容和图片的遮罩或排除策略。
- 提供 Android、Desktop 与 iOS 宿主的 KMP 播放器；Desktop 是当前主要使用入口。

## 仓库结构

| 目录 | 作用 |
| --- | --- |
| [AndroidSessionReplay/](AndroidSessionReplay/) | Android Recorder SDK、Demo 和消费者集成 fixture |
| [SessionReplayPlayer/](SessionReplayPlayer/) | KMP 解码与回放播放器 |
| [fixtures/](fixtures/) | 跨项目格式、加密和兼容性测试数据 |
| [CHANGELOG.md](CHANGELOG.md) | 版本与兼容性变更 |
| [BUSINESS_PLAN.md](BUSINESS_PLAN.md) | 产品目标、阶段和验收标准 |

## 快速开始：录制一段会话

SDK 有两条运行时线路。每个 App **只能选择其中一条**：

| 线路 | 最低 API | 适用范围 |
| --- | --- | --- |
| 现代线路 | 24 | View + Compose、Protobuf、可移植加密、多窗口 |
| Legacy 线路 | 19 | 仅 View、明文录制、恢复和完整性检查 |

### 1. 添加依赖

现代线路需要 API、core 与文件输出模块。请将 `<version>` 替换为需要使用的已发布版本。

```kotlin
implementation("io.github.abdulla-abs:session-replay-api:<version>")
implementation("io.github.abdulla-abs:session-replay-core:<version>")
implementation("io.github.abdulla-abs:session-replay-file:<version>")
```

API 19 项目改用同版本的 `session-replay-api-legacy`、`session-replay-core-legacy` 和 `session-replay-file-legacy`。Legacy 不支持 Compose、Android Keystore 加密或可移植加密；请求这些能力会明确返回 `Unsupported`，绝不会降级为明文。

### 2. 在 Application 初始化

下面以现代线路的明文录制为例。生产环境优先使用加密输出；示例项目可参考 [DemoApp.kt](AndroidSessionReplay/app/src/main/java/fun/abbas/replay/DemoApp.kt)。

```kotlin
class App : Application() {
    override fun onCreate() {
        super.onCreate()

        SessionReplay.initialize(
            application = this,
            config = SessionReplayConfig(
                sampleIntervalMs = 100L,
                fullSnapshotIntervalMs = 1_000L,
                outputDirectory = File(cacheDir, "replays").also { it.mkdirs() },
            ),
        )
    }
}
```

在应用启动时也应调用 `SessionReplay.scheduleRecoverPending(...)`，以便在进程被杀死后恢复尚未完成发布的录制文件。完整初始化、加密和恢复用法见 Demo。

### 3. 按用户意图开始和结束录制

```kotlin
SessionReplay.setScreen("Checkout")

SessionReplay.start(
    output = ReplayOutput(replayDir, "checkout.replay"),
    session = ReplaySession(
        screenName = "Checkout",
        fileName = "checkout.replay",
    ),
) { result ->
    // ReplayStartResult.Success 或 ReplayStartResult.Failure
}

// 在用户结束录制或达到你的业务边界时调用。
SessionReplay.stop { result ->
    // ReplayStopResult.Success 中包含最终文件；处理 Failure。
}
```

`stop` 的回调代表最终文件已经完成写入。应用退出时调用 `release()` 释放进程级录制器。对于 Dialog、Popup 和 Compose 专项采集，请以 Demo 和公开 API 为准接入；不要依赖 core 或 file 模块的内部类型。

## 打开回放文件

Desktop Player 是最直接的验证方式：

```powershell
cd SessionReplayPlayer
./gradlew :desktopApp:run
```

在播放器中打开 `.replay`、`.replay.pb` 或 `.replay.enc` 文件，并在时间轴上查看结构化界面、事件和属性。加密文件需要相匹配的可移植密钥材料；缺少密钥时播放器会提示需要密钥，不会尝试以明文打开。

播放器的构建、各平台入口和测试命令见 [SessionReplayPlayer/README.md](SessionReplayPlayer/README.md)。

## 录制与文件模型

| 文件 | 含义 |
| --- | --- |
| `.replay` | JSON v1 明文回放 |
| `.replay.pb` | Protobuf v1 明文回放 |
| `.replay.enc` | 经过版本化 AEAD 封装的加密回放，内部可为 JSON 或 Protobuf |

录制器在主线程读取 UI；编码、压缩、加密和文件 I/O 在后台执行。交互事件仅用于提示界面可能发生变化，最终状态在绘制前确认。这个设计优先保证应用流畅度，而非视频式的 30/60 FPS 完整采样。

## 隐私与安全

会话回放可能包含高度敏感的信息。接入前请明确征得用户同意，并在采集前配置好脱敏策略：

- 对密码、令牌、个人资料和支付信息使用文本遮罩或直接排除。
- 为敏感图片和自定义渲染内容设置遮罩或阻断。
- 生产环境使用 `startEncrypted` 和受控的可移植密钥分发流程。
- 将回放文件视为敏感数据：限制导出、传输、保留周期和访问权限。

加密封装及本地恢复策略见 [可移植加密实现说明](SessionReplayPlayer/docs/IMPLEMENTATION_PORTABLE_REPLAY_ENCRYPTION.md)。

## 重要边界

- 不回放原始业务逻辑、网络请求或用户操作本身。
- 不通过 `AccessibilityService` 读取其他 App。
- 不以逐像素视频为目标；自定义 Canvas 的视觉结果不保证完全还原。
- 在设备繁忙时允许跳过采样帧，避免主线程积压。

## 文档导航

| 想了解什么 | 文档 |
| --- | --- |
| Recorder 模块、依赖方向和 ABI 约束 | [模块架构](AndroidSessionReplay/docs/MODULE_ARCHITECTURE.md) |
| API 19 兼容性 | [API19_COMPATIBILITY.md](AndroidSessionReplay/docs/API19_COMPATIBILITY.md) |
| 回放格式与版本策略 | [REPLAY_FORMAT.md](SessionReplayPlayer/docs/REPLAY_FORMAT.md)、[FORMAT_COMPATIBILITY.md](SessionReplayPlayer/docs/FORMAT_COMPATIBILITY.md) |
| Player 架构与渲染 | [ARCHITECTURE.md](SessionReplayPlayer/docs/ARCHITECTURE.md)、[RENDERING_MODEL.md](SessionReplayPlayer/docs/RENDERING_MODEL.md) |
| Player 产品需求与测试 | [PRODUCT_REQUIREMENTS.md](SessionReplayPlayer/docs/PRODUCT_REQUIREMENTS.md)、[TEST_PLAN.md](SessionReplayPlayer/docs/TEST_PLAN.md) |
| Protobuf 与实施路线 | [IMPLEMENTATION_BINARY_PROTOBUF.md](SessionReplayPlayer/docs/IMPLEMENTATION_BINARY_PROTOBUF.md)、[IMPLEMENTATION_ROADMAP.md](SessionReplayPlayer/docs/IMPLEMENTATION_ROADMAP.md) |

## 开发与验证

仓库包含两套独立 Gradle 工程。请在对应目录运行命令：

```powershell
# 启动 Desktop Player
cd SessionReplayPlayer
./gradlew :desktopApp:run

# 构建 Android Recorder Demo
cd ../AndroidSessionReplay
./gradlew :app:assembleDebug
```

跨端 fixture、格式冻结与加密兼容性资料位于 [fixtures/](fixtures/) 和播放器文档中。
