# 异常退出恢复与 Replay 文件完整性校验实施方案

状态：**已验证**（性能专项结论：明文流式 integrity 已达成内存目标；finalize 延迟不作为当前交付阻塞项）
范围：Android Recorder 文件可靠性，不包含真实性能验收、加密和上传能力。

### 验证记录（2026-09-10）

| 项 | 结果 |
|---|---|
| JVM | `:session-replay-file:testDebugUnitTest`（含流式 integrity / 尾逗号）通过 |
| Android instrumentation | `ReplayPendingRecoveryInstrumentedTest` **3/3 通过** |
| 设备 | TCL Multimedia `ak30a5`（`192.168.5.135:5555`），Android **9** / API **28** |
| 命令 | `.\gradlew.bat :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=fun.abbas.replay.recorder.ReplayPendingRecoveryInstrumentedTest"` |
| 说明 | `scheduleRecoverPending` 回调在主线程投递；instrumented 用例须在 instrumentation 线程 `await`，避免在 `onActivity` 主线程死锁 |

说明：`connectedDebugAndroidTest` 不支持 `--tests`；需用 `android.testInstrumentationRunnerArguments.class` 过滤。本验证属于可靠性/故障恢复，不是真实设备性能验收。

### 历史验证记录（2026-09-09）

| 项 | 结果 |
|---|---|
| JVM | `:app:testDebugUnitTest --tests 'fun.abbas.replay.recorder.writer.*'` 通过（含严格 UTF-8、`Failed` 映射、sha256、幂等恢复） |
| Android instrumentation | `ReplayPendingRecoveryInstrumentedTest` **3/3 通过** |
| 设备 | TCL Multimedia `ak30a5`（`192.168.5.135:5555`），Android **9** / API **28** |
| 命令 | `.\gradlew.bat :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=fun.abbas.replay.recorder.ReplayPendingRecoveryInstrumentedTest"` |

## 1. 目标

在不改变 Replay Format v1 顶层结构的前提下，实现：

- 录制异常退出后发现并处理残留的 `.replay.tmp` 文件；
- 只有通过完整性校验的临时文件才能恢复为正式 `.replay` 文件；
- 正常写入和异常恢复共用同一套结构校验规则；
- 资源 `sha256` 字段得到实际验证；
- 恢复流程可重复执行，不覆盖已有的有效正式文件；
- 通过 JVM 和 Android 集成测试验证文件可靠性。

本任务不把 JVM/合成测试称为真实设备性能验收，也不引入长时间录制、丢帧和内存性能门槛。

## 2. 当前基础与缺口

当前 `AtomicReplayFileWriter` 已采用以下流程：

```text
写入 .replay.tmp → flush/fd.sync → 原子替换为 .replay
```

`ReplayWriterValidator` 已覆盖格式、版本、时间戳、节点拓扑、资源大小和 Base64 长度校验。

仍需补齐：

- 应用异常退出后没有统一的 `.replay.tmp` 扫描和恢复入口；
- `REPLAY_FORMAT_V1.md` 已定义资源 `sha256` 规则，但 Writer Validator 尚未完整执行该校验；
- 写入完成后缺少对最终文件的重新读取校验；
- 暂无“可恢复、损坏、已存在有效正式文件”等明确结果分类；
- 缺少截断文件、哈希不匹配和恢复幂等性的测试。

## 3. 设计原则

1. 无法证明完整性的文件不得自动成为正式 `.replay`。
2. 正常写入和异常恢复必须使用同一套完整性检查器。
3. 正式文件已存在且有效时不得被临时文件覆盖。
4. 恢复失败时默认保留临时文件，便于诊断；清理策略另行决定。
5. 第一版不尝试修复半截 JSON，只做可靠识别、拒绝和保留。
6. 恢复扫描不应阻塞录制启动的主线程路径。

## 4. 文件生命周期

现有文件命名保持不变：

```text
<session-id>.replay.tmp
<session-id>.replay
```

推荐生命周期：

```text
准备录制
  ↓
写入并同步 .replay.tmp
  ↓
完整性校验 .replay.tmp
  ↓
原子移动为 .replay
  ↓
重新校验 .replay
```

异常退出后，下次初始化扫描指定输出目录中的 `.replay.tmp`：

1. 文件不存在、为空或超过 `maxFileBytes`：拒绝恢复；
2. UTF-8、JSON 或 Replay 结构校验失败：拒绝恢复并保留文件；
3. 校验通过且正式文件不存在：原子移动为 `.replay`；
4. 正式文件已存在且有效：保留正式文件，临时文件不得覆盖；
5. 恢复成功后临时文件不再存在。

恢复操作必须是幂等的，重复扫描不能生成重复正式文件或覆盖有效文件。

## 5. 组件拆分

### 5.1 `ReplayFileIntegrityChecker`

新增统一的文件级完整性检查器，建议放在 Recorder writer 相关包中：

```kotlin
class ReplayFileIntegrityChecker(
    private val maxFileBytes: Long,
) {
    fun check(file: File): Result<IntegrityReport>
}
```

`IntegrityReport` 至少包含：文件字节数、文件 SHA-256、frame/event/resource 数量。

生产路径（2026-09-10 起）委托 `StreamingReplayIntegrityChecker`：

1. 文件存在、可读且未超过大小限制；
2. 边读边算文件 SHA-256（`DigestInputStream`），超过 `maxFileBytes` 立即失败；
3. 严格 UTF-8 JSON tokenizer 顺序扫描（不持有完整 JSON String / ByteArray / `ReplayDocument`）；
4. 流式校验顶层字段、header、frames（Full Snapshot 拓扑）、events、resources（Base64 / `byteSize` / `sha256`）；
5. 生成 `IntegrityReport`（含可选 `fullSnapshotCount` / `durationMs`）。

对照 / 调试仍保留 `FullReplayIntegrityChecker`（整文件 decode → `ReplayWriterValidator`）。加密 envelope 内层校验暂仍走完整 decode（P2）。

文件级 SHA-256用于报告、日志和后续上传协议，不写入 Replay JSON 自身，避免自引用。

### 5.2 `PendingReplayRecovery`

新增独立恢复组件，不将目录扫描逻辑直接塞入 `DefaultReplayRecorder`：

```kotlin
class PendingReplayRecovery(
    private val checker: ReplayFileIntegrityChecker,
) {
    fun recover(directory: File): List<PendingReplayResult>
}
```

结果至少区分：

- `Recovered`：临时文件通过校验并已恢复；
- `Rejected`：发现但校验失败，保留临时文件和原因；
- `Ignored`：因有效正式文件已存在或不符合扫描命名规则而跳过；
- `Failed`：目录扫描或恢复流水线异常（不可伪装成“无待恢复文件”）。

UTF-8 解码使用 `CodingErrorAction.REPORT` 严格模式，非法字节不得被替换后继续当作有效 Replay。

恢复入口可放在应用初始化或录制功能首次初始化阶段，但必须在后台线程执行；异常需写入日志，并通过 `Failed` / `onError` 对调用方可见。

### 5.3 `AtomicReplayFileWriter`

在现有 Writer 上补充：

- 写入临时文件后执行完整性复验；
- 原子移动后确认正式文件存在并再次复验；
- 复验失败时不得返回成功；
- 失败时保持旧正式文件不变，并按策略保留临时文件。

## 6. SHA-256 校验

Replay Format v1 的资源字段已有可选 `sha256`。实现时应：

- 对 Base64 解码后的原始字节计算 SHA-256；
- 使用小写十六进制作为标准输出；
- 校验哈希长度和字符集；
- 哈希不匹配时返回明确的资源 ID 和错误原因；
- `byteSize` 与实际解码长度不一致时先于哈希校验失败。

需要同步明确 `data == null` 的规则：如果 `byteSize > 0`，应判定为无效；是否允许零字节资源需在格式文档中固定。

## 7. 错误分类

恢复和校验不应把所有问题都压缩成 `WriteFailed`。建议至少区分：

- 文件不存在或不可读；
- 文件超过大小限制；
- UTF-8/JSON 无效；
- Replay 结构无效；
- 资源 `byteSize` 不匹配；
- 资源 SHA-256 不匹配；
- 原子移动失败；
- 最终文件复验失败。

错误信息必须适合日志和测试断言，不应包含敏感文本或 Replay 中的用户输入内容。

## 8. 测试计划

### 8.1 JVM 单元测试

- 合法 `.replay.tmp` 可恢复为 `.replay`；
- 截断 JSON 不得恢复；
- JSON 可解析但结构非法不得恢复；
- 资源 `sha256` 正确时通过；
- 资源 `sha256` 错误时失败；
- 文件超过 `maxFileBytes` 时失败；
- 正式文件已存在且有效时不被覆盖；
- 正式文件损坏、临时文件有效时可恢复；
- 恢复失败时临时文件保留；
- 恢复成功后临时文件消失；
- 重复恢复调用具有幂等性；
- 正常写入后的正式文件可被重新完整性校验。

### 8.2 Android 集成测试

- 使用真实 Android `Context` 私有目录进行临时文件扫描；
- 模拟异常退出后重新初始化能够恢复完整临时文件；
- 恢复过程不在主线程执行；
- Recorder 正常停止后生成的文件可重新打开和校验；
- 恢复失败不会影响后续新录制；
- Android → `.replay` → Windows Player fixture 回归继续通过。

这些测试属于可靠性和故障恢复测试，不是实际设备性能验收。

## 9. 实施顺序

```text
统一完整性检查器
→ 补齐资源 SHA-256 校验
→ 加强 AtomicReplayFileWriter 写入后复验
→ 实现 PendingReplayRecovery
→ JVM 单元测试
→ Android 集成测试
→ 更新格式、Recorder、路线图和测试文档
```

## 10. 完成标准

- 正常停止流程行为不回归；
- 异常退出留下的完整临时文件可在下次初始化时恢复；
- 截断、篡改或超限文件不会被提升为正式文件；
- 资源 `sha256` 得到实际验证；
- 正式文件在返回调用方前已经过复验；
- 恢复流程可重复执行且不覆盖有效文件；
- 现有跨项目 fixture 和 Player 回归测试通过；
- 文档明确该任务属于可靠性专项，不改变阶段 D 性能专项暂缓结论。
