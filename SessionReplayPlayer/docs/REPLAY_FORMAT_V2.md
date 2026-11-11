# Replay Format v2

状态：**Draft（多窗口语义冻结中）**  
格式标识：`android-session-replay`  
版本：`2`

本文档定义相对 [REPLAY_FORMAT_V1.md](REPLAY_FORMAT_V1.md) 的主版本增量。  
v1 仍可被 Player **只读**；新的 modern Recorder（含 scene / windowDiff）必须写 `version = 2`。

## 1. 为何升主版本

以下变更改变了快照恢复与 Diff 解释方式，按 [FORMAT_COMPATIBILITY.md](FORMAT_COMPATIBILITY.md) 必须升主版本：

- 引入整场景恢复点 `type = "scene"`（多窗口同时可见）
- 引入窗口作用域 Diff `type = "windowDiff"`（只作用于目标 `windowId`）
- 播放器时间线按「最近 scene/full → 再叠 windowDiff/diff」恢复，而非单一全局树

v2 **超集**兼容 v1 的 `full` / `diff` / `screenshot` 字段语义；新增帧类型仅在 `version = 2` 下合法。

## 2. 顶层结构

```json
{
  "format": "android-session-replay",
  "version": 2,
  "header": {},
  "frames": [],
  "events": [],
  "resources": []
}
```

规则：

- `format` / `header` / 时间戳 / 资源规则与 v1 相同。
- `version` 必须为 `2`。
- 至少一帧 `full` **或** `scene` 才能作为结构化恢复起点。

## 3. Frame 类型

| `type` | 版本 | 作用 |
|---|---|---|
| `full` | v1+ | 单树（可选 `windowId` / `windows`）恢复点 |
| `diff` | v1+ | 全局树 Diff（单窗遗留路径） |
| `screenshot` | v1+ | 截图帧 |
| `scene` | **v2** | 多窗口场景恢复点 |
| `windowDiff` | **v2** | 针对单个 `windowId` 的 Diff |

v1 文档中出现 `scene` / `windowDiff` 必须拒绝（不是可忽略字段）。

## 4. Scene Snapshot

```json
{
  "type": "scene",
  "timestampMs": 0,
  "windows": [
    {
      "id": "activity:Main",
      "name": "Main",
      "windowType": "activity",
      "zIndex": 0,
      "visible": true,
      "left": 0,
      "top": 0,
      "right": 1080,
      "bottom": 2400,
      "dimAmount": 0.0,
      "nodes": []
    }
  ]
}
```

规则：

- `windows[].id` 非空且在同一 scene 内唯一。
- 每个 window 的 `nodes` 独立成树，遵守 v1 Full Snapshot 的 parent/children / 环 / 可达性规则。
- Scene 是恢复点：其后的 `windowDiff` 只能作用于该 scene（或之后更新过的）已知窗口集合。

## 5. Window Diff

```json
{
  "type": "windowDiff",
  "timestampMs": 50,
  "windowId": "dialog:Confirm:1",
  "operations": []
}
```

规则：

- `windowId` 不得为空。
- 文件中必须已有更早的恢复点（`full` 或 `scene`）建立该窗口；否则校验失败。
- `operations` 与 v1 `diff` 相同（`add` / `remove` / `update` / `setChildren` / `setRootIds`）；未知 op 可延迟到 apply。
- `add` / `update` 的 resourceId 引用规则与 v1 Diff 相同。
- 播放时只修改目标窗口节点树，不得影响同场景其他窗口。

## 6. Writer / Reader 职责

### modern Recorder（API 24+）

- 输出 `version = 2`（无论是否实际出现多窗口）。
- 可写 `scene` / `windowDiff`；写出前通过 Writer Validator。

### legacy Recorder（API 19）

- 继续输出 `version = 1`；不得写 `scene` / `windowDiff`。

### Player

- 接受 `version ∈ {1, 2}`。
- v1：仅 `full` / `diff` / `screenshot`。
- v2：额外校验 `scene` / `windowDiff`（含窗口存在性与恢复点）。
- 内部时间线应归一到 canonical scene 状态（实现可分阶段）。

## 7. 与 Protobuf / 加密的关系

- ASRP 容器 `format/version` 仍是独立的 protobuf 容器版本，不替代 JSON Format v2。
- modern Recorder 产出的 ASRP（含仅 full 的文件）在还原为 Player 文档时应得到逻辑 `version = 2`（v2 为 v1 full/diff/screenshot 超集）。
- 加密 envelope 的 `payload.format` / `contentType` 可后续增加 `json;version=2`；在此之前以内层 JSON `version` 字段为准。

## 8. Fixtures

正式包：

```text
SessionReplayPlayer/shared/src/commonTest/resources/fixtures/v2/<scenario>/
```

至少覆盖：

- 最小 scene
- scene → windowDiff → scene
- 非法：v1 含 scene；windowDiff 无 windowId；windowDiff 指向未知窗口；windowDiff 出现在任何恢复点之前

## ImageView 资源

启用图片采集后，Recorder 将受支持的 ImageView 内容采样为透明 PNG。资源写入成功后，完整快照和窗口增量才可引用对应的 `resourceId`。增量通过 `clearResourceId` 显式清空图片引用，后续完整快照省略该引用。
