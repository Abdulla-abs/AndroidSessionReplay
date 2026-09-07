# Replay Core 实施文档

## 1. 目标与范围

本阶段实现 `shared` 中的三项能力：

1. Replay model：平台无关的录制数据模型。
2. JSON decoder：解析 MVP JSON，并校验版本、帧和节点关系。
3. Full Snapshot playback：根据时间点恢复最近的完整快照。

本阶段暂不实现 Diff、截图关键帧、网络上传和复杂 Compose 渲染。

## 2. 代码位置

建议在 `shared/src/commonMain/kotlin/fun/abbas/session_replay_player/replay/` 下创建：

```text
replay/
├── model/       ReplayDocument、ReplayHeader、ReplayFrame、ReplayNode、ReplayEvent
├── decoder/     ReplayDecoder、JsonReplayDecoder、ReplayDecodeError
├── timeline/    FullSnapshotTimeline、ReplayState
└── source/      ReplaySource
```

测试放在 `shared/src/commonTest/kotlin/fun/abbas/session_replay_player/replay/`。

## 3. JSON MVP 格式

第一版使用可读 JSON：

```json
{
  "format": "android-session-replay",
  "version": 1,
  "header": {
    "createdAtMs": 1710000000000,
    "screenWidthPx": 1080,
    "screenHeightPx": 2400,
    "density": 3.0,
    "orientation": "portrait",
    "recorderVersion": "0.1.0"
  },
  "frames": [
    {
      "type": "full",
      "timestampMs": 0,
      "screenId": "home",
      "nodes": [
        {
          "id": 1,
          "parentId": null,
          "type": "container",
          "left": 0,
          "top": 0,
          "right": 1080,
          "bottom": 2400,
          "visibility": "visible",
          "alpha": 1.0,
          "text": null,
          "children": []
        }
      ]
    }
  ],
  "events": []
}
```

根对象必须包含 `format`、`version`、`header` 和 `frames`。Frame 必须包含 `type`、`timestampMs` 和 `nodes`。Node 必须包含 ID、父节点、类型、四个边界坐标、visibility、alpha 和 children。

## 4. Replay model

模型必须是纯 Kotlin，不能引用 Android View 或 Compose 类型。建议模型包括：

- `ReplayDocument(format, version, header, frames, events)`
- `ReplayHeader(createdAtMs, screenWidthPx, screenHeightPx, density, orientation, recorderVersion)`
- `ReplayFrame`，第一版只实现 `FullSnapshotFrame(timestampMs, screenId, nodes)`
- `ReplayNode(id, parentId, type, left, top, right, bottom, visibility, alpha, text, children)`
- `ReplayEvent(type, timestampMs, payload)`
- `ReplayState(timestampMs, screenId, nodes, rootIds, visibleEvents)`

外部 JSON 使用稳定的 `type: "full"`，不要使用 Kotlin 类名作为文件格式的一部分。

## 5. JSON decoder

当前 `shared/build.gradle.kts` 没有 JSON 库。建议增加与当前 Kotlin 版本匹配的 `kotlinx.serialization` plugin 和 `kotlinx-serialization-json` 依赖。

建议 API：

```kotlin
interface ReplayDecoder {
    fun decode(json: String): Result<ReplayDocument>
}

class JsonReplayDecoder : ReplayDecoder
```

解析流程：

```text
JSON 语法解析
  → format/version 检查
  → 模型反序列化
  → header 校验
  → frame 时间戳校验
  → Full Snapshot 节点关系校验
  → ReplayDocument
```

JSON 建议配置 `ignoreUnknownKeys = true`、`explicitNulls = false`、`isLenient = false`。未知可选字段可以忽略，但未知主版本必须报错。

必须校验：

- format 为 `android-session-replay`
- version 为支持的版本
- 屏幕宽高和 density 大于 0 且为有限值
- timestamp 非负且非递减
- Full Snapshot 节点 ID 唯一
- parentId 和 children 引用存在
- bounds 满足 right >= left、bottom >= top
- alpha 位于 0.0 到 1.0

## 6. Full Snapshot 播放逻辑

给定 `positionMs`：

1. 找到 `timestampMs <= positionMs` 的最后一个 Full Snapshot。
2. 将该快照节点建立为新的状态，不修改原始 Document。
3. 收集 `timestampMs <= positionMs` 的事件。
4. 返回 `ReplayState`。

本阶段没有 Diff，因此不执行增量合并。后续加入 Diff 后，接口仍保持 `stateAt(positionMs)` 不变。

边界规则：

- 早于第一帧：返回空状态。
- 等于某帧时间：显示该帧。
- 晚于最后一帧：保持最后一个有效快照。
- 没有 Full Snapshot：返回 `NoFullSnapshot` 错误。

MVP 可以线性查找；稳定后应建立按时间排序的 Full Snapshot 索引，并使用二分查找。

## 7. 错误模型

建议使用明确的领域错误：

```text
InvalidJson
UnsupportedFormat
UnsupportedVersion
InvalidHeader(reason)
InvalidFrame(index, reason)
NoFullSnapshot
```

`replay-core` 不依赖 Compose 的 UI 错误类型，UI 层负责将领域错误映射为用户可读文本。

## 8. 测试夹具

在 `shared/src/commonTest/resources/replay/` 增加：

```text
minimal-full.json
multiple-full-snapshots.json
invalid-header.json
invalid-node-tree.json
out-of-order-frames.json
unsupported-version.json
empty-frames.json
```

至少覆盖：最小文件解析、两个 Full Snapshot 切换、早于首帧、晚于末帧、rootIds、重复 ID、错误 parent、非法 bounds、未知字段和损坏 JSON。

## 9. 实施顺序

```text
1. 增加 serialization 依赖
2. 创建 replay/model
3. 创建错误类型和校验器
4. 实现 JsonReplayDecoder
5. 添加 JSON fixture
6. 实现 FullSnapshotTimeline
7. 编写 commonTest
8. 暴露 shared API 给播放器 UI
9. 接入 Desktop 文件读取
```

## 10. 完成标准

- shared 可在无平台 UI 的情况下解析 JSON。
- 模型不引用 Android、Compose 或 Desktop 类型。
- 非法输入有明确错误。
- Full Snapshot 可按时间点恢复。
- 核心逻辑拥有 commonTest 覆盖。
- 后续增加 Diff 时不需要修改播放器渲染层的基本接口。
