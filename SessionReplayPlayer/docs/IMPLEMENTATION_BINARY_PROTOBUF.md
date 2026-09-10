# M3：分块 Protobuf 二进制格式（`.replay.pb`）

## 1. 文档目的

定义 **P2 / M3** 的实施方案：**新增**二进制持久化格式，**不替换、不修改**已冻结的 Replay Format v1 JSON。

权威 JSON 契约仍见 [REPLAY_FORMAT_V1.md](REPLAY_FORMAT_V1.md) 与 [FORMAT_COMPATIBILITY.md](FORMAT_COMPATIBILITY.md)。本文件只描述并行的 Protobuf 容器与编解码路径。

相关背景：[IMPLEMENTATION_RECORDER_SDK.md](IMPLEMENTATION_RECORDER_SDK.md)（M3 摘要）、[IMPLEMENTATION_ROADMAP.md](IMPLEMENTATION_ROADMAP.md)、[IMPLEMENTATION_PORTABLE_REPLAY_ENCRYPTION.md](IMPLEMENTATION_PORTABLE_REPLAY_ENCRYPTION.md)。

## 2. 目标与非目标

### 目标

新增：

```text
.replay.pb
```

保留：

```text
.replay       // 现有 JSON Format v1
.replay.enc   // ASRENC01；内层可为 JSON 或 Protobuf（由 envelope header `payload` / `contentType` 声明）
```

兼容原则：

- 现有 JSON Player / Decoder / fixture 行为不变；
- Player 内部统一模型仍是 `ReplayDocument`（及现有 `ReplayFrame` / `ReplayEvent` / `ReplayResource`）；
- Protobuf **只**负责文件传输与持久化，不改变 Diff 应用、时间轴、节点渲染；
- Android Recorder 与 Desktop Player **共用同一份** `.proto` 源文件；
- **不修改** Format v1 字段语义；
- Protobuf 使用独立格式标识与版本号，例如：

```text
format  = "android-session-replay-pb"
version = 1
```

容器固定常量：

```text
magic              = ASRP   // 4 ASCII bytes
container_version  = 1
protocol_version   = 1
```

### 非目标（M3 第一阶段不做）

- 不把默认录制输出切到 Protobuf（默认必须仍为 `JSON_V1`，避免 `0.1.2` 升级破坏）；
- 不一次性引入 Zstandard、资源字典、加密与压缩的组合；
- 不重写 Recorder 状态机；只替换 / 增补 Sink；
- 不动 `session-replay-*-legacy` / `session-replay-legacy-smoke`。

> 说明：加密信封内层已支持 Protobuf（`payload.format=protobuf`）；旧 ASRENC01 文件无 `payload` 字段时仍按 JSON 解密。

### 第一阶段验收标准

> Protobuf 文件能够被 Android 写出、Desktop Player 打开，且与同源 JSON 播放结果**语义一致**。

通过后再做：资源去重、Chunk 压缩、随机定位优化。

## 3. 模块设计

共享协议模块（**纯 JVM**，非 Android library）：

```text
:session-replay-protocol
```

职责（仅协议层，不含 Android API）：

- `.proto` 文件（唯一源）；
- Protobuf 生成类（`protobuf-kotlin-lite`）；
- `ProtocolConstants` / `ProtoChunkReader` / `ProtoChunkWriter` / framing；
- 协议 / 容器版本与 CRC / SHA 校验。

`ReplayDocument` ↔ Proto 映射、`ProtoReplaySink` 仍在 `:session-replay-file`（Android）。Player 侧解码器把 ASRP 解成 Player 自己的 `ReplayDocument`（见 §3.2）。

依赖方向：

```text
session-replay-file  ──> :session-replay-protocol   （Android 工程）
SessionReplayPlayer :shared/jvmMain ──> 同一 :session-replay-protocol（projectDir）
```

**禁止**把 Protobuf 生成代码放进 `session-replay-core`，避免采集层依赖文件格式。
**禁止**在 Player 内再维护一份 `.proto`，避免跨端字段编号漂移。

### 3.1 跨工程共享（当前仓库约束）

本仓库是两个独立 Gradle 工程：

| 工程 | 角色 |
|------|------|
| `AndroidSessionReplay/` | Recorder SDK（多数为 Android library；protocol 为纯 JVM） |
| `SessionReplayPlayer/` | KMP Player（`:shared` jvm/android） |

`:session-replay-protocol` 已从 Android library 改为 **`kotlin.jvm` + `java-library`**，可被两边直接依赖：

1. **源真相**：`AndroidSessionReplay/session-replay-protocol/`（单一目录）；
2. **Android**：`api(project(":session-replay-protocol"))`（经 `:session-replay-file`）；
3. **Player**：`settings.gradle.kts` 用 `projectDir` 指向同一目录；`:shared` 的 **`jvmMain`** `api(project(":session-replay-protocol"))`；
4. **不要**在 `commonMain` 引用生成类——Protobuf JVM decoder 只能放在 `jvmMain`（或经 expect/actual 暴露）。

后续若发布 Maven 坐标，Player 可改为依赖 `io.github.abdulla-abs:session-replay-protocol`，仍保持单源。

### 3.2 Player 第五步前置（勿跳过）

在实现 `ProtoReplayDecoder` / UI 接入之前，必须先具备 §3.1 的依赖路径。推荐顺序：

1. 抽取跨端 protocol artifact（已完成：纯 JVM `:session-replay-protocol`）；
2. Player `shared/jvmMain` 依赖该 artifact（已接线）；
3. 实现 `jvmMain/.../replay/decoder/ProtoReplayDecoder.kt`（已完成）；
4. `ReplayContainerDetector` 识别 `ASRP`（已完成）；
5. JSON / Protobuf 语义等价测试（已完成）；
6. Desktop 文件选择器与 UI（已完成：`.replay.pb` + `DocumentSelected`）。

`ReplayDecoder` 若在 `commonMain`，不要把 Protobuf 解码塞进 common；在 JVM 文件源层解码后，把 `ReplayDocument` 交给 commonMain。
## 4. 文件布局

推荐长度前缀分块：

```text
Magic
ContainerHeader
Chunk
Chunk
Chunk
FooterIndex
```

逻辑布局：

```text
+---------+----------------+------------------+
| magic   | headerLength   | header protobuf  |
+---------+----------------+------------------+
| length  | ReplayChunk protobuf bytes        |  // 内容 Chunk，可重复
+---------+-----------------------------------+
| length  | ReplayChunk(type=FOOTER)          |  // finalize；payload = ReplayFooter
+---------+-----------------------------------+
```

说明：

- 线上单位是 **length-prefixed `ReplayChunk`**（`int32` 大端长度 + protobuf），Header 单独 length-prefixed。
- Footer 也封装为 `ChunkType.FOOTER` 的 `ReplayChunk`，避免与内容 Chunk 在“最后一个 length-prefixed 消息”上歧义。
- 录制过程中 **只追加内容 Chunk**；`FOOTER` 仅在 `finish()` 时写一次。
- 截断的最后半截 Chunk 在读取时丢弃（崩溃恢复）。

每个逻辑 Chunk 必须包含：

- `type`
- `sequence`
- `first_timestamp_ms`
- `last_timestamp_ms`
- `payload`（可选 gzip，见 §10）
- `crc32`（覆盖 **落盘后的 payload 字节**，压缩后若启用压缩）
- 外层 `payload_length` = length-prefix 中的 message 长度（读取时用于边界与 OOM 防护）

## 5. `.proto` 初版

路径：

```text
AndroidSessionReplay/session-replay-protocol/src/main/proto/replay.proto
```

```proto
syntax = "proto3";

package fun.abbas.replay.protocol.v1;

option java_package = "fun.abbas.replay.protocol.v1";
option java_multiple_files = true;

message ReplayContainerHeader {
  string format = 1;                 // "android-session-replay-pb"
  uint32 version = 2;                // 1
  uint64 created_at_ms = 3;
  uint32 screen_width_px = 4;
  uint32 screen_height_px = 5;
  float density = 6;
  string orientation = 7;
  string recorder_version = 8;
  string run_id = 9;
}

enum ChunkType {
  CHUNK_TYPE_UNSPECIFIED = 0;
  FULL_SNAPSHOT = 1;
  DIFF_FRAME = 2;
  EVENT = 3;
  RESOURCE = 4;
  METADATA = 5;
}

message ReplayChunk {
  ChunkType type = 1;
  uint64 sequence = 2;
  uint64 first_timestamp_ms = 3;
  uint64 last_timestamp_ms = 4;
  bytes payload = 5;
  uint32 crc32 = 6;
}

message ReplayFooter {
  uint64 chunk_count = 1;
  uint64 duration_ms = 2;
  uint64 full_snapshot_count = 3;
  repeated ChunkIndexEntry index = 4;
  bytes sha256 = 5;
}

message ChunkIndexEntry {
  uint64 sequence = 1;
  ChunkType type = 2;
  uint64 timestamp_ms = 3;
  uint64 file_offset = 4;
  uint64 encoded_length = 5;
}
```

节点与事件不要一开始做成巨型扁平 message。先按现有 `ReplayDocument` / writer model **逐字段映射**，保证语义一致：

```proto
message ReplayFrame {
  oneof kind {
    FullFrame full = 1;
    DiffFrame diff = 2;
  }
  uint64 timestamp_ms = 3;
  string screen_id = 4;
}

message FullFrame {
  repeated ReplayNode nodes = 1;
}

message ReplayNode {
  uint64 id = 1;
  uint64 parent_id = 2;
  string type = 3;
  float left = 4;
  float top = 5;
  float right = 6;
  float bottom = 7;
  string visibility = 8;
  float alpha = 9;
  string text = 10;
  string content_description = 11;
  repeated uint64 children = 12;
  map<string, string> attributes = 13;
}

message DiffFrame {
  repeated NodeUpdate updates = 1;
  repeated uint64 removed_node_ids = 2;
}

message NodeUpdate {
  uint64 node_id = 1;
  ReplayNode node = 2;
}
```

Event / Resource / Screenshot 等字段在映射层阶段对照现有 Kotlin model 与 `REPLAY_FORMAT_V1.md` 补全；未知/可选字段遵循 protobuf 向前兼容（旧 Reader 忽略新 field）。

> 实现 Diff 时优先映射现有 Format v1 op 模型（`add` / `remove` / `update` / `setChildren` / `setRootIds` + `NodeChanges`），而不是整节点替换式 `NodeUpdate`。Schema 已按此落地；语义等价测试为准。

## 6. Gradle 配置（Android 侧草案）

根目录 `AndroidSessionReplay/gradle/libs.versions.toml` 增加：

```toml
[versions]
protobuf = "4.29.3"
protobufPlugin = "0.10.0"   # 0.9.x 与 AGP 9 new DSL 不兼容

[plugins]
protobuf = { id = "com.google.protobuf", version.ref = "protobufPlugin" }

[libraries]
protobuf-kotlin-lite = { module = "com.google.protobuf:protobuf-kotlin-lite", version.ref = "protobuf" }
```

根 `build.gradle.kts`：

```kotlin
plugins {
    alias(libs.plugins.protobuf) apply false
}
```

`settings.gradle.kts`：

```kotlin
include(":session-replay-protocol")
```

模块 `session-replay-protocol/build.gradle.kts`（纯 JVM；版本可硬编码以便双工程 `projectDir` 共用）：

```kotlin
plugins {
    id("org.jetbrains.kotlin.jvm")
    id("java-library")
    id("com.google.protobuf")
}

dependencies {
    api("com.google.protobuf:protobuf-kotlin-lite:4.29.3")
}

protobuf {
    protoc {
        artifact = "com.google.protobuf:protoc:4.29.3"
    }

    generateProtoTasks {
        all().configureEach {
            builtins {
                // "java" is registered by the plugin; configure lite + add kotlin.
                getByName("java") {
                    option("lite")
                }
                register("kotlin") {
                    option("lite")
                }
            }
        }
    }
}
```

Player 通过 `settings.gradle.kts` 的 `projectDir` 引用同一模块目录（勿再生成第二份 `.proto`）。模块内用 `build-${rootProject.name}` 隔离双工程输出。

## 7. 稳定编解码 API

业务代码 **不要** 直接调用生成的 `ReplayChunk.parseFrom()`。在 protocol / file 层提供稳定内部接口：

```kotlin
interface BinaryReplayWriter : Closeable {
    fun writeHeader(header: ReplayHeaderModel)
    fun appendFrame(frame: ReplayFrameModel)
    fun appendEvent(event: ReplayEventModel)
    fun appendResource(resource: ReplayResourceModel)
    fun finish()
}

interface BinaryReplayReader : Closeable {
    fun readHeader(): ReplayHeaderModel
    fun readChunks(): Sequence<ReplayChunkModel>
    fun readFooter(): ReplayFooterModel?
}
```

映射层示例（示意）：

```kotlin
internal fun ReplayFrameModel.toProto(): ReplayFrame {
    return ReplayFrame.newBuilder()
        .setTimestampMs(timestampMs)
        .setScreenId(screenId)
        .setFull(
            FullFrame.newBuilder()
                .addAllNodes(nodes.map { it.toProto() })
        )
        .build()
}
```

模型类型优先复用现有 `fun.abbas.replay.recorder.writer.model.*`（Recorder）与 Player `replay.model.*`；映射层负责两边与 Proto 的桥接，避免第三套「业务模型」。

## 8. Chunk 写入 / 读取

关键：**长度前缀 + CRC + 原子 finalize**。

错误示范：对同一 `OutputStream` 反复 `use { }`（会提前关闭流）。

正确示意：

```kotlin
class ProtoChunkWriter(
    private val data: DataOutputStream,
) : Closeable {

    fun write(chunk: ReplayChunk) {
        val bytes = chunk.toByteArray()
        data.writeInt(bytes.size)
        data.write(bytes)
    }

    override fun close() {
        data.flush()
    }
}
```

构造 `ReplayChunk` 时：

```kotlin
val crc = CRC32().apply { update(payload) }.value.toInt()
// sequence 单调递增；first/last timestamp 来自 payload 语义
```

读取时必须限制单 Chunk 大小，防止损坏文件导致 OOM：

```kotlin
fun readChunk(input: DataInputStream, maxChunkBytes: Int): ReplayChunk? {
    val length = try {
        input.readInt()
    } catch (_: EOFException) {
        return null
    }

    require(length in 1..maxChunkBytes)

    val bytes = ByteArray(length)
    input.readFully(bytes)
    return ReplayChunk.parseFrom(bytes)
}
```

损坏 CRC、非法 length、未知 `ChunkType`：拒绝或安全跳过策略在测试中固定（见 §12）。

## 9. FileReplaySink / ProtoReplaySink

当前仓库已有：

```kotlin
interface ReplaySink {
    fun open(header: ReplayHeader)
    fun append(message: ReplayMessage): BudgetAppendResult
    fun flush()
    fun close(reason: RecordingStopReason): SinkResult
}
```

以及 `FileReplaySink` → 分段 JSON / `StreamingV1JsonWriter`。

M3 **不重写** Recorder 状态机，只增补 Sink：

```text
FileReplaySink  → JSON Format v1（默认）
ProtoReplaySink → ProtoChunkWriter → .replay.pb
```

配置扩展（默认必须为 JSON）：

```kotlin
enum class ReplayEncoding {
    JSON_V1,
    PROTOBUF_V1,
}

// SessionReplayConfig / ReplayRecorderConfig
val encoding: ReplayEncoding = ReplayEncoding.JSON_V1
```

`SinkResult` 对 Protobuf 路径可扩展为 staged `.replay.pb.tmp` + 原子 promote（对齐现有 recovery / integrity 语义），但 **不得**改变 JSON 路径的成功文件形态。

## 10. 压缩策略

建议顺序：

1. 未压缩 Protobuf（完成 §2 第一阶段验收）；
2. 测量文件大小；
3. 单 Chunk payload gzip；
4. 再评估 Zstandard。

初版启用压缩时：

```text
Chunk payload → gzip → CRC(压缩后字节)
```

CRC **必须**覆盖压缩后的 payload，而不是解压后的明文。

## 11. Player 读取流程

播放器入口统一检测格式：

```kotlin
fun openReplay(file: File): ReplayDocument {
    return when (detectFormat(file)) {
        ReplayFormat.JSON_V1 -> JsonReplayDecoder.decode(file)
        ReplayFormat.PROTOBUF_V1 -> ProtoReplayDecoder.decode(file)
        ReplayFormat.ENCRYPTED -> EncryptedReplayDecoder.decode(file) // 内层暂仍 JSON
    }
}
```

检测启发式：

- `.replay.enc` / ASRENC magic → 加密；
- `ASRP` magic → Protobuf v1；
- 否则按现有 JSON Format v1。

UI 层不感知 JSON / Protobuf。两种路径都落到：

```text
ReplayDocument / ReplayFrame / ReplayEvent / ReplayResource
```

### Index 与随机定位（Footer 就绪后）

1. 二分查找最近的 Full Snapshot；
2. 从该 Snapshot 起顺序读后续 Chunk；
3. 应用 Diff 直到目标时间；
4. 缓存最近一次解析结果。

第一阶段可先顺序解码整文件为 `ReplayDocument`，Footer index 用于后续优化与测试。

## 12. 迁移策略

必须提供经 `ReplayDocument` 的双向迁移（禁止 JSON AST ↔ Protobuf 字段直拷）：

```text
JSON v1 → decode+validate → ReplayDocument → Protobuf v1
Protobuf v1 → decode+validate → ReplayDocument → JSON v1
```

示意：

```kotlin
fun convertJsonToProto(input: File, output: File) {
    val document = JsonReplayDecoder.decodeAndValidate(input)

    ProtoReplayWriter(output).use { writer ->
        writer.writeHeader(document.header)
        document.frames.forEach { writer.appendFrame(it) }
        document.events.forEach { writer.appendEvent(it) }
        document.resources.forEach { writer.appendResource(it) }
        writer.finish()
    }
}
```

## 13. 测试门槛

至少覆盖：

```text
ProtoSchemaCompatibilityTest
ProtoRoundTripTest
ProtoJsonSemanticEquivalenceTest
ProtoChunkCrcTest
ProtoTruncatedChunkTest
ProtoOversizedChunkTest
ProtoFooterIndexTest
ProtoRandomAccessTest
ProtoCrashRecoveryTest
ProtoAtomicPromoteTest
ProtoResourceDeduplicationTest      // 第二阶段
ProtoCompressionRatioTest           // 第二阶段
```

核心断言：

```kotlin
assertEquals(
    jsonDocument.normalized(),
    protoDocument.normalized(),
)
```

还必须验证：

- 字段新增时旧 Reader 不崩；
- 未知 enum / field 可跳过或安全失败（策略写死在测试里）；
- 中途截断只丢失最后不完整 Chunk；
- 损坏 CRC 被拒绝；
- 超大 length 前缀不会无限分配内存；
- JSON 与 Protobuf 播放结果一致；
- 旧 Player 仍能打开 JSON；
- `session-replay-legacy-*` 不受影响；
- `.replay.enc` 行为不变。

回归命令（落地后并入 CI 门槛）：

- Android：`:session-replay-protocol:test` / `:session-replay-file` 相关单测；
- Player：`:shared:jvmTest`；
- 既有 JSON / 加密 fixture 不得回归。

## 14. 实施顺序（建议小提交）

1. `M3: add session-replay-protocol module and schema`
2. `M3: add ReplayDocument protobuf mappings`
3. `M3: add framed chunk writer and reader`
4. `M3: add ProtoReplaySink with JSON default preserved`
5. `M3: make session-replay-protocol a pure JVM artifact shared by Player` ← **Player decoder 前置**
6. `M3: add Player protobuf decoder and footer index`（依赖步骤 5；见 §3.2）
7. `M3: add migration, corruption, recovery and size tests`

第二阶段（验收通过后）：Chunk gzip、资源 SHA 去重、随机定位优化、可选将 `.replay.enc` 内层改为 pb（独立专项）。

## 15. 与当前代码的对齐要点

| 现状 | M3 做法 |
|------|---------|
| `FileReplaySink` + `StreamingV1JsonWriter` | 保留为默认 `JSON_V1` |
| `ReplaySink` / `ReplayMessage` | `ProtoReplaySink` 实现同一接口 |
| `SessionReplayConfig` 无 encoding | 新增 `encoding`，默认 `JSON_V1` |
| Player `JsonReplayDecoder` | 旁路增加 `ProtoReplayDecoder` + `detectFormat` |
| ASRENC01 `.replay.enc` | 内层可为 JSON 或 Protobuf；缺省 `payload` 时兼容旧 JSON |
| Format v1 Frozen | 不改字段语义；pb 独立 `format`/`version` |
| Legacy modules | 不改、不依赖 protocol |

## 16. 状态

- **状态**：实施中（Player decoder 已接入）。
- **已落地（提交 1–4）**：protocol schema、Document↔Proto 映射、framed chunk IO、`ProtoReplaySink`（默认仍 `JSON_V1`）。
- **完整性补强（审查 P1）**：container SHA-256；Footer CRC 统一校验；decode 走 `ReplayWriterValidator`。
- **已落地（提交 5 前置）**：`:session-replay-protocol` 改为纯 JVM；Player `settings` `projectDir` 共用同一目录；`:shared` `jvmMain` 已依赖 protocol。
- **已落地（§3.2 步骤 3–6）**：
  - `ProtoReplayDecoder` / `ProtoReplayMapper`（`shared/jvmMain`）；
  - `ReplayContainerDetector` 识别 `ASRP` → `PlaintextProtobuf`，并提供 `decodeDocument`；
  - Desktop 文件选择器支持 `.replay.pb`，UI 经 `PlayerAction.DocumentSelected` 加载；
  - JSON/Protobuf 语义等价测试 + Android `ProtoFramedDocumentCodec` 跨工程 fixture（`android-codec-sample.replay.pb`）。
- **已落地（提交 7）**：corruption / recovery / size 边界测试：
  - protocol：`ProtoChunkIoTest`（magic / header / length / Chunk CRC / Footer CRC / SHA-256 / truncate / oversized）；
  - Android file：`ProtoPendingRecoveryTest` / `ProtoAtomicPromoteTest` / `ProtoReplayIntegrityCheckerTest`（`.replay.pb.tmp`、缺 Footer、不覆盖有效 final、幂等恢复）；
  - Player：`ProtoCorruptionAndSizeTest`（损坏映射、文件/流/Chunk 超限、Android→Desktop 跨端回归）。
- **SDK 默认输出**：仍为 `.replay` JSON v1，避免外部接入者升级后改变默认文件形态；Demo 应用可显式将默认配置设为 `PROTOBUF_V1`，其加密录制仍生成 `.replay.enc`，由 envelope payload 元数据声明内层格式。
- **已落地（M3 第二阶段）**：
  - JSON/Protobuf size baseline：`ReplaySizeBenchmarkTest` → `build/performance-summaries/replay-size-baseline.json`；
  - 可选 gzip Chunk payload（`Compression` / `uncompressed_size`；CRC 覆盖压缩后字节；启用压缩时 `protocol_version=2`）；
  - 资源 SHA-256 文件级去重（Full + Alias 元数据块，Reader 按 hash 回填；`data=null` 且 `byteSize=0` 仍合法）；
  - Footer 尾部 `ASRF` trailer + `ProtoRandomAccessReader.seekTo`；
  - 随机定位完整性：首次 `readFooterIndex`/`seekTo` 校验 container SHA-256，并核对 index↔Chunk（offset / encodedLength / sequence / type / timestamp）；
  - 测试：`ChunkPayloadCodecTest` / `ProtoResourceDeduplicationTest` / `ProtoRandomAccessReaderTest`。
- **状态**：M3 第二阶段完成（gzip / 去重 / 随机定位含完整性校验）。
