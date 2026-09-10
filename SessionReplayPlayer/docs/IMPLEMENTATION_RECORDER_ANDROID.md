# Android Recorder 实施文档

## 1. 目标与范围

本文说明 Android Recorder MVP 的实现方式。目标是：在真实 Android App 中采集用户实际看到的传统 View 页面状态，导出符合 `android-session-replay` v1 的 `.replay` 文件，并由现有 Player 打开和回放。

当前已完成的 Recorder MVP 只覆盖：

- 单 Activity 的传统 View 页面；
- `TextView`、`Button`、`EditText`、`ImageView`、`RecyclerView` 等基础控件；
- `start`、`pause`、`resume`、`stop` 生命周期；
- `OnPreDraw` 状态确认、周期性 Full Snapshot 和基础事件；
- JSON `.replay` 文件及后台写入；
- 默认敏感文本脱敏。

暂不覆盖 Compose、Diff 优化、PixelCopy、Dialog/Popup 多 Window、上传、远程播放和加密。

后续生产化方向见 [IMPLEMENTATION_RECORDER_SDK.md](IMPLEMENTATION_RECORDER_SDK.md)。其中 SDK 化是下一阶段最高优先级；抗打断、二进制格式、Dialog/Popup 和实时流按依赖顺序逐步实施。

权威格式以 [REPLAY_FORMAT_V1.md](REPLAY_FORMAT_V1.md) 为准。本文不得通过实现约定改变格式含义。

## 2. 完成定义

用户在示例 App 中执行以下流程：

```text
start → 修改页面/点击/滚动 → pause/resume → stop → 生成 .replay → Player 打开并回放
```

完成后必须满足：

1. 文件可以被 v1 Player 解码；
2. 至少包含三个时间不同的 Full Snapshot；
3. 页面没有用户事件时，程序主动修改 TextView 仍能被采集；
4. 文件中的 frame 和 event 时间戳非递减；
5. 节点树无环、父子关系一致且所有节点可达；
6. Recorder 不在主线程执行 JSON 编码和文件写入；
7. `stop` 后文件句柄、监听器、队列和 Activity 引用均被释放；
8. 密码和输入框内容不会以明文进入文件。

## 3. 推荐模块与依赖方向

如果 Recorder 从示例 App 中抽出，建议建立独立 Android library：

```text
:recorder-android
  :api          // 对外 Recorder API、配置、状态
  :capture      // Window/View 树采集、事件监听
  :writer       // v1 model、校验、JSON 编码、文件写入
```

第一版也可以先放在 `AndroidSessionReplay/app` 内验证，但采集逻辑、格式模型和文件写入应保持独立 package，后续再移动到模块。

依赖方向必须保持：

```text
app → recorder-android → replay-format/model
```

Recorder 不应依赖 Desktop Player 的渲染或 ViewModel。若格式模型未来被 Player 和 Recorder 共用，应抽为无 Android 依赖的 `replay-format` 模块。

## 4. 对外 API

建议提供最小 API：

```kotlin
interface ReplayRecorder {
    fun start(output: ReplayOutput): Result<Unit>
    fun pause(): Result<Unit>
    fun resume(): Result<Unit>
    fun stop(): Result<ReplayFile>
}
```

配置至少包括：

- `sampleIntervalMs`：普通采样间隔；
- `fullSnapshotIntervalMs`：周期性 Full Snapshot 间隔；
- `maxDurationMs`；
- `maxFileBytes`；
- `queueCapacity`；
- 脱敏和 block 配置；
- 是否记录触摸坐标。

状态转换必须显式限制：

```text
Idle → Recording → Paused → Recording → Stopped
Idle → Recording → Stopped
```

重复 `start`、`pause`、`resume` 或 `stop` 应返回可诊断错误，不得静默创建第二个写入任务。

## 5. 录制生命周期

### start

1. 创建唯一 recording id 和临时输出文件；
2. 记录 monotonic 起始时间；
3. 注册 Activity/Window 观察；
4. 注册 `OnPreDraw` 和触摸/点击监听；
5. 写入 `recordingStarted` event；
6. 立即采集第一份 Full Snapshot。

### pause/resume

暂停时停止采集新 frame，但不销毁当前 Window 观察器；写入对应 event。恢复时重新建立采样基线，并立即写入一份 Full Snapshot，避免暂停期间的差量状态无法恢复。

### stop

1. 停止接收新采集任务；
2. 写入最后一个 Full Snapshot 和 `recordingStopped` event；
3. 等待队列排空，或按明确策略丢弃超时任务；
4. 写入顶层结束信息并关闭临时文件；
5. 原子重命名为最终 `.replay` 文件；
6. 注销监听器并清理引用。

如果进程在写入期间异常退出，临时文件不得伪装成完整 `.replay`。下次初始化时由 `PendingReplayRecovery` 在后台扫描 `*.replay.tmp`：仅当统一完整性检查通过且不存在有效正式文件时，才原子恢复为 `.replay`；校验失败则保留临时文件供诊断。详见 [IMPLEMENTATION_RECOVERY_INTEGRITY.md](IMPLEMENTATION_RECOVERY_INTEGRITY.md)。

## 6. View 树采集

采集入口使用每个目标 Window 的 `decorView`。在 `OnPreDraw` 回调中只做轻量判断：

1. 检查是否处于 Recording 状态；
2. 读取 monotonic timestamp；
3. 计算当前 View 树的轻量 signature；
4. 若 signature 未变化且未到周期性 Full Snapshot 时间，则跳过深度编码；
5. 若变化，提交后台采集任务。

Full Snapshot 至少记录：

- 节点唯一 id；
- 节点类型；
- 父节点和 children；
- bounds；
- visibility、alpha、enabled、selected 等基础属性；
- 可安全采集的文本；
- 图片或复杂自定义 View 的占位信息；
- Window 和屏幕元数据。

节点 id 必须在同一 recording 内稳定。不能使用每次遍历都会变化的数组下标作为唯一 id。优先使用 Recorder 自己维护的 View identity map，并在 View 销毁或脱离 Window 时清理。

第一版不应尝试序列化任意 View 的全部字段，也不应调用会触发业务逻辑或重新布局的方法。

## 7. 时间轴与事件

所有时间均使用 `SystemClock.elapsedRealtimeNanos()` 换算为从录制开始算起的毫秒数，不使用 wall clock。

写入前统一通过 `TimelineNormalizer`：

- 将负值归零；
- 保证 frame 和 event 各自按非递减时间排序；
- 同一时间戳保留提交顺序；
- 拒绝超过录制时长或溢出的值。

第一版事件类型：

- `recordingStarted`、`recordingPaused`、`recordingResumed`、`recordingStopped`；
- `click`；
- `touchDown`、`touchUp`；
- `scroll`；
- `activityChanged`、`windowChanged`。

事件只用于时间轴、点击覆盖层和诊断，不作为页面状态恢复的依据。

## 8. 脱敏与安全边界

默认策略：

- `PasswordTransformationMethod` 或密码输入类型的文本写为占位符；
- `EditText` 默认只记录类型和 bounds，不记录内容；
- 支持 View 级 `mask`、`unmask`、`block` 标记（公共 API：`ReplayPrivacy` / `ReplayPrivacyMode`）；
- 被 `block` 的子树输出为 `type = blocked` 占位节点（保留 bounds，不采集子内容）；
- 脱敏必须在后台编码前完成，避免明文进入队列或日志。

禁止：

- 将原始文本写入 debug log；
- 用异常消息输出被脱敏文本；
- 通过反射读取未声明的业务对象；
- 录制其他 App 的 Window 或使用 AccessibilityService。

## 9. 队列、线程与背压

主线程只负责采样触发、轻量 signature 和事件入队。View 树深度复制、脱敏、JSON 编码和文件写入在单独的后台协程/Executor 中完成。

队列必须有界：

- 队列满时允许丢弃普通采样任务；
- Full Snapshot 和生命周期 event 不能无提示丢弃；
- 丢帧时记录内部计数，必要时在诊断元数据中报告；
- 同一时间只允许一个写入任务修改文件；
- 写入失败后停止继续追加，并向调用方返回明确错误。

Recorder 不得为了保留所有帧而无限增加内存。默认应优先保证 App 交互流畅和文件可关闭。

## 10. v1 Writer 校验

最终落盘前必须执行以下校验：

1. `format == android-session-replay`；
2. `version == 1`；
3. 必填 header 字段完整；
4. frames/events 时间戳有序；
5. Full Snapshot 节点 id 唯一；
6. 父子关系双向一致；
7. 无环且所有节点从 root 可达；
8. 资源引用存在；
9. 资源 `byteSize` 与 Base64 解码字节数一致；
10. 不超过 v1 默认资源和文件限制。

校验失败时不得生成看似成功的最终文件。应删除或保留带有明确临时后缀的文件，并返回结构化错误。

## 11. 测试计划

### 单元测试

- 生命周期状态转换；
- timestamp 归一化和排序；
- View 树到节点树的映射；
- 节点 id 稳定性；
- 密码/输入框脱敏；
- 有界队列丢帧策略；
- Writer 输出通过 v1 Validator；
- 写入失败和重复 stop。

### Android 集成测试

- TextView 主动变化但没有用户事件时能产生新 Snapshot；
- Button 点击和 RecyclerView 滚动产生事件；
- pause 期间不产生普通 frame；
- resume 后立即生成可恢复 Full Snapshot；
- Activity/Window 变化生成对应事件；
- stop 后可以读取最终文件且文件句柄已关闭。

### 跨项目验收

Android Recorder 生成文件后，将文件复制到 `SessionReplayPlayer` 的测试资源目录，由 Player 的 decoder、validator 和 timeline 测试读取。第 1 阶段先允许手工复制；跨项目 fixture 在第 2 点正式建立。

## 12. 实施顺序

建议按以下小步提交：

1. 定义 Recorder API、状态机和输出文件生命周期；
2. 实现单 Window 的静态 Full Snapshot；
3. 加入 `OnPreDraw` 和主动状态变化检测；
4. 加入 click/touch/scroll 事件；
5. 加入后台有界队列和原子文件写入；
6. 加入默认脱敏和 Writer 校验；
7. 在示例 App 中生成真实 `.replay`；
8. 用现有 Desktop Player 手工打开并记录验收结果。

完成以上步骤后，进入跨项目 fixture 和端到端自动回放。大文件/性能测试专项目前按项目决策暂缓，不作为当前阶段门槛；上传与远程播放继续保持在最后阶段。

## 9. 异常退出恢复与文件完整性

状态：**已验证（可靠性专项）**。

实现要点：

- `ReplayFileIntegrityChecker`：委托 `StreamingReplayIntegrityChecker`（严格 UTF-8 tokenizer 流式扫描 + 资源 Base64/`byteSize`/`sha256`）→ 文件级报告；`FullReplayIntegrityChecker` 保留整文件 decode 对照；
- `PendingReplayRecovery`：扫描 `*.replay.tmp`，结果分类为 `Recovered` / `Rejected` / `Ignored` / `Failed`；
- `AtomicReplayFileWriter`：写临时文件后复验，原子移动后再复验正式文件；
- `DefaultReplayRecorder.scheduleRecoverPending`：后台线程恢复，不阻塞录制启动主路径。

真机验证（2026-09-09）：TCL `ak30a5`，Android 9 / API 28，`ReplayPendingRecoveryInstrumentedTest` 3/3 通过。详见 [IMPLEMENTATION_RECOVERY_INTEGRITY.md](IMPLEMENTATION_RECOVERY_INTEGRITY.md)。

该专项属于 Recorder 文件可靠性，不等同于真实设备性能验收，也不恢复阶段 D 的性能专项门槛。

## 13. 文件大小、录制时长与磁盘空间限制

状态：**已实施**。JVM 与 API 28 真机（TCL `ak30a5`，`ReplayRecorderLimitsInstrumentedTest` 7/7）已通过；详见 [IMPLEMENTATION_RECORDING_LIMITS.md](IMPLEMENTATION_RECORDING_LIMITS.md) 验证记录。

已补齐最大时长自动停止、写入前文件字节预算、启动前/运行中/finalize 前磁盘检查、统一自动终止原因和 stop 竞态处理。详细设计与验收见 [IMPLEMENTATION_RECORDING_LIMITS.md](IMPLEMENTATION_RECORDING_LIMITS.md)。

该专项属于容量和存储可靠性，不等同于真实性能验收；增量持久化、加密、上传和配额清理不在本次范围内。
