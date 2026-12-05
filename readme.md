# Android Session Replay

Android 视觉会话回放 SDK 与播放器。SDK 将已绑定窗口中的视觉元素、图片资源和宿主事件写入文件，播放器按录制时间轴重建场景，不重新执行业务逻辑或网络请求。

当前开发线采用 **VSC3** 架构，默认候选版本为 `1.0.0-rc.1`，尚未正式发布。以下接入说明对应当前 `release/1.0.0-rc.1` 源码；旧 `SessionReplay` runtime 仍保留在仓库中，供历史 Demo 和兼容场景使用。

```text
Android 宿主
  VisualReplay.start → attach(Window) / attachPopup(...)
  原生 View + 可选 Compose 显式适配 + 隐私过滤 + 宿主 recordEvent
                              │
              主线程场景采集 → 有界队列 → 后台资源与文件写入
                              │
                    .vsc3 / .vsc3.enc
                              │
              VisualRecordingReader → Desktop Player
```

## 当前实现与模块

| 模块 | 职责 | 平台边界 |
| --- | --- | --- |
| `replay-sdk` | `VisualReplay`、窗口采集、会话调度、恢复及保留规划 | Android minSdk 19 |
| `replay-format` | VSC3 容器、场景模型、PNG 资源、索引与读写接口 | JVM 库，由录制端和桌面端共享源码 |
| `session-replay-api-base` | 隐私标记、保护策略等共享契约 | Android minSdk 19；须使用与 VSC3 候选匹配的版本 |
| `replay-crypto` | `VisualAesGcm` 提供器 | JVM/JCA 库；Android SDK 加密入口要求 API 24 及能力检查通过 |
| `replay-compose` | `VisualComposeCapture` 与显式捕获标记 | Android minSdk 24，可选依赖 |
| `replay-bom` | 统一上述库的候选版本 | 只提供版本约束，不自动引入可选模块 |
| `SessionReplayPlayer/desktopApp` | VSC3 文件打开、场景渲染和时间轴 | Desktop/JVM，是当前 VSC3 播放入口 |
| `SessionReplayPlayer/replay-import` | 将受支持的历史文件转换为 VSC3 | Desktop/JVM 命令行工具 |

基础原生采集覆盖纯色背景、TextView、受支持的 ImageView，以及裁剪、透明度、窗口顺序和隐私遮挡。ImageView 图片仅支持标准 `ColorDrawable` 和未回收、非硬件 Bitmap 的标准 `BitmapDrawable`，不包含自定义子类；不能将其理解为任意 Drawable、自定义 Canvas、视频、SurfaceView 或游戏画面的完整录屏。

Compose 需要显式注册采集标记，不能自动遍历所有 Compose 内容。当前支持填充、普通文本与隐私遮挡；图片资源、样式文本、旋转和缩放尚未接入。支持的坐标变换为平移，祖先关系、顺序与透明度由宿主显式提供。

当前开发线保留静止采样、文字/图片版本缓存和软预算。主线程回调基础周期为 100 ms，静止原生场景每 1 秒兜底遍历；重绘使后续回调重新采样。默认预算为 8 ms，超预算退让到 100～1000 ms，但不会中断正在进行的场景采集或平台绘制。裁剪栈、ID 双缓冲和图片邮箱属于已撤回的实验，见后面的分支状态。

## 快速开始：VSC3 原生录制

### 1. 生成本地候选制品

`replayV3.version` 决定 VSC3 各库及共享 API 的版本。修改源码后使用新的本地版本，避免覆盖已测试或已发布的制品。下面的版本是本地示例，不代表远端已有该版本。

在仓库的 `AndroidSessionReplay/` 目录执行：

```powershell
.\gradlew.bat :session-replay-api-base:publishReleasePublicationToLocalBuildRepository `
  :replay-format:publishReleasePublicationToLocalBuildRepository `
  :replay-sdk:publishReleasePublicationToLocalBuildRepository `
  :replay-crypto:publishReleasePublicationToLocalBuildRepository `
  :replay-compose:publishReleasePublicationToLocalBuildRepository `
  :replay-bom:publishReleasePublicationToLocalBuildRepository `
  '-PreplayV3.version=1.0.0-rc.1-local.20261205' --console=plain
```

输出仓库为 `AndroidSessionReplay/build/maven-local`，不会上传远端。正式候选的构建与制品验证流程见[发布前检查](docs/recording-v3-release-preflight.md)。

### 2. 添加仓库与依赖

在消费端 `settings.gradle.kts` 的仓库列表中加入本地路径，替换为实际检出目录：

```kotlin
maven {
    name = "ReplayLocal"
    url = uri("F:/AndroidSessionReplay/AndroidSessionReplay/build/maven-local")
}
```

在消费端模块的 `build.gradle.kts` 中配置：

```kotlin
val replayVersion = "1.0.0-rc.1-local.20261205"
dependencies {
    implementation(platform("io.github.abdulla-abs:replay-bom:$replayVersion"))
    implementation("io.github.abdulla-abs:replay-sdk")

    // 按需要添加；Compose 或 Android 加密接入要求 API 24。
    // implementation("io.github.abdulla-abs:replay-compose")
    // implementation("io.github.abdulla-abs:replay-crypto")
}
```

API 19 的基础原生录制也使用 `replay-sdk`，无需转向旧 legacy runtime。不要强制将传递依赖 `session-replay-api-base` 降到历史 `0.2.0`，它缺少当前采集器使用的隐私修订接口。旧 `session-replay-bom` 与新 `replay-bom` 属于不同版本体系。

### 3. 开始、绑定和结束

以下是单 Activity 的最小接入示例。宿主在用户授权并符合业务录制条件后调用 `startRecording()`，在业务结束时调用 `stopRecording()`。SDK 不提供全局 `initialize` 或 `release` 步骤。

```kotlin
import android.app.Activity
import android.util.Log
import `fun`.abbas.replay.sdk.VisualRecording
import `fun`.abbas.replay.sdk.VisualRecordingResult
import `fun`.abbas.replay.sdk.VisualReplay
import `fun`.abbas.replay.sdk.VisualReplayConfig
import `fun`.abbas.replay.sdk.VisualStartResult
import java.io.File

class ReplayActivity : Activity() {
    private var recording: VisualRecording? = null
    private var binding: VisualRecording.WindowBinding? = null

    fun startRecording() {
        if (recording != null) return
        val result = VisualReplay.start(
            this,
            VisualReplayConfig(outputDirectory = File(filesDir, "replays-v3")),
        ) { finished ->
            recording = null
            binding = null
            when (finished) {
                is VisualRecordingResult.Published -> {
                    // finished.file 已完成发布，由宿主保存或导出。
                    Log.i("Replay", "Published: ${finished.file.name}")
                }
                is VisualRecordingResult.Failed -> {
                    Log.e("Replay", "Failed: ${finished.stage}", finished.cause)
                }
            }
        }
        when (result) {
            is VisualStartResult.Started -> {
                recording = result.recording
                binding = result.recording.attach(window)
                result.recording.recordEvent("screen:example")
            }
            VisualStartResult.Unsupported -> {
                Log.w("Replay", "Requested protection is unsupported")
            }
        }
    }

    fun stopRecording() {
        binding?.detach()
        binding = null
        recording?.takeUnless { it.isStopped }?.stop()
    }

    override fun onDestroy() {
        stopRecording()
        super.onDestroy()
    }
}
```

`start`、窗口绑定、事件写入、`pause/resume/stop` 和 `isStopped` 检查都在主线程调用，终态回调也在主线程。`stop()` 只发起停止并排空已接受工作，文件结果以 `start` 时传入的回调为准；容量、队列或场景限制也可能提前结束会话，需处理 `Published.reason` 与失败结果。

跨 Activity 会话由宿主管理：前台绑定窗口，离开时 `detach()`，没有可采集窗口时调用 `pause()`，返回后重新绑定并 `resume()`。暂停保留时间轴时长。Activity/Dialog 用 `attach(window)`，Popup 在显示后用 `attachPopup(popup, ownerWindow)`，关闭时解绑。实际宿主示例见 [NativeReplaySession.kt](AndroidSessionReplay/app/src/main/java/fun/abbas/replay/NativeReplaySession.kt)。

## 宿主事件、Compose 与隐私

VSC3 不自动拦截点击、触摸、滚动或页面生命周期。视觉状态通过周期采集和重绘失效检查更新；如果回放需要操作标记，由宿主调用 `recordEvent(name, payloadJson)`。Demo 的触摸转发也由宿主实现。

Compose 接入需要将同一个 `VisualComposeCapture` 实例加入 `VisualReplayConfig.adapters`，并在目标组件上配置 `Modifier.visualCapture`。普通文本可用 `visualText` 转换布局结果。示例见 [ComposeReplayActivity.kt](AndroidSessionReplay/app/src/main/java/fun/abbas/replay/ComposeReplayActivity.kt) 和[适配器实现](AndroidSessionReplay/replay-compose/src/main/java/fun/abbas/replay/compose/VisualComposeCapture.kt)。

原生 View 使用 `ReplayPrivacy` 标记，支持继承的遮罩或阻断。原生 EditText 默认遮罩，密码内容保持保护，`FLAG_SECURE` 窗口不采集。Compose 的 `parentKey`、隐私标记和绘制供应函数同样需要显式配置，不能假设适配器会自动推断全部敏感内容。

需要加密时仍调用同一个 `VisualReplay.start`，配置 `protection = ReplayProtection.EncryptedPortable` 和非空 `encryption` 提供器。可选库 `VisualAesGcm` 使用 AES-256-GCM，其密钥供应函数每次须返回新的 32 字节密钥副本，库会清零取得的副本。宿主负责原密钥保管和回放端分发。Android 加密要求 API 24 且提供器能力检查通过；不满足时返回 `Unsupported`，不会自动降为明文。实际接入见 [NativeReplaySession.kt](AndroidSessionReplay/app/src/main/java/fun/abbas/replay/NativeReplaySession.kt) 与[加密强停回归](docs/recording-v3-native-encrypted-force-stop.md)。

## 文件、恢复与保留

| 文件 | 当前用途 |
| --- | --- |
| `replay-*.vsc3` | 已发布的明文 VSC3 |
| `replay-*.vsc3.enc` | 已发布的认证加密 VSC3 |
| `*.vsc3.pending` / `*.vsc3.enc.pending` | 尚未发布或被中断的录制 |

未指定目录时，SDK 写入 `filesDir/replays-v3`。默认 `captureImages = true`，图片写为独立 PNG 资源，当前选择 `VisualFormatRevision.V2`；关闭图片时使用 V1。两者均属于 VSC3 容器，与旧 JSON/Protobuf `.replay*` 格式不同。默认单文件上限为 64 MiB。

应用可在后台线程调用 `VisualReplay.recoverPending(directory, encryption)`，校验并恢复中断文件的有效提交前缀。加密文件需要原密钥；恢复不会将损坏或缺密钥的文件降级为明文。恢复与完成结果都要由宿主处理，SDK 不自动上传或导出。

`VisualReplayRetention.plan` 只根据宿主提供的“已确认取走”文件索引生成清理计划，默认不自动运行，也不删除文件。`VisualReplayRetentionPolicy` 的默认值为 7 天、20 份和 512 MiB，只有显式调用计划接口时生效；原件和导出副本分目录管理，不是合计全局容量限额。

## 打开回放与历史兼容

在仓库的 `SessionReplayPlayer/` 目录执行：

```powershell
.\gradlew.bat :desktopApp:run
```

Desktop Player 按内容识别 VSC3，支持 `.vsc3` 和加密 VSC3；加密文件需要对应的密钥。VSC3 由 `VisualRecordingReader` 按场景与资源读取，播放器不会重跑原 App。

历史 `.replay`、`.replay.pb`、`.replay.enc` 的模型、解码和兼容逻辑仍在仓库中；桌面打开路径保留历史格式处理。`replay-import` 可把受支持历史文件转换成 VSC3，不代表旧容器就是新录制器的输出格式。Android、iOS 宿主目录仍保留，不能据此宣称它们已完成与 Desktop 同等的 VSC3 播放验收。

## 仓库与验证入口

仓库包含两套独立 Gradle 工程，使用各自的 wrapper：

| 路径 | 内容 |
| --- | --- |
| [AndroidSessionReplay/](AndroidSessionReplay/) | SDK、共享契约、原生/Compose Demo 和消费端 fixture；使用 AGP 9.2.1、Gradle 9.4.1、Kotlin 2.2.10 |
| [SessionReplayPlayer/](SessionReplayPlayer/) | Desktop 播放器、共享历史模型和格式导入；使用 Gradle 9.1.0 |
| [tools/vsc3-consumer-fixture/](tools/vsc3-consumer-fixture/) | 从本地候选仓库解析制品的独立消费端 |
| [fixtures/](fixtures/) | 格式与跨工程兼容性资料 |

在 `AndroidSessionReplay/` 目录进行无设备检查：

```powershell
.\gradlew.bat :replay-sdk:testDebugUnitTest :replay-sdk:assembleRelease `
  :replay-sdk:assembleDebugAndroidTest :replay-sdk:lintRelease --console=plain
.\gradlew.bat :app:assembleDebug :replay-v3-smoke:assembleDebug --console=plain
```

`assembleDebugAndroidTest` 只构建测试 APK，不运行设备测试。当前分支回退后的 20 项 JVM 单测、Release 构建、测试 APK 构建和 Lint 已通过；本次 README 更新没有新增性能实测。API 19 APK 构建通过不等于 API 19 真机验收通过。

## 文档导航

| 内容 | 文档或源码 |
| --- | --- |
| VSC3 候选依赖、发布状态与迁移 | [候选发布说明](docs/recording-v3-release-notes.md)、[发布前检查](docs/recording-v3-release-preflight.md) |
| 容器、场景和资源模型 | [VSC3 协议](docs/visual-scene-v3-protocol.md)、[VisualScene.kt](AndroidSessionReplay/replay-format/src/main/kotlin/fun/abbas/replay/format/VisualScene.kt) |
| 原生窗口和应用会话 | [原生迁移记录](docs/recording-v3-native-migration.md)、[NativeReplaySession.kt](AndroidSessionReplay/app/src/main/java/fun/abbas/replay/NativeReplaySession.kt) |
| Compose 能力与迁移 | [Compose 迁移](docs/recording-v3-compose-migration.md)、[VisualComposeCapture.kt](AndroidSessionReplay/replay-compose/src/main/java/fun/abbas/replay/compose/VisualComposeCapture.kt) |
| 格式恢复和按需读取 | [VisualRecordingReader.kt](AndroidSessionReplay/replay-format/src/main/kotlin/fun/abbas/replay/format/VisualRecordingReader.kt) |
| 当前采样、缓存与软预算 | [采集优化记录](docs/visual-scene-v3-capture-optimization-20261204.md) |
| TV 设备、测试口径与逐轮数据 | [实测记录](docs/tv-performance-20261204.md)、[数据 JSON](docs/tv-performance-20261204.json) |
| 已撤回实验的实现与风险 | [主线程与图片回传实验](docs/visual-scene-v3-main-thread-20261204.md) |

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

## 历史实机效果截图

| |
| :---: |
| **实机界面**<br>![实机界面](screenshot/origin1.png) |
| **Player 回放**<br>![Player 回放](screenshot/player1.png) |
