# Format Compatibility Policy

## VSC3

VSC3 修订版 1 的明文 `ASRVSC3\x01` 和加密 `VSC3ENC1` 字节布局于 2026-11-12 冻结。修订版 2 使用 `ASRVSC3\x02` 和 `VSC3ENC2`，支持引用同一会话已提交的旧图片。桌面播放器可读取两个修订版和早期明文预览版。`replay-import` 可将历史 JSON、ASRP 和旧加密文件转换为 VSC3。 [VSC3 字节协议](../../docs/visual-scene-v3-protocol.md)

## Current versions

冻结的 **JSON** 格式标识：

```text
format = android-session-replay
```

| version | 状态 | 权威文档 | Writer |
|---|---|---|---|
| `1` | Frozen | [REPLAY_FORMAT_V1.md](REPLAY_FORMAT_V1.md) | API 19 legacy；Player **只读** |
| `2` | Draft（多窗口） | [REPLAY_FORMAT_V2.md](REPLAY_FORMAT_V2.md) | modern Recorder（API 24+）默认写出 |

并行的二进制容器（M3，**不替代** JSON Format）使用独立标识，见 [IMPLEMENTATION_BINARY_PROTOBUF.md](IMPLEMENTATION_BINARY_PROTOBUF.md)：

```text
format = android-session-replay-pb
version = 1
file   = *.replay.pb
```

`.replay.enc` 加密封装单独版本化：Reader 兼容 ASRENC01 单块 GCM 与 ASRENC02 分块 AEAD；新 Recorder 默认写 ASRENC02。内层明文可为 JSON Format v1/v2 或 ASRP Protobuf v1（envelope header `payload.format` / `contentType`；旧文件无 `payload` 时按 JSON）。envelope 版本不改变内层 Replay Format 字段语义；**内层 JSON `version` 才是 Format 主版本**。

## Reader policy

Player：

- 严格检查 `format`；接受 `version ∈ {1, 2}`，拒绝其它主版本。
- v1：不得出现 `scene` / `windowDiff`（拒绝，而非忽略）。
- v2：校验 `scene` / `windowDiff`（windowId、目标窗口存在性、操作 resource 引用、恢复点顺序）。
- 忽略未知可选字段。
- 对未知 Diff 操作延迟到 apply 阶段处理，以便当前 segment 可恢复。
- 不允许把未知字段推断为已有字段。
- 认识保留类型 `blocked`：渲染为中性占位矩形，Inspector 仅显示 “Blocked content”、节点 ID 与几何信息，不展示隐藏文本或子树细节。
- 不认识 `blocked` 的旧 Player 仍可把该节点当普通未知 `type` 绘制（开放式 type），因此格式保持可降级读取。

## Writer policy

Recorder：

- **legacy**：只能输出 v1 已定义的字段和操作；`version = 1`。
- **modern**：输出 `version = 2`；可包含 `scene` / `windowDiff`。
- 不得输出超过默认资源限制的文件。
- 输出前必须保证 frames/events 时间戳有序。
- 输出前必须保证节点树通过双向关系、环和可达性校验。
- `type = blocked` 必须满足普通 Node 结构校验，且不得携带文本、资源引用或子节点。

## Versioning

以下变更必须升级主版本：

- 改变字段含义
- 删除必填字段
- 改变时间戳单位
- 改变 Diff 应用语义
- 改变 Full Snapshot 恢复语义
- 改变资源字节完整性规则
- 引入改变恢复/多窗口语义的帧类型（如 `scene` / `windowDiff`）

以下变更可以保持当前主版本：

- 新增可选元数据字段
- 新增可忽略的 Event 类型
- 新增 Player 可以安全跳过的诊断字段

## Test fixtures

每次格式变更都必须更新：

- 最小 Full Snapshot fixture（`fixtures/v1/`）
- Diff fixture（`fixtures/v1/full-then-diff`）
- Diff recovery fixture（`fixtures/v1/diff-recovery`、`diff-then-late-full`）
- Screenshot/resource fixture（`fixtures/v1/screenshot-only`）
- 多窗口 fixture（`fixtures/v2/`：最小 scene、scene+windowDiff、非法 windowDiff）
- 非法文件测试（`IllegalReplayFixtureTest`）
- 兼容性测试（`:shared:jvmTest`）
- 加密跨项目 fixture：`fixtures/encryption/v1/`（ASRENC01）与 `fixtures/encryption/v2/`（Android Writer 的 ASRENC02 JSON / Protobuf 内层）

当前正式包位置：

```text
SessionReplayPlayer/shared/src/commonTest/resources/fixtures/v1/<scenario>/
SessionReplayPlayer/shared/src/commonTest/resources/fixtures/v2/<scenario>/
```

说明：在 Android Recorder 尚未输出 Diff/Screenshot 前，Diff / Recovery / Screenshot-only
包允许使用 Player 合成（`producer.project = SessionReplayPlayer`）并纳入同一 runner。
设备生成的 Full-only 包仍通过 promote 流水线提交。

## ImageView capture

Modern Recorder image capture uses the existing image resource and node reference fields in JSON v2 and Protobuf. The capture flag defaults to off.
