# Diff、资源与截图关键帧实施方案

## 1. 目标

在现有 Full Snapshot 播放器基础上增加：

- Diff Frame 播放
- 图片资源表和按需加载
- Screenshot Keyframe 视觉兜底

本阶段仍然只做 Visual Replay，不重新执行原 App 业务逻辑。

## 2. 实施顺序

```text
A. 统一 ReplayState 恢复接口
B. Diff Frame 与 reducer
C. 资源表与图片加载
D. Screenshot Keyframe
E. UI 集成与性能测试
```

先完成 A、B 的纯 Kotlin 测试，再接入资源和 UI。

## 3. 阶段 A：统一状态恢复

新增：

```text
replay/timeline/
├── ReplayStateResolver.kt
├── SnapshotIndex.kt
├── ReplayStateReducer.kt
└── FullSnapshotTimeline.kt
```

统一接口：

```kotlin
interface ReplayStateResolver {
    fun stateAt(positionMs: Long): Result<ReplayState>
}
```

`FullSnapshotTimeline` 可以继续作为兼容入口，但内部应使用统一 reducer。播放器 UI 只依赖 `ReplayStateResolver`，不依赖具体帧类型。

## 4. 阶段 B：Diff Frame

### 数据模型

新增 `DiffFrame(timestampMs, operations)`，外部 JSON 类型固定为 `"diff"`。

第一版操作：

```text
AddNode(node)
RemoveNode(nodeId)
UpdateNode(nodeId, changes)
SetChildren(nodeId, children)
SetRootIds(rootIds)
```

`UpdateNode` 使用可选字段表达局部更新。若将来需要把 text 清空，应增加明确的 clear/unset 语义，不能把 null 同时当作“未修改”和“清空”。

### 应用算法

```text
最近的 Full Snapshot
        ↓
复制为临时状态
        ↓
按 timestamp 顺序应用 Diff
        ↓
校验节点关系
        ↓
返回 ReplayState
```

每个操作必须校验：

- AddNode 的 ID 不存在
- RemoveNode 的 ID 存在且不再被引用
- UpdateNode 的 ID 存在
- children 引用存在且不重复
- parentId 与 children 双向一致
- rootIds 引用存在且节点没有 parent
- 结果没有环且所有节点可达

### 错误恢复

Diff 失败不能静默忽略：

```text
Diff 失败 → 当前 segment 标记无效 → 跳到下一个 Full Snapshot
```

播放器显示非阻塞 warning，并继续播放。建议错误包含 `frameIndex`、`operationIndex` 和失败原因。

### 测试

覆盖 Add、Remove、Update、SetChildren、连续 Diff、Diff 后 Full Snapshot、非法节点引用、环、孤儿节点和任意时间点恢复。

## 5. 阶段 C：资源表与图片

文件新增资源表：

```kotlin
@Serializable
data class ReplayResource(
    val id: String,
    val type: String,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val byteSize: Long,
    val sha256: String? = null,
    val data: String? = null,
)
```

节点通过 `resourceId` 引用资源。MVP 可以使用 Base64 内嵌资源，后续再支持外部文件引用。

`commonMain` 只定义资源加载接口，不引用 `ImageBitmap`：

```kotlin
interface ReplayResourceLoader {
    suspend fun load(resource: ReplayResource): ReplayImage
}
```

要求：

- 按需加载，不在 JSON 解析阶段解码所有图片
- 使用资源 ID 缓存，建议 LRU
- 加载失败显示固定占位图
- Base64 解码和图片解码放后台线程
- 限制单图尺寸、总资源大小和总内存
- 有 sha256 时校验内容
- 不把 Base64 数据写入日志

## 6. 阶段 D：Screenshot Keyframe

新增 `ScreenshotFrame(timestampMs, resourceId, sourceWidthPx, sourceHeightPx)`，外部 JSON 类型固定为 `"screenshot"`。

渲染优先级：

```text
Screenshot 作为底图
        ↓
结构化节点覆盖层
        ↓
事件 overlay
```

资源尚未加载完成时先显示结构化内容或占位图，不能阻塞时间轴。资源加载失败也不能导致播放器崩溃。

播放器增加开关：

- Screenshot base
- Structured overlay
- Events
- Bounds

## 7. ViewModel 与 UI 变化

`PlayerUiState` 增加：

```text
showScreenshotBase
showStructuredOverlay
resourceStates
recoveryWarning
```

播放器动作增加：

```text
ToggleScreenshotBase
ToggleStructuredOverlay
DismissRecoveryWarning
```

资源加载任务必须与播放时钟解耦；seek 或切换文件时取消过期资源任务。

## 8. 性能要求

- Full Snapshot 建立时间索引
- Diff 应用使用临时可变状态，最终输出不可变 ReplayState
- 同一 Snapshot segment 内复用节点对象
- 图片使用 LRU 缓存并限制最大尺寸
- seek 时取消无效资源加载
- UI 线程只负责状态提交和绘制

## 9. 测试计划

### Replay Core

- Diff reducer 全操作测试
- Diff 错误和恢复测试
- Resource 引用、Base64 和 sha256 测试
- Screenshot Frame 时间点选择测试

### Player UI

- Diff 后节点变化
- Screenshot 开关
- 资源加载中占位
- 资源失败回退
- Screenshot、结构化节点和事件坐标一致
- Recovery warning 展示和关闭

### 性能

- 1000 个节点和 1000 个 Diff
- 100 张图片资源
- 50MB replay 文件
- 连续 seek
- 播放期间加载资源

## 10. 完成标准

- Diff 可以从最近 Full Snapshot 正确恢复。
- Diff 错误不会导致播放器崩溃或永久黑屏。
- 图片节点可显示真实资源或稳定占位图。
- Screenshot Frame 可作为完整视觉底图。
- 三类图层使用同一坐标系。
- 大文件和资源加载不阻塞 UI。
- 新增格式字段拥有版本和兼容性测试。
