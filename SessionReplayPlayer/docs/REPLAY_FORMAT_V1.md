# Replay Format v1

状态：**Frozen**  
格式标识：`android-session-replay`  
版本：`1`

本文档是 Replay 文件格式的权威规范。Recorder 和 Player 的实现必须以本文档为准。

## 1. 顶层结构

```json
{
  "format": "android-session-replay",
  "version": 1,
  "header": {},
  "frames": [],
  "events": [],
  "resources": []
}
```

### 必填字段

- `format`
- `version`
- `header`
- `frames`

### 可选字段

- `events`：缺省等同于空数组
- `resources`：缺省等同于空数组

未知字段允许被忽略。未知的 `format` 或不支持的主版本必须拒绝。

## 2. Header

```json
{
  "createdAtMs": 1710000000000,
  "screenWidthPx": 1080,
  "screenHeightPx": 2400,
  "density": 3.0,
  "orientation": "portrait",
  "recorderVersion": "0.1.0"
}
```

字段规则：

| 字段 | 类型 | 规则 |
|---|---|---|
| `createdAtMs` | Long | 必须非负，墙上时钟时间 |
| `screenWidthPx` | Int | 必须大于 0 |
| `screenHeightPx` | Int | 必须大于 0 |
| `density` | Double | 必须为有限正数 |
| `orientation` | String | 不能为空，推荐 `portrait`/`landscape` |
| `recorderVersion` | String | 不能为空 |

所有帧和事件的时间戳均使用相对于录制开始的单调毫秒时间，不使用 `createdAtMs` 作为播放时间。

## 3. Frame

所有 Frame 必须包含：

```json
{
  "type": "full|diff|screenshot",
  "timestampMs": 0
}
```

规则：

- `timestampMs` 必须非负。
- `frames` 数组必须按 `timestampMs` 非递减排序。
- 相同时间戳允许存在多个 Frame，数组顺序决定应用顺序。
- 至少需要一个 `full` Frame 才能播放结构化状态。

## 4. Full Snapshot

```json
{
  "type": "full",
  "timestampMs": 0,
  "screenId": "home",
  "nodes": []
}
```

`nodes` 是当前完整 UI 树。每个 Full Snapshot 都是独立恢复点。

### Node

```json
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
  "children": [],
  "resourceId": null
}
```

节点规则：

- `id` 在同一个 Full Snapshot 内必须唯一。
- `parentId == null` 的节点是根节点。
- `parentId` 非空时，父节点的 `children` 必须包含该 ID。
- `children` 不得重复，且每个子节点只能属于一个父节点。
- 所有节点必须从根节点可达。
- 不允许出现环。
- `right >= left`，`bottom >= top`。
- 坐标必须为有限数。
- `alpha` 必须在 `0.0..1.0` 范围内。
- `type` 和 `visibility` 不能为空。
- `resourceId` 存在时必须引用 `resources` 中的图片资源。

保留的开放式 `type` 语义（不新增字段，不提升主版本）：

| `type` | 语义 |
|---|---|
| `blocked` | 隐私占位节点。保留 `id` / `parentId` / bounds / `visibility` / `alpha` 以及父节点 `children` 中的顺序；强制 `text = null`、`resourceId = null`、`children = []`。表示被 Block 的子树内容未采集。Player 应渲染为中性占位，不展示真实控件类型或隐藏内容；旧 Player 可按未知类型降级绘制。 |

常见结构类型（Writer 当前输出，非穷尽枚举）：`container`、`text`、`editText`、`button`、`image`、`recyclerView`、`view`、`blocked`。

`screenId` 可选，用于页面或 Window 诊断，不参与状态恢复逻辑。

## 5. Diff Frame

```json
{
  "type": "diff",
  "timestampMs": 250,
  "operations": []
}
```

操作类型：

### AddNode

```json
{
  "type": "add",
  "node": {}
}
```

节点 ID 必须尚不存在。节点加入后必须通过完整树校验。

### RemoveNode

```json
{
  "type": "remove",
  "nodeId": 42
}
```

目标节点必须存在，且不能仍被 rootIds 或父节点引用。

### UpdateNode

```json
{
  "type": "update",
  "nodeId": 42,
  "changes": {
    "text": "完成",
    "alpha": 1.0
  }
}
```

只修改 `changes` 中出现的字段。清空可空字段必须使用明确的 `clearText`、`clearParentId` 或 `clearResourceId` 标记。

### SetChildren

```json
{
  "type": "setChildren",
  "nodeId": 1,
  "children": [2, 3]
}
```

会更新父节点的子顺序，并同步维护子节点的 `parentId`。

### SetRootIds

```json
{
  "type": "setRootIds",
  "rootIds": [1]
}
```

root ID 必须存在，且对应节点的 `parentId` 必须为空。

### 未知 Diff 操作

v1 Player 必须允许未知 Diff 操作完成 JSON 解码，但在应用该 Diff 时使当前 segment 失败，并尝试恢复到不晚于目标时间的下一个 Full Snapshot。

## 6. Screenshot Frame

```json
{
  "type": "screenshot",
  "timestampMs": 400,
  "resourceId": "screenshot-400",
  "sourceWidthPx": 1080,
  "sourceHeightPx": 2400
}
```

规则：

- `resourceId` 必须存在。
- 资源 `type` 必须是 `image`。
- `sourceWidthPx/sourceHeightPx` 必须大于 0。
- 必须与资源声明的 `width/height` 一致。
- 播放器将最近的 Screenshot Frame 作为可选视觉底图。

Screenshot 不替代结构化 UI 状态，也不改变节点树恢复逻辑。

## 7. Resource

```json
{
  "id": "image-1",
  "type": "image",
  "mimeType": "image/png",
  "width": 100,
  "height": 100,
  "byteSize": 1234,
  "sha256": "…",
  "data": "base64…"
}
```

规则：

- `id` 必须唯一且非空。
- `type`、`mimeType` 非空。
- `width/height` 必须大于 0。
- `byteSize` 必须非负。
- `data` 当前 v1 使用 Base64 内嵌数据。
- Base64 解码后的字节数必须等于 `byteSize`。
- 如果 `data == null` 且 `byteSize > 0`，文件无效。
- 允许零字节资源：`byteSize == 0` 且 `data == null`（或解码后为空）。
- 如果存在 `sha256`，必须为 64 位十六进制；比较时大小写不敏感，规范输出为小写。
- 如果存在 `sha256`，解码后的原始字节必须匹配（零字节资源对应空字节摘要）。
- 节点和 Screenshot 的资源引用必须存在。

当前默认限制：

- 单个资源声明大小最多 32 MiB。
- 所有资源声明大小总和最多 128 MiB。
- 单图最多约 8.3M 像素。
- 解码缓存最多 64 MiB，最多 32 个条目。

Recorder 不得依赖 Player 的宽松配置生成超过 v1 默认限制的文件。

## 8. Event

```json
{
  "type": "click",
  "timestampMs": 900,
  "payload": {
    "x": 540,
    "y": 2100
  }
}
```

规则：

- `timestampMs` 必须非负。
- `events` 必须按时间戳非递减排序。
- 相同时间戳允许多个事件，数组顺序有效。
- payload 可以为空或为任意 JSON 值。
- 事件不会改变 ReplayState，只用于 overlay 和诊断。

初始事件类型：`click`、`touchDown`、`touchUp`、`scroll`、`activityChanged`、`windowChanged`、`recordingStarted`、`recordingPaused`、`recordingResumed`、`recordingStopped`。

## 9. 播放恢复规则

给定 `positionMs`：

1. 找到不晚于目标时间的最近 Full Snapshot。
2. 从该 Full Snapshot 创建临时状态。
3. 按文件顺序应用同一 segment 内不晚于目标时间的 Diff。
4. 遇到失败 Diff 时停止当前 segment。
5. 只允许跳到 `timestampMs <= positionMs` 的下一个 Full Snapshot。
6. 如果没有合适的恢复点，保留失败前最后一个有效状态，并返回 recovery warning。
7. Screenshot 和 Events 根据各自时间戳独立选择。

## 10. 兼容性规则

- v1 Player 必须拒绝非 `android-session-replay` 文件。
- v1 Player 必须拒绝 `version != 1` 的文件。
- 新增可选字段可以被旧 Player 忽略。
- 新增 Frame 或 Diff 操作必须保持未知类型可解码、应用时可恢复。
- 改变字段含义、删除字段或改变恢复语义必须升级主版本。
- Recorder 必须只输出 v1 Player 已定义的字段和操作。

## 11. 冻结清单

- [x] 顶层字段和版本标识
- [x] Header 字段与时间戳语义
- [x] Full Snapshot 和 Node 关系
- [x] Diff 操作集合
- [x] 未知 Diff 的处理方式
- [x] Screenshot Frame
- [x] Resource、Base64、byteSize、sha256
- [x] Event 语义
- [x] 恢复和错误策略
- [x] 默认资源限制

任何后续变更必须通过新的 ADR，并明确是否需要 v2。
