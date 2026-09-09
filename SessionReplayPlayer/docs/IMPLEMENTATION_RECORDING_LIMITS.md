# Recorder 文件大小、录制时长与磁盘空间限制实施方案

状态：**已实施（JVM + API 28 真机通过）**  
范围：Android Recorder 容量与存储可靠性。  
前置能力：异常退出恢复与文件完整性校验已完成并通过 API 28 真机验证。

## 验证记录

- JVM：`:app:testDebugUnitTest` 中 `RecorderLimits*` / writer 相关用例通过（2026-09-09）；审查修复后含空 frames 拒绝、`ensureRecordingStopped`、首帧超限回归。
- 编译：`:app:compileDebugAndroidTestKotlin` 通过；专项类 `ReplayRecorderLimitsInstrumentedTest`。
- 真机 instrumentation（2026-09-09）：TCL `ak30a5`，Android 9 / API 28，`ReplayRecorderLimitsInstrumentedTest` **7/7** 通过；`ReplayRecorderReleaseInstrumentedTest` 覆盖 Recording/Preparing/Finalizing 下 `release()` 与主线程同步 `start` 拒绝。

## 1. 目标

本专项为 Recorder 建立三个可执行的生产限制：

- 达到最大录制时长后自动停止采集并走正常 finalize；
- 任何成功生成的 `.replay` 文件都不超过 `maxFileBytes`；
- 开始录制前和录制过程中检查目标文件系统的可用空间，在空间不足时拒绝启动或主动结束录制；
- 所有限制结果都有明确的终止原因、错误类型、日志和测试；
- 自动停止与用户主动 `stop()` 共用一条只执行一次的终止路径。

该任务属于可靠性能力，不恢复阶段 D 的真实性能专项，也不设置 CPU、内存、丢帧或长时间 soak 的验收门槛。

## 2. 非目标与能力边界

本任务不包含：

- 增量写盘、journal 或分段 Replay 格式；
- 进程被系统立即杀死时抢救仍只存在于内存中的帧；
- Replay 文件加密、上传、清理和配额淘汰；
- 对外部进程瞬间耗尽磁盘空间作绝对成功保证；
- 大文件真实性能基准。

当前 Recorder 在录制期间把 frame/event 保存在 `RecordingSessionBuffer`，仅在停止后整体编码写盘。因此本专项能够保证：

1. 达到可观测限制时主动进入 finalize；
2. 超限文件不会作为成功结果发布；
3. 在预留空间仍存在时尽早停止并尝试生成有效文件。

如果未来要求“进程在任意时刻被杀后也能恢复最近帧”，应另立增量持久化专项，而不是扩大本任务范围。

## 3. 现状与缺口

现有 `ReplayRecorderConfig` 已包含：

```kotlin
val maxDurationMs: Long = 5 * 60_000L
val maxFileBytes: Long = 32L * 1024L * 1024L
```

但当前行为仍有以下缺口：

- `elapsedMs()` 只把时间戳钳制到 `maxDurationMs`，不会自动停止录制；
- 达到时长后可能持续产生相同时间戳的 frame/event；
- 文件大小只在最终 JSON 编码后检查，过大时整次录制失败；
- 开始和运行期间都没有检查输出目录可用空间；
- 自动停止没有统一原因，也没有面向调用方的完成通知；
- 用户 `stop()`、时长限制、大小限制和磁盘限制之间缺少竞态规则。

## 4. 行为契约

### 4.1 最大时长

- `maxDurationMs` 使用 `SystemClock.elapsedRealtimeNanos()` 计算；
- 时长从成功进入 Recording 状态开始，暂停时间也计入总时长，与现有时间轴语义保持一致；
- 到达限制后停止采集，追加 `recordingStopped` 事件并异步 finalize；
- 最终 `ReplayFile.durationMs <= maxDurationMs`；
- 时长检查必须独立于 `OnPreDraw`，静止页面同样能够按时停止；
- 用户 `stop()` 与时长自动停止同时发生时，只允许一个请求赢得终止权。

### 4.2 文件大小

- `maxFileBytes` 是正式 UTF-8 Replay JSON 的硬上限；
- Writer 必须在接受会导致预算超限的新任务前触发自动停止；
- 必须为终止事件、JSON 容器字符和少量字段开销预留 `finalizationHeadroomBytes`；
- `AtomicReplayFileWriter` 保留最终精确字节检查，作为最后一道硬保护；
- 不允许通过截断 JSON、删除必需 Full Snapshot 或写入部分文档满足上限；
- 如果单个必需 Full Snapshot 本身无法放入预算，录制以 `FileSizeLimit` 失败，不发布不完整文件。

### 4.3 磁盘空间

- 输出目录不存在时先尝试创建，再检查同一文件系统的可用空间；
- 启动条件建议为：

```text
usableBytes >= minFreeDiskBytes + min(maxFileBytes, initialAllocationBudgetBytes)
```

- 录制期间按 `diskCheckIntervalMs` 检查；
- finalize 前再次检查，所需空间至少覆盖当前预计文件字节数和 `minFreeDiskBytes`；
- 空间降至运行阈值时主动停止，并使用当前有效 buffer finalize；
- `usableSpace == 0` 或探针异常不得被解释为“空间充足”；
- 磁盘检查和 JSON 编码不得在主线程执行。

`minFreeDiskBytes` 是完成写入后希望保留给应用/系统的安全余量，不是 Replay 文件上限。

## 5. API 与模型调整

### 5.1 `ReplayRecorderConfig.kt`

在现有配置上增加：

```kotlin
data class ReplayRecorderConfig(
    // existing fields
    val minFreeDiskBytes: Long = 64L * 1024L * 1024L,
    val diskCheckIntervalMs: Long = 5_000L,
    val finalizationHeadroomBytes: Long = 8L * 1024L,
)
```

建议校验：

```kotlin
require(minFreeDiskBytes >= 0)
require(diskCheckIntervalMs > 0)
require(finalizationHeadroomBytes > 0)
require(finalizationHeadroomBytes < maxFileBytes)
```

默认值需保持保守且适合示例应用。调用方可以按业务场景覆盖，不应读取 Player 的宽松配置反向扩大 Recorder 限制。

### 5.2 终止原因

新增：

```kotlin
enum class RecordingStopReason {
    UserRequested,
    DurationLimit,
    FileSizeLimit,
    LowDiskSpace,
}
```

`RecordingStopReason` 描述“为什么进入 finalize”，不等同于失败：达到时长或磁盘预警后，只要成功写出完整文件，最终结果仍然是成功。

在 `ReplayFile` 中增加带默认值的字段，避免破坏现有具名构造调用：

```kotlin
val stopReason: RecordingStopReason = RecordingStopReason.UserRequested
```

同时为 `recordingStopped` event 增加非敏感 payload：

```json
{
  "reason": "userRequested|durationLimit|fileSizeLimit|lowDiskSpace"
}
```

这是可选 payload 扩展，不改变 Replay Format v1 的 Event 顶层结构。

### 5.3 自动停止通知

现有 `stop(onComplete)` 只覆盖调用方主动停止；自动停止必须有独立通知，否则调用方无法获得最终文件。建议新增监听器：

```kotlin
fun interface ReplayRecorderListener {
    fun onAutoStopped(
        reason: RecordingStopReason,
        result: Result<ReplayFile>,
    )
}
```

`DefaultReplayRecorder` 构造函数增加默认 no-op listener，保持现有调用兼容：

```kotlin
class DefaultReplayRecorder(
    activity: Activity,
    private val config: ReplayRecorderConfig = ReplayRecorderConfig(),
    private val listener: ReplayRecorderListener = ReplayRecorderListener { _, _ -> },
)
```

主动 `stop(onComplete)` 只调用传入的 `onComplete`；自动停止只调用 `listener.onAutoStopped`。两条路径都必须在 writer/finalize 线程完成文件写入后通知，且每次录制最多通知一次。

### 5.4 状态机

建议为 `RecorderState` 增加 `Finalizing`：

```text
Idle/Stopped
    ↓ start
Recording ↔ Paused
    ↓ user/limit stop
Finalizing
    ↓ callback completed+cleanup
Stopped
```

在 `Finalizing` 状态下拒绝 `start`、`pause`、`resume`、`reattach` 和重复 `stop`。这也修复了现有 `state == Stopped` 但旧录制仍在异步 finalize 时可能过早 restart 的窗口。

### 5.5 错误类型

在 `RecorderError.kt` 中增加明确错误：

```kotlin
class InsufficientStorage(
    val requiredBytes: Long,
    val availableBytes: Long?,
    cause: Throwable? = null,
) : RecorderError("Insufficient storage ...", cause)

class StorageCheckFailed(message: String, cause: Throwable? = null) :
    RecorderError(message, cause)

class FileSizeLimitReached(
    val maxFileBytes: Long,
    val estimatedBytes: Long,
) : RecorderError("Replay file size limit reached ...")
```

使用规则：

- 正常达到限制并成功 finalize：`Result.success(ReplayFile(stopReason = ...))`；
- 启动前空间不足：`start()` 返回 `InsufficientStorage`；
- 空间探针无法工作：返回 `StorageCheckFailed`，不能假定空间充足；
- 单个必需任务无法放入文件预算：自动 finalize 最后有效状态；如果连最小可播放文档都无法形成，返回 `FileSizeLimitReached`；
- 最终精确编码意外超过上限：保留现有 `LimitExceeded` 作为硬保护失败。

## 6. 可测试的存储探针

新增 `ReplayStorageProbe.kt`，不要在 `DefaultReplayRecorder` 中直接散布 `StatFs` 调用：

```kotlin
fun interface ReplayStorageProbe {
    fun usableBytes(directory: File): Result<Long>
}

class AndroidReplayStorageProbe : ReplayStorageProbe {
    override fun usableBytes(directory: File): Result<Long> = runCatching {
        val stats = StatFs(directory.absolutePath)
        stats.availableBytes.coerceAtLeast(0L)
    }
}
```

要求：

- 只查询 `ReplayOutput.directory` 所在文件系统；
- `start()` 先创建目录，再执行探针；
- 所有加法使用溢出安全函数，例如 `safeRequiredBytes(a, b)`，超出 `Long.MAX_VALUE` 时按空间不足处理；
- JVM 测试使用 fake probe，不依赖开发机真实磁盘；
- Android 集成测试只验证探针可读取和后台检查流程，不人为填满设备磁盘。

建议启动门槛：

```kotlin
requiredAtStart = safeAdd(config.maxFileBytes, config.minFreeDiskBytes)
```

这个策略会为“录满到配置上限”预留空间，行为最容易解释。如果后续产品希望允许低空间下录制较小文件，应新增明确的 `expectedFileBytes` 配置，而不是隐式降低安全门槛。

## 7. 文件大小预算器

### 7.1 新增 `ReplayEncodedSizeBudget`

大小限制不能继续等到最终整体编码后才发现。新增只在 writer 线程访问的预算器：

```kotlin
sealed interface BudgetAppendResult {
    data class Accepted(val estimatedDocumentBytes: Long) : BudgetAppendResult
    data class WouldExceed(
        val currentBytes: Long,
        val candidateBytes: Long,
        val maxFileBytes: Long,
    ) : BudgetAppendResult
}
```

预算器使用与最终文件完全相同的 `ReplayJson.format` 和 serializer 计算 UTF-8 字节数：

- 用实际 header 编码一个空的 `ReplayDocument`，得到固定基础字节数；
- frame 使用 `ReplayFrame.serializer()` 编码；
- event 使用 `ReplayEvent.serializer()` 编码；
- resource 使用 `ReplayResource.serializer()` 编码；
- 数组第一个元素只增加元素字节数，后续元素额外增加一个逗号字节；
- 可加入 `finalizationHeadroomBytes` 后再与 `maxFileBytes` 比较；
- 所有计数使用 `Long` 和溢出安全加法。

必须增加一个一致性测试：对多种 document 逐项累计预算，最终预算值不得小于完整 `ReplayDocument` 编码后的真实 UTF-8 字节数。若采用精确算法，应直接断言相等。

### 7.2 调整 `RecordingSessionBuffer`

让添加操作返回结果，不再静默写入：

```kotlin
fun tryAddFullSnapshot(...): BudgetAppendResult
fun tryAddEvent(...): BudgetAppendResult
```

顺序必须是：

1. 构造并规范化候选 frame/event；
2. 向预算器询问是否可接受；
3. 只有 `Accepted` 才加入内存列表；
4. `WouldExceed` 时保持 buffer 不变并通知 Recorder 请求自动停止。

必须预留至少一个合法 `recordingStopped` event 的空间。达到大小限制后不得为了写 stop event 删除已有 Full Snapshot。

`estimatedDocumentBytes` 通过 `AtomicLong` 或只读快照暴露给磁盘监控器，但列表本身仍保持 writer 线程独占。

## 8. 统一终止路径

### 8.1 重构 `DefaultReplayRecorder.stop`

将当前 `stop()` 主体抽为单一内部入口：

```kotlin
private fun requestStop(
    reason: RecordingStopReason,
    completion: (Result<ReplayFile>) -> Unit,
): Result<Unit>
```

该方法必须在同一把 `lock` 下完成：

1. 检查状态只能是 Recording/Paused；
2. 立即把状态改为 `Finalizing`，抢占唯一终止权；
3. 取消时长和磁盘监控任务；
4. 捕获最后一个 Full Snapshot；
5. 追加带 reason 的 `recordingStopped`；
6. 停止 `WindowCaptureSession`；
7. 创建唯一 `PendingFinalize`；
8. 请求 writer queue shutdown。

用户路径：

```kotlin
override fun stop(onComplete: (Result<ReplayFile>) -> Unit): Result<Unit> =
    requestStop(RecordingStopReason.UserRequested, onComplete)
```

自动路径在主线程执行 `requestStop`，完成后转发给 listener。自动触发源不得各自复制 stop/finalize 逻辑。

### 8.2 线程约束

- `WindowCaptureSession.start/stop` 和最终 UI snapshot 在主线程执行；
- 文件预算计算、磁盘探针、JSON 编码和文件 IO 在后台执行；
- writer 发现大小超限时，通过 main-thread `Handler` 请求停止；
- 用 `AtomicBoolean autoStopPosted` 防止 writer 和磁盘监控重复投递；
- `requestStop` 在锁内再次检查状态，解决用户 stop 与自动 stop 的竞态；
- listener/callback 必须在释放 Recorder 锁之后调用，避免回调重入死锁。

### 8.3 监控器生命周期

建议新增 `RecordingLimitMonitor`，注入单调时钟、存储探针和调度器。职责：

- `start()` 后安排一次精确的时长截止任务；
- 按 `diskCheckIntervalMs` 周期检查可用空间；
- 比较 `usableBytes` 与 `estimatedDocumentBytes + minFreeDiskBytes`；
- 首次触发后停止继续调度；
- 用户 stop、启动失败和 cleanup 时都必须 cancel；
- 不持有 Activity 强引用。

测试时注入 fake scheduler/clock，避免使用真实 sleep。

## 9. finalize 前磁盘检查

在 `completeFinalize` 构建 document 后、调用 `AtomicReplayFileWriter` 前：

1. 用最终序列化或预算器得到预计字节数；
2. 查询目标目录可用空间；
3. 计算 `required = encodedBytes + minFreeDiskBytes`；
4. 空间不足时返回 `InsufficientStorage`，不得删除已有正式文件；
5. 空间足够时继续现有临时写入、复验、原子移动、正式文件复验流程。

仍需保留 `FileOutputStream` 抛出的 IO 异常映射，因为检查完成后空间仍可能被其他进程占用。此类失败必须通过 completion/listener 返回，不能只写日志。

## 10. 逐文件修改指引

### 10.1 API 层

- `recorder/api/ReplayRecorderConfig.kt`
  - 增加磁盘余量、检查间隔和 finalize headroom；
  - 增加参数合法性及溢出边界校验。
- `recorder/api/RecorderState.kt`
  - 增加 `Finalizing`；更新所有 exhaustive `when`。
- `recorder/api/RecorderError.kt`
  - 增加 `InsufficientStorage`、`StorageCheckFailed`、`FileSizeLimitReached`。
- `recorder/api/ReplayFile.kt`
  - 增加 `stopReason`。
- 新增 `recorder/api/RecordingStopReason.kt`
  - 定义终止原因和 `ReplayRecorderListener`。

### 10.2 Writer 与内部层

- 新增 `recorder/writer/ReplayEncodedSizeBudget.kt`
  - 使用生产 serializer 进行逐项字节预算；
  - 返回 `Accepted/WouldExceed`。
- 修改 `recorder/writer/RecordingSessionBuffer.kt`
  - 添加操作返回预算结果；超限时不改变列表。
- 新增 `recorder/internal/ReplayStorageProbe.kt`
  - Android `StatFs` 实现及可注入接口。
- 新增 `recorder/internal/RecordingLimitMonitor.kt`
  - 时长截止、周期磁盘检查和取消逻辑。
- 修改 `recorder/writer/AtomicReplayFileWriter.kt`
  - 保留现有精确大小检查；不要把预算值当作最终事实。

### 10.3 Recorder 与示例应用

- 修改 `recorder/DefaultReplayRecorder.kt`
  - 启动前目录和空间检查；
  - 创建预算器和限制监控器；
  - 引入 `requestStop` 单一终止路径；
  - writer 超限时投递主线程自动停止；
  - finalize 前再次检查空间；
  - cleanup 取消全部调度任务；
  - 成功文件记录 stop reason。
- 修改 `MainActivity.kt`
  - 注册 listener；显示自动停止原因和最终路径；
  - 不在 Activity 中直接实现限制判断。
- 修改 `performance/PerformanceActivity.kt`
  - 仅适配新增 listener/config；不得把该验证重新描述为性能验收。

## 11. 测试计划

### 11.1 JVM 单元测试

建议新增 `RecorderLimitsTest.kt`：

- config 拒绝负数余量、非正检查间隔和不合法 headroom；
- `safeAdd` 在 `Long` 溢出时返回失败；
- 空目录/合法目录的 fake storage probe 结果正确映射；
- 启动可用空间小于 `maxFileBytes + minFreeDiskBytes` 时拒绝；
- 存储探针异常映射为 `StorageCheckFailed`；
- 大小预算与最终 JSON UTF-8 字节数一致或保持保守上界；
- 候选任务超限时 buffer 不改变；
- 单个必需 Full Snapshot 超限时返回明确失败；
- 达到大小阈值后只请求一次自动停止；
- 时长截止在静止页面条件下仍触发；
- 暂停时间计入 `maxDurationMs`；
- 用户 stop 与每一种自动 stop 并发时 completion 只调用一次；
- `Finalizing` 阶段拒绝 restart；
- cleanup 后监控任务已取消；
- 自动停止成功时 `ReplayFile.stopReason` 正确；
- `recordingStopped` payload reason 正确；
- 最终文件仍通过 `ReplayFileIntegrityChecker` 且不超过上限。

优先使用 fake clock、fake scheduler、fake storage probe，不使用 `Thread.sleep` 制造时序。

### 11.2 Android instrumentation

建议新增 `ReplayRecorderLimitsInstrumentedTest`：

- API 28 真机上，设置很短 `maxDurationMs`，静止 Activity 自动停止并生成有效文件；
- 自动停止 callback 不在主线程执行；
- 生成文件 `length <= maxFileBytes` 且完整性复验成功；
- 使用注入的 fake probe 模拟启动空间不足，确认没有创建 writer/session/temp 文件；
- 使用 fake probe 从充足切换到低空间，确认只自动停止一次；
- 自动停止后允许开始下一次录制；
- 主动 stop 与定时 stop 临界竞态不产生双 callback。

禁止通过实际填满真机磁盘验证低空间路径；使用可注入探针即可避免污染设备。

### 11.3 回归测试

必须继续通过：

- 现有 Recorder JVM 测试；
- `ReplayPendingRecoveryInstrumentedTest`；
- Android → `.replay` → Windows Player fixture；
- Player `:shared:jvmTest` 与 `:desktopApp:test`。

## 12. 实施顺序

1. 增加 API 模型、错误类型和 `Finalizing` 状态。
2. 增加 `ReplayStorageProbe` 与溢出安全字节计算。
3. 实现并测试 `ReplayEncodedSizeBudget`。
4. 调整 `RecordingSessionBuffer` 返回预算结果。
5. 抽取 `DefaultReplayRecorder.requestStop`，先保证主动停止回归通过。
6. 增加时长自动停止。
7. 增加启动前、运行中和 finalize 前磁盘检查。
8. 接入文件大小自动停止。
9. 更新 MainActivity/PerformanceActivity 的自动停止反馈。
10. 跑 JVM、编译 instrumentation、执行 API 28 真机测试。
11. 更新 Roadmap、Recorder 和 Test Plan 状态及验证记录。

每一步完成后先跑相关小测试，避免同时修改状态机、预算和存储检查后难以定位回归。

## 13. 验证命令

Recorder JVM：

```powershell
cd F:\AndroidSessionReplay\AndroidSessionReplay
.\gradlew.bat :app:testDebugUnitTest --no-daemon
```

编译 Android 测试：

```powershell
.\gradlew.bat :app:compileDebugAndroidTestKotlin --no-daemon
```

运行专项 instrumentation：

```powershell
.\gradlew.bat :app:connectedDebugAndroidTest `
  -Pandroid.testInstrumentationRunnerArguments.class=fun.abbas.replay.recorder.ReplayRecorderLimitsInstrumentedTest `
  --no-daemon
```

Player 回归：

```powershell
cd F:\AndroidSessionReplay\SessionReplayPlayer
.\gradlew.bat :shared:jvmTest :desktopApp:test --no-daemon
```

## 14. 完成标准

- 达到 `maxDurationMs` 后无需页面变化即可自动停止；
- 成功生成的正式文件不超过 `maxFileBytes`；
- 空间不足时启动被明确拒绝，且不留下 session/thread/temp 文件；
- 运行中低空间触发一次自动停止，并返回明确 reason/result；
- 用户 stop 与自动 stop 竞态不会双重 finalize 或双重回调；
- `Finalizing` 期间不能启动新录制；
- 所有失败都通过 typed `RecorderError` 或终止 listener 可观察；
- 最终文件通过完整性检查，可由 Windows Player 打开；
- JVM 测试通过，Android instrumentation 在已记录设备上通过；
- 文档明确该能力是可靠性限制，不是真实设备性能验收。
