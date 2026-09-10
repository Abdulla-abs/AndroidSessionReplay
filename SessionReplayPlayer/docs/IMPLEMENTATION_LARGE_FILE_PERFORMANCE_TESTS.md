# 大文件与性能测试实施文档

> 状态（2026-09-10）：**专项已关闭，结果保留作历史基线**。M2 + StreamingV1JsonWriter + 零拷贝 promote + 流式 integrity 已验收。ak30a5 5m 基线：End heap **+4.30 MiB**、Recording heap **+0.66 MiB**、finalize **14.225s**（30s 设备预算内）、recovery **3/3**。15 分钟 soak、多设备扩测按决策跳过；加密流式 P2 尚未排期。

## 当前状态（2026-09-10）

`0.1.2` 已发布。本页不再代表当前执行中的稳定性观察任务。

### 已完成

- Recorder 聚合计时、蓄水池采样和原子性能计数；
- short / 1 分钟 normal / 5 分钟 long 性能回归和 high-churn 背压测试代码；
- Player JVM 性能基准；
- synthetic 合法大文件、超限文件和损坏文件测试；
- Player 文件读取阶段的大小限制和快速失败；
- **M2**：`FileReplaySink` 分段落盘 + `StreamingV1JsonWriter` 流式组装 Format v1；
- staged JSON **零拷贝 promote**（写到 `tempFile` + 同目录 rename）与 **256 KiB segment hard cap**；
- staged 异常路径 / 原子 promote JVM 测试；`ReplayClock` + 快速 5 分钟数据量 JVM 测试（真机性能测仍用真实时钟）；
- `javaHeapRecordingDeltaBytes` + 1m/5m 自动化门禁（`< 20 MiB`）；
- TCL ak30a5 / API 28：M1 / M2 / streaming / 零拷贝 promote / **流式 integrity** 对比测量；
- finalize Host JVM 分阶段 profiling → **专项关闭**，结果仅作为历史基线。

### 暂缓 / 跳过

以下任务当前明确跳过，不作为本阶段已完成项：

- [x] 真机 1 分钟 Recorder 测试；
- [x] 真机 5 分钟 long 测试（含流式 integrity 复测）；
- [ ] 真机 15 分钟 soak 测试（稳定性观察期间默认不跑）；
- [ ] 真实 Recorder 生成 10–50 MiB 文件；
- [x] 一台低端设备上的主线程、内存和队列基线（首轮）；
- [x] 流式完整性校验（`StreamingReplayIntegrityChecker` + tokenizer；JVM 5 MiB 对照 + 损坏输入覆盖 + ak30a5 5m End heap 复测）；
- [x] finalize 分阶段 profiling → **专项关闭**。

仍暂缓原因：soak、10–50 MiB 真机容量和多设备覆盖未完成；加密路径内层仍完整 decode（独立 P2）。这些项目**不阻塞**当前冻结版本。

### 冻结决策与验收基线

| 指标 | 基线 | 结论 |
|---|---:|---|
| End heap Δ | **+4.30 MiB** | 达标（目标 `< +10 MiB`） |
| Recording heap Δ | **+0.66 MiB** | 达标（门禁 `< +20 MiB`） |
| finalizeMs | **14225** | 接受为 ak30a5 设备预算内结果（测试预算 30s；`< 10s` 仅 aspirational） |
| dropped / queuePeak | **0 / 2** | 达标 |
| recovery | **3/3** | `ReplayPendingRecoveryInstrumentedTest` 通过 |

**finalize 分阶段 profiling（Host JVM ~5 MiB，`FinalizePhaseTimingTest`）**

| 阶段 | 耗时 |
|---|---:|
| JSON 组装写出 | 141 ms |
| streaming integrity（temp） | 101 ms |
| rename | ~0 ms |
| streaming integrity（final） | 96 ms |
| promote-like 合计（双次 integrity） | 197 ms |
| full integrity 对照（单次） | 81 ms |

结论：promote 固定双次 integrity，rename 可忽略；Host 上写出/扫描均为百毫秒级。ak30a5 上 ~14s 主要来自低端闪存 I/O + 较慢 CPU 下的分段 JSON 组装与双次全文件扫描，**没有明确可单独下刀的高收益算法热点**。去掉第二次 integrity 会削弱原子落盘保证，不作为本版本改动。**关闭 finalize 优化专项**。

稳定性观察：只处理崩溃、数据损坏、恢复失败、OOM、ANR 或明显回归。加密完整 decode → 流式校验留作独立 P2。大文件 JVM 对照：默认 5 MiB；20/50 MiB 需 `-Dstreaming.integrity.large=true`。

报告：`build/performance-summaries/finalize-phase-timing-5mib.txt`、`medium-normal-5m-streaming-integrity-2026-09-10.json`。

### 真机结果（TCL ak30a5 / API 28）

#### M1 内存路径（历史基线）

| 场景 | queuePeak | dropped | finalizeMs | Java heap Δ（含 finalize） | Native Δ | replayBytes |
|---|---:|---:|---:|---:|---:|---:|
| medium-normal-1m | 2 / 32 | 0 | 3388 | +14.4 MiB | +3.2 MiB | ~1.08 MiB |
| medium-normal-5m | 2 / 32 | 0 | 12624 | +58.6 MiB | +3.8 MiB | ~5.33 MiB |

#### M2 分段录制 + 内存组装 finalize

| 场景 | queuePeak | dropped | finalizeMs | Recording heap Δ | End heap Δ（含 finalize） | Native Δ | replayBytes |
|---|---:|---:|---:|---:|---:|---:|---:|
| medium-normal-1m | 2 / 32 | 0 | 4572 | **+1.1 MiB** | +20.2 MiB | +3.2 MiB | ~1.08 MiB |
| medium-normal-5m | 2 / 32 | 0 | 18286 | **+3.5 MiB** | +47.1 MiB | +4.2 MiB | ~5.33 MiB |

#### M2 + StreamingV1JsonWriter

| 场景 | queuePeak | dropped | finalizeMs | Recording heap Δ | End heap Δ | Native Δ | replayBytes |
|---|---:|---:|---:|---:|---:|---:|---:|
| medium-normal-1m | 2 / 32 | 0 | **3840** | **+1.2 MiB** | +21.2 MiB | +3.2 MiB | ~1.08 MiB |
| medium-normal-5m（streaming 初轮） | 2 / 32 | 0 | ~14435 | ~+2.7 MiB | ~+24 MiB | — | ~5.33 MiB |

#### M2 + Streaming + 零拷贝 promote / 256 KiB hard cap

| 场景 | queuePeak | dropped | finalizeMs | Recording heap Δ | End heap Δ | Native Δ | replayBytes |
|---|---:|---:|---:|---:|---:|---:|---:|
| medium-normal-5m | **2** | **0** | **13963** | **+1.7 MiB** | **+24.2 MiB** | +4.0 MiB | **5.34 MiB** |

#### M2 + Streaming + 零拷贝 + 流式 integrity（冻结基线，2026-09-10）

| 场景 | queuePeak | dropped | finalizeMs | Recording heap Δ | End heap Δ | Native Δ | replayBytes |
|---|---:|---:|---:|---:|---:|---:|---:|
| medium-normal-5m | **2** | **0** | **14225** | **+0.66 MiB** | **+4.30 MiB** | +4.04 MiB | **5.34 MiB** |

验收对照（冻结基线）：

| 指标 | 目标 | 本轮 | 结论 |
|---|---:|---:|---|
| End heap Δ | `< +10 MiB` | **+4.30 MiB** | 达标 |
| finalizeMs | 设备预算 30s（`< 10s` aspirational） | **14.225s** | 接受为基线；专项关闭 |
| Recording heap Δ | `< +20 MiB` | **+0.66 MiB** | 达标 |
| dropped / queuePeak | 0 / 有界 | **0 / 2** | 达标 |
| replayBytes | ~5 MiB | **5.34 MiB** | 达标 |
| Replay integrity / recovery | 通过 | OK / 3/3 | 达标 |

原始 summary：`AndroidSessionReplay/build/performance-summaries/medium-normal-5m-streaming-integrity-2026-09-10.json`（设备路径 `cache/perf-long/summaries/performance-summary.json`）。

观察：

- 录制期 heap 门禁：`javaHeapRecordingDeltaBytes < 20 MiB`；本轮 5m recording Δ **+0.66 MiB**。
- 流式 integrity 使 End heap 从 **+24.2 MiB → +4.30 MiB**，确认原先峰值来自整文件 decode。
- finalize 分阶段 profiling 后无高收益单点优化；**关闭 finalize 优化专项**，不再作为当前开发周期任务。
- 队列峰值仍为 2，无丢帧；产出仍为合法 Format v1。

运行时长用例：

```powershell
# 1 分钟
adb shell am instrument -w -e class `
  fun.abbas.replay.performance.RecorderPerformanceInstrumentedTest#normal_medium_oneMinute_recordsSummaryAndValidReplay `
  fun.abbas.replay.test/androidx.test.runner.AndroidJUnitRunner

# 5 分钟
adb shell am instrument -w -e class `
  fun.abbas.replay.performance.RecorderPerformanceInstrumentedTest#long_medium_fiveMinutes_recordsSummaryAndValidReplay `
  fun.abbas.replay.test/androidx.test.runner.AndroidJUnitRunner
```

记录位置：

- 已完成的 JVM/合成数据测试：本项目测试代码和 `build/performance-summaries/`；
- 真机 summary：`cache/perf-short|perf-normal|perf-long|perf-backpressure/summaries/performance-summary.json`；
- 暂缓项：本节和项目任务状态记录。

## 1. 目标

验证 Android Recorder 和 KMP Player 在录制时长、节点数量、事件密度和文件大小增加后，仍然满足：

- 不明显阻塞 App 主线程；
- 内存使用保持有界；
- 队列背压行为可预测；
- `.replay` 文件可以完整生成并校验；
- Player 可以在可接受时间内解码、恢复和定位；
- 超限、损坏和资源过大的文件能够快速失败，而不是崩溃或无限等待。

本阶段只测试性能和容量，不扩展 Replay Format v1，也不引入上传、远程播放或生产级监控。

## 2. 测试对象与边界

### Android Recorder

覆盖：

- View 树采集；
- `OnPreDraw` 采样；
- Full Snapshot 生成；
- 事件入队；
- 有界队列和丢帧；
- 后台 buffer、编码和文件写入；
- stop finalize 和原子落盘。

不覆盖：

- Compose；
- PixelCopy、截图资源和复杂 Canvas；
- 多 Window；
- 上传耗时和网络性能。

### SessionReplayPlayer

覆盖：

- 文件读取；
- JSON decode 和 v1 validation；
- Full Snapshot timeline 建立；
- 任意时间点状态恢复；
- 大文件下的资源和内存行为。

不覆盖：

- Desktop UI 像素级渲染基准；
- 网络加载；
- 远程文件缓存。

## 3. 指标定义

### Recorder 指标

每轮测试至少记录：

| 指标 | 定义 |
|---|---|
| durationMs | 录制持续时间 |
| replayBytes | 最终 `.replay` 字节数 |
| frameCount | 写入 frame 数 |
| eventCount | 写入 event 数 |
| droppedSampleCount | 被背压丢弃的普通任务数 |
| fullSnapshotCount | Full Snapshot 数量 |
| captureTimeMs | View 树快照耗时，按 p50/p95/max 统计 |
| preDrawCostMs | `OnPreDraw` 中 Recorder 额外耗时 |
| queuePeak | 队列最大深度 |
| finalizeTimeMs | stop 到 callback 完成的时间 |
| javaHeapDeltaBytes | 录制前后 Java heap 差值 |
| nativeHeapDeltaBytes | 录制前后 native heap 差值 |
| anrOrJankCount | 测试期间 ANR 或明显卡顿次数 |

### Player 指标

每个 fixture 至少记录：

| 指标 | 定义 |
|---|---|
| fileBytes | fixture 文件大小 |
| readTimeMs | 读取文件耗时 |
| decodeTimeMs | JSON decode + validator 耗时 |
| timelineBuildTimeMs | Timeline 建立耗时 |
| firstResolveTimeMs | 第一次状态恢复耗时 |
| seekTimeMs | 中间点和末尾定位耗时 |
| peakHeapBytes | 测试进程峰值 heap |
| stateNodeCount | 最大状态节点数 |
| resourceBytes | 资源声明总大小 |
| failureTimeMs | 非法或超限文件失败耗时 |

所有耗时使用 monotonic clock。不要使用 wall clock 计算耗时。

## 4. 测试矩阵

### 4.1 Recorder 时长矩阵

第一阶段建议：

| 场景 | 时长 | 目的 |
|---|---:|---|
| short | 30 秒 | 快速回归 |
| normal | 1 分钟 | 常规基线 |
| long | 5 分钟 | 长时间稳定性 |
| soak | 15 分钟 | 内存和队列泄漏 |

所有场景使用相同页面和采样配置，便于比较增长趋势。

### 4.2 页面复杂度矩阵

| 页面 | 节点规模 | 动态行为 |
|---|---:|---|
| small | 约 50 节点 | 低频 TextView 变化 |
| medium | 约 300 节点 | TextView + RecyclerView 滚动 |
| large | 约 1000 节点 | 多区域变化、滚动和点击 |
| churn | 约 300 节点 | 高频文本和可见性变化 |

节点数量应由 fixture 或测试页面明确记录，不能只用“复杂页面”描述。

### 4.3 文件规模矩阵

建议形成至少以下文件档位：

```text
small:   < 1 MiB
medium:  1–10 MiB
large:   10–50 MiB
limit:   接近 maxFileBytes，但不超过限制
reject:  超过 maxFileBytes 或资源限制
```

如果当前 Recorder 还不能自然生成大于 10 MiB 的文件，可以使用更长时长、更复杂节点和更高变化频率生成；不得直接手工拼接一个看似真实的 replay 作为 Recorder 性能结果。

Player 的极限和损坏测试可以使用专门构造的 fixture，但必须标记为 `synthetic-invalid`，不能与真实 Recorder fixture 混淆。

## 5. Android Recorder 测试设计

### 5.1 测试页面

新增性能专用 Activity 或测试模式，提供：

- 可配置节点数量；
- 可配置文本变化频率；
- 可配置 RecyclerView 数据量；
- 可配置自动滚动频率；
- Start/Stop 控制；
- 测试结束后展示 recorder summary。

性能页面的动态数据必须可复现。每轮测试使用固定 seed，避免不同运行之间内容差异过大。

### 5.2 采样负载

至少测试三种负载：

```text
idle       页面基本不变化
normal     每 500–1000ms 一次状态变化
high-churn 每 50–100ms 一次状态变化并伴随滚动
```

每轮固定：

- `sampleIntervalMs`；
- `fullSnapshotIntervalMs`；
- `queueCapacity`；
- `maxFileBytes`；
- 页面节点数；
- 录制时长。

测试报告必须完整记录这些配置。

### 5.3 主线程测量

Recorder 不应只测总耗时。需要区分：

- View 树 signature 计算耗时；
- View 树 snapshot 耗时；
- task 入队耗时；
- writer/encode 耗时。

第一阶段可以通过 Recorder 内部的测试诊断接口收集计时，不要求正式诊断面板。计时接口不得改变正常采样逻辑或强制记录所有帧。

推荐输出聚合值而不是每帧日志：

- count；
- average；
- p50；
- p95；
- max。

禁止在高频采样路径逐帧输出 Logcat，避免测试本身改变性能结果。

### 5.4 背压测试

使用小队列和高频变化主动制造背压，验证：

- 普通任务会被丢弃；
- critical task 不会静默丢失；
- critical task 无法入队时录制会中止并返回明确错误；
- 队列不会超过容量；
- stop 仍能完成或在超时后明确失败；
- 内存不会随录制时间无限增长。

需要记录：

- `queueCapacity`；
- `queuePeak`；
- `droppedSampleCount`；
- 是否发生 `RejectedCritical`；
- 最终文件是否生成。

## 6. Player 测试设计

### 6.1 真实 fixture 性能测试

对每个正式 fixture 重复执行：

1. 读取文件；
2. decode + validate；
3. 建立 timeline；
4. resolve 起点；
5. resolve 中间点；
6. resolve 末尾；
7. 重复 seek 若干次；
8. 记录耗时和内存。

至少运行 5 次，报告中同时记录：

- min；
- median；
- p95；
- max。

第一次运行可能包含 JVM 类加载和缓存初始化，不能直接与热运行结果混为一谈。报告应区分 cold run 和 warm run。

### 6.2 合成大文件 fixture

为测试 Player 的容量边界，可以生成独立的 synthetic fixture：

- 多个 Full Snapshot；
- 大量节点；
- 大量 event；
- 接近资源总大小上限的资源；
- 资源数量接近缓存上限。

合成 fixture 必须：

- 通过合法格式校验，或明确标记为 invalid case；
- 固定 seed；
- 可重复生成；
- 不进入真实 Recorder fixture 目录；
- 在测试名称中标明规模和用途。

### 6.3 非法和超限测试

至少覆盖：

- JSON 文件超过 `maxFileBytes`；
- 单资源超过 32 MiB；
- 总资源超过 128 MiB；
- 节点数量过大；
- 节点树成环；
- 资源 Base64 与 `byteSize` 不一致；
- frame timestamp 乱序；
- event timestamp 乱序；
- Full Snapshot 缺少恢复点。

断言重点：

- 返回结构化错误；
- 不发生 OOM；
- 不无限耗时；
- 不产生部分成功状态；
- 错误分类稳定。

## 7. 基准线与暂定验收标准

以下是第一版工程基线，设备和 JVM 环境稳定后可再调整。所有基线必须注明设备、API、Android 版本、JVM、Gradle 和 commit。

### Android 基线

- `OnPreDraw` Recorder 额外耗时 p95 ≤ 4ms；
- 单次 snapshot 耗时 p95 ≤ 8ms；
- 普通负载下无 ANR；
- normal 负载下 `droppedSampleCount == 0`；
- high-churn 负载允许丢普通帧，但不允许静默丢 critical event；
- 5 分钟录制后 Java heap 增长应在测试基线的可接受范围内，且无持续线性增长；
- stop finalize 在 10 秒内完成，或返回明确失败；
- 最终文件通过 Recorder Validator 和 Player decoder。

### Player 基线

- 10 MiB 以内 fixture decode + timeline 在 2 秒内完成；
- 50 MiB 以内 fixture 不应 OOM；
- 普通 checkpoint resolve p95 ≤ 200ms；
- 非法文件在 5 秒内返回结构化错误；
- 重复 seek 不应导致状态或资源缓存无限增长。

这些数字是初始门槛，不代表所有设备的最终产品承诺。低端设备应单独记录，不与开发机基线混合。

## 8. 结果记录格式

每轮测试输出一份只包含元数据和聚合结果的 `performance-summary.json`：

```json
{
  "suite": "recorder-performance",
  "scenario": "medium-high-churn-5m",
  "runId": "...",
  "device": {
    "model": "...",
    "apiLevel": 36,
    "fingerprint": "..."
  },
  "config": {
    "sampleIntervalMs": 100,
    "fullSnapshotIntervalMs": 1000,
    "queueCapacity": 32,
    "durationMs": 300000,
    "nodeCount": 300
  },
  "result": {
    "replayBytes": 0,
    "frameCount": 0,
    "eventCount": 0,
    "droppedSampleCount": 0,
    "captureP95Ms": 0.0,
    "preDrawP95Ms": 0.0,
    "finalizeTimeMs": 0,
    "javaHeapDeltaBytes": 0
  },
  "status": "pass"
}
```

summary 不得包含用户输入、密码、完整 replay 内容或设备上的绝对隐私路径。

## 9. 测试运行顺序

建议按以下顺序实施：

1. 为 Recorder 增加性能计时和 summary 数据结构；
2. 建立 small/medium 页面和固定 seed；
3. 完成 30 秒 short 回归；
4. 完成 1 分钟 normal 基线；
5. 完成高频背压测试；
6. 完成 5 分钟 long 和 15 分钟 soak；
7. 为 Player 建立真实 fixture 的 decode/timeline 基准；
8. 建立 synthetic large/invalid fixture 生成器；
9. 加入 10 MiB、50 MiB 和超限测试；
10. 汇总结果并确定设备分层基线。

## 10. 失败处理与诊断

失败时必须保留：

- 测试配置；
-设备信息；
- Recorder/Player 版本；
- summary；
- fixture 名称或 synthetic seed；
- 错误分类和耗时。

失败时不得默认保留包含真实敏感数据的完整 replay。privacy 测试和性能测试都应使用合成数据或明确的测试数据。

出现以下情况时应停止扩大测试规模并先修复：

- 主线程 p95 超过基线两倍；
- 队列容量失控；
- 5 分钟录制内存持续线性增长；
- finalize 超时；
- Player decode OOM；
- 非法文件导致崩溃或长时间无响应。

如果 finalize 分阶段 profiling 后没有明确的高收益优化点，则接受当前约 14s 的 finalize 结果（在 ak30a5 的 30s 设备预算内），关闭后续 finalize 优化，转入稳定性观察。

**已执行（2026-09-10）**：Host JVM ~5 MiB 分阶段 timing 完成；结论为设备 I/O/CPU 主导、无单独高收益算法改动 → **专项已关闭**。

## 11. 完成定义

本阶段完成需要满足：

- Recorder 完成 short、normal、long 三档测试；
- 至少有一轮 high-churn 背压测试；
- 至少有一轮 15 分钟 soak 或明确记录设备限制；
- Player 完成真实 fixture 和 synthetic fixture 两类测试；
- 覆盖合法大文件、超限文件和损坏文件；
- 每轮测试产出可比较的 summary；
- 明确 Android 设备和 JVM 的性能基线；
- 所有失败均可按错误分类定位；
- 不因性能测试引入上传、远程播放或诊断面板的生产功能。

完成后再进入诊断面板阶段，将本阶段确定的指标转化为可视化诊断信息。
