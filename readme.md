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

仓库同时保留 **0.2.0 旧线路**和 **VSC3 1.0.0-rc.1 候选线路**。下文 `SessionReplay` 快速开始对应旧线路；VSC3 的依赖与迁移见[候选发布说明](docs/recording-v3-release-notes.md)。详细变更请参阅 [CHANGELOG.md](CHANGELOG.md)。

## 分支状态（2026-12-05）

| 分支 | 代码状态 |
| --- | --- |
| `release/1.0.0-rc.1` | 当前开发线，恢复到第二轮实验之前；保留静止降频、软预算、图片版本复用、BoringLayout 缓存修复及文件保留规划 |
| `codex/replay-performance-experiment-20261205` | 保存 `ef560be` 的完整优化版本，包括裁剪栈、视图 ID 双缓冲和图片回传邮箱，供后续拆分验证 |
| `master` | 原有稳定基线，本次未修改；此前未合入上述优化 |

本次撤回第二轮裁剪与图片邮箱实验，没有撤回第一轮优化。回退的两份采集源码与第二轮实验前归档的 SHA-256 一致。下文继续保留失败实验和测试数据，不能将实验包 `2026120405` 的结果当成当前开发线的新测试结果。代码回退没有重新部署电视 APK，也没有改写远端历史。

回退后验证：20 项 JVM 单测、Release 构建、AndroidTest APK 构建和 Release Lint 通过。本次没有新增真机性能测量，历史实验的 25 项单测、20 项真机用例计数不作为回退后的新验证结果。

## TV 实机性能记录（2026-12-04）

**第二轮实验尚未通过整体性能验收，已从当前开发线撤回。** 实验中操作阶段单次场景采集约快 10%，但主线程总 CPU 基本持平，帧耗时 P95 和启动时间出现退步，原因尚未完全定位。保留的第一轮版本也不代表整体性能已验收通过。

### 设备和测试条件

| 项目 | 实测或系统上报 |
| --- | --- |
| 厂商与系统型号 | TCL Multimedia / TCL，`ak30a5`；商品型号未核实，“雷鸟”是测试包渠道 |
| 系统 | Android 9，API 28；安全补丁 2018-08-05 |
| 平台与 CPU | Amlogic，平台 `t5`；4 核，最高频率 1.8 GHz，调速器 `tcl_schedutil` |
| 运行 ABI | `armeabi-v7a,armeabi`，32 位；CPU part 为 `0xd04` |
| GPU | ARM Mali-G31，OpenGL ES 3.2 |
| 内存 | 系统可见 MemTotal 为 2,045,896 KiB，约 1.95 GiB |
| 显示 | 1920×1080，约 60 Hz，逻辑密度 240 dpi |
| 测试设备 | `192.168.5.135:5555`，同一电视保留应用数据 |
| 应用与构建 | TV 雷鸟 `consumerLeiniaoDebug` 混淆包，minSdk 19；基础 SDK 为 VSC3 候选线路 |

最后一批包含旧、新开启录制各三轮，新版关闭录制三轮，旧、新系统跟踪各一轮。每轮强停后启动，约 15 秒后准备采集，再交替发送左右键 24 次，每 2 秒一次，操作段约 48 秒。随后测静止 CPU，并等待原约 119.5 秒录制窗口自然结束。系统跟踪单独执行，不混入常规三轮中位数。

CPU 按单核统计，100% 表示占满一个核心。内存为 PSS 快照，帧分位来自 `gfxinfo` 分桶。未锁定频率、温度、网络响应或 JIT 状态；未覆盖游戏、API 19 真机或 Release 包。详细设备来源、方法和[各批次结果](docs/tv-performance-20261204.md)另存文档，[逐轮数据与摘要](docs/tv-performance-20261204.json)保存在仓库中。

### 第二轮实验的最后一批常规测试

下表均为三轮中位数。“修改前”指已包含静止降频与文字缓存修复的版本，本轮继续加入裁剪栈、视图 ID 表复用和图片结果邮箱。

| 指标 | 修改前开启录制 | 修改后开启录制 | 修改后关闭录制 |
| --- | ---: | ---: | ---: |
| 启动 Activity，ThisTime | 3686 ms | 3754 ms | 3608 ms |
| 大厅内容首帧，导航起算 | 4845 ms | 5379 ms | 4452 ms |
| 操作进程 CPU | 105.10% | 101.26% | 85.64% |
| 操作主线程 CPU | 18.80% | 18.75% | 13.55% |
| 静止主线程 CPU | 0.74% | 0.66% | 0.08% |
| 操作后 PSS | 221.81 MiB | 220.57 MiB | 218.27 MiB |
| 帧耗时 P95 | 250 ms | 300 ms | 150 ms |
| 帧耗时 P99 | 950 ms | 750 ms | 650 ms |

首轮 `am start` 的 TotalTime 与实际等待时间不一致，最后一批统一使用 ThisTime；此前批次使用 TotalTime，不能直接混合统计。

### P95 退步与局部收益

| 批次与版本 | 三轮 P95 | 中位数 |
| --- | --- | ---: |
| 前一批，修改前同一诊断包 | 200、200、200 ms | 200 ms |
| 本批，修改前同一诊断包 | 250、200、350 ms | 250 ms |
| 本批，修改后诊断包 | 200、350、300 ms | 300 ms |

跨批次 200→300 ms 为上涨 50%，本批新旧对照 250→300 ms 为上涨 20%。旧包跨批次也变慢，说明存在波动，但不能据此否定新版退步。新版坏轮次多了几帧 300～500 ms 的慢帧；其中可见较大的帧开始前延迟，尚未确认具体由哪些 SDK 或业务回调造成。

单独跟踪中，两版均有 80 次场景采集、143 次图片任务。场景采集墙钟 P95 为 14.157→12.700 ms，累计场景 CPU 为 584.400→526.036 ms。旧包捕获到写线程作为持有者的消息队列等待 11 次，最大 1.629 ms，新版同段未捕获到；其他采集队列锁竞争仍存在。局部收益不能替代整帧指标，8 ms 仍是软预算。

图片结果改由现有采样回调回收，可能晚一个调度周期，短暂图片可能来不及绑定。图片变更到首次绑定的全路径测试观测为 287 ms，没有旧版对照；这不是邮箱自身等待时间。新包还出现约 26 ms 的 R8 合并类校验，是初始化新增成本的线索，尚未通过独立实验确认因果。

### 验证与版本

- 25 项 JVM 单测、Release 构建和 Release Lint 通过。
- 真机 20 项不同用例，19 项通过；唯一失败为此前已复现的透明度断言：预期 33，实际 66。
- 8 份对照与跟踪录制正常结束，原件、导出副本和拉取文件哈希一致，通过 reader 回读与 PNG 抽查。抽查不能替代逐帧视觉验收。
- SDK 本地验证版本为 `1.0.0-rc.1-tvscene.20261204.2`，最终 TV 包为 `2026120405`；常规对照使用诊断包 `2026120404` 和 `2026120406`。这些是本地验证制品，不代表正式发布。
- 本轮保持业务列表、压缩算法、录制窗口和启停时机。文件保留 API 只生成清理计划，默认不删除历史录制。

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
