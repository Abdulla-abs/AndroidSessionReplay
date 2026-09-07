# Player UI 实施文档

## 1. 阶段目标

基于已经完成的 Replay Core，实现第一个可用的 Desktop 播放器：

```text
选择 .replay 文件
    ↓
后台读取与解析
    ↓
创建 FullSnapshotTimeline
    ↓
Canvas 绘制当前 ReplayState
    ↓
播放、暂停、拖动和倍速控制
```

本阶段只实现 Full Snapshot 播放，不实现 Diff、截图关键帧、上传和编辑能力。

## 2. 实施范围

### 必须实现

- Desktop 文件选择器
- 文件加载、解析和错误状态
- Replay 播放、暂停和停止
- 时间轴拖动
- 0.25x、0.5x、1x、2x、4x 倍速
- Full Snapshot 按时间点切换
- 基础节点绘制
- 点击事件 overlay
- 录制屏幕等比例缩放
- 节点边界调试开关

### 暂不实现

- Diff Frame
- Screenshot/PixelCopy Frame
- 图片资源加载
- 节点编辑
- 多文件同时播放
- 上传和远程播放
- 精确还原 Android 字体、阴影和 Canvas 绘制

## 3. 推荐代码结构

### `shared/commonMain`

```text
shared/src/commonMain/kotlin/.../player/
├── model/
│   ├── PlayerState.kt
│   └── PlayerSettings.kt
├── timeline/
│   └── PlaybackClock.kt
├── viewmodel/
│   └── ReplayPlayerViewModel.kt
└── renderer/
    └── ReplayCoordinateMapper.kt
```

### `desktopApp`

```text
desktopApp/src/main/kotlin/.../
├── Main.kt
├── file/
│   └── DesktopReplayFilePicker.kt
└── ui/
    ├── ReplayPlayerScreen.kt
    ├── ReplayCanvas.kt
    ├── PlaybackControls.kt
    ├── TimelineBar.kt
    └── EventOverlay.kt
```

平台文件选择器保留在 `desktopApp`。播放状态、时间轴和坐标计算放在 `shared`，这样 Android/iOS 未来可以复用。

## 4. Player 状态模型

建议使用单向状态流：

```kotlin
sealed interface PlayerLoadState {
    data object Empty : PlayerLoadState
    data object Loading : PlayerLoadState
    data class Ready(
        val durationMs: Long,
        val sourceName: String,
    ) : PlayerLoadState
    data class Failed(val message: String) : PlayerLoadState
}

data class PlayerUiState(
    val loadState: PlayerLoadState = PlayerLoadState.Empty,
    val positionMs: Long = 0,
    val isPlaying: Boolean = false,
    val speed: Float = 1f,
    val currentState: ReplayState? = null,
    val showBounds: Boolean = false,
    val showEvents: Boolean = true,
)
```

ViewModel 对外只暴露状态和动作：

```kotlin
sealed interface PlayerAction {
    data object OpenFile : PlayerAction
    data object Play : PlayerAction
    data object Pause : PlayerAction
    data object Stop : PlayerAction
    data class SeekTo(val positionMs: Long) : PlayerAction
    data class SetSpeed(val speed: Float) : PlayerAction
    data object ToggleBounds : PlayerAction
    data object ToggleEvents : PlayerAction
}
```

UI 不应直接调用 `JsonReplayDecoder` 或 `FullSnapshotTimeline`。

## 5. 文件加载流程

Desktop 文件选择器选择文件后：

```text
用户选择文件
  ↓
读取文件名和文本
  ↓
切换 Loading
  ↓
ReplayCore.decode(source)
  ↓
FullSnapshotTimeline.create(document)
  ↓
计算 durationMs
  ↓
stateAt(0)
  ↓
切换 Ready
```

文件读取和 JSON 解码不能阻塞 Compose UI 线程。使用项目已有的协程依赖，在后台 dispatcher 执行。

错误处理：

- 文件无法读取：显示读取失败
- JSON 无法解析：显示格式错误
- 版本不支持：显示版本错误
- 没有 Full Snapshot：显示无法播放
- 文件为空：显示空文件错误

## 6. 播放时钟

播放时钟只负责产生当前位置，不负责解析文件：

```text
isPlaying = true
    ↓
周期性计算 elapsedRealtime
    ↓
positionMs += elapsedMs * speed
    ↓
timeline.stateAt(positionMs)
    ↓
更新 PlayerUiState
```

规则：

- position 不得小于 0。
- position 不得超过 durationMs。
- 到达 durationMs 后自动暂停并进入 Completed 状态，或保持最后一帧并显示结束状态。
- 拖动时间轴时暂时停止自动推进。
- 恢复播放时从当前 position 继续。
- 0.25x、0.5x、1x、2x、4x 速度必须使用原始时间戳计算，不能跳帧模拟速度。

MVP 可以使用 `LaunchedEffect` + `delay(16)` 驱动；后续再根据平台实现更精确的 frame clock。

## 7. 坐标映射

播放器使用录制文件中的屏幕元数据：

```text
sourceWidth  = header.screenWidthPx
sourceHeight = header.screenHeightPx

scale = min(
    viewportWidth / sourceWidth,
    viewportHeight / sourceHeight
)

offsetX = (viewportWidth - sourceWidth * scale) / 2
offsetY = (viewportHeight - sourceHeight * scale) / 2

playerX = sourceX * scale + offsetX
playerY = sourceY * scale + offsetY
```

`ReplayCoordinateMapper` 应提供：

```kotlin
fun mapPoint(x: Double, y: Double): Offset
fun mapRect(node: ReplayNode): Rect
fun sourcePosition(position: Offset): SourcePoint
```

必须处理：

- 横竖屏录制
- 窗口比例不同
- Letterbox 空白区域
- 0 尺寸窗口
- 超出屏幕范围的节点

## 8. Replay Canvas

渲染顺序：

```text
播放器背景
  ↓
录制屏幕背景
  ↓
ReplayState.rootIds
  ↓
按 children 递归绘制节点
  ↓
事件 overlay
  ↓
调试边界和选中状态
```

第一版节点渲染：

- `container`：绘制背景矩形和子节点
- `text`：绘制文本
- `button`：绘制矩形、文本和基础状态
- `image`：绘制占位矩形
- 未知类型：绘制半透明占位和类型名称

绘制器不应假设节点列表顺序就是绘制顺序，应优先按照父节点的 `children` 递归。无法从 root 到达的节点不绘制，并在调试模式中报告。

## 9. 事件 Overlay

事件 overlay 不改变 `ReplayState`，只根据当前时间显示可视化提示：

- click：圆形点击波纹或高亮点
- touch down/up：点和连线
- scroll：方向箭头或轨迹

事件显示范围建议：

```text
event.timestampMs <= positionMs
event.timestampMs >= positionMs - 800ms
```

点击点必须通过同一个 `ReplayCoordinateMapper` 映射，不能直接使用源屏幕像素。

## 10. 时间轴 UI

时间轴至少包含：

- 当前时间
- 总时长
- 播放/暂停按钮
- 可拖动进度条
- 倍速菜单
- 事件标记点

时间格式：

```text
< 60 秒：00:12.340
≥ 60 秒：01:02.340
```

拖动过程中建议只更新 position，不重复触发文件解析；`stateAt()` 只执行内存中的 Full Snapshot 查找。

## 11. 节点调试模式

`showBounds = true` 时显示：

- 节点边框
- 节点 ID
- 节点 type
- 当前选中节点

点击节点后显示 Inspector：

- id
- type
- parentId
- bounds
- text
- visibility
- alpha

Inspector 是只读功能，不得修改回放状态。

## 12. 测试计划

### shared 单元测试

- `PlaybackClock` 推进和暂停
- 速度换算
- position 边界
- duration 结束行为
- 坐标映射和 letterbox
- 事件窗口筛选

### Desktop UI 测试

- Empty 状态
- Loading 状态
- 文件加载成功
- 文件加载失败
- Play/Pause
- Seek
- Speed
- Bounds/Event 开关

### Golden 测试

准备固定 replay fixture，验证：

- 单根节点渲染
- 多层节点树渲染
- 文本位置
- 多个 Full Snapshot 切换
- 点击点位置
- 不同比例窗口的缩放
- 未知节点类型占位

## 13. 实施顺序

```text
1. 创建 PlayerUiState 和 PlayerAction
2. 实现 ReplayCoordinateMapper
3. 实现 PlaybackClock
4. 实现 ViewModel 的加载、播放、暂停和 seek
5. 实现 Desktop 文件选择器
6. 实现 ReplayCanvas 基础节点绘制
7. 实现 PlaybackControls 和 TimelineBar
8. 实现 EventOverlay
9. 实现 Bounds/Inspector 调试模式
10. 添加 shared 和 Desktop 测试
```

## 14. 完成标准

- Desktop 可以选择并打开有效 `.replay` 文件。
- 播放器能显示 Full Snapshot 的节点树。
- 播放、暂停、拖动和倍速工作正常。
- 节点位置在不同窗口比例下保持正确缩放。
- 点击事件能显示在正确位置。
- 文件错误不会导致应用崩溃。
- UI 层不直接依赖 JSON 解析细节。
- 核心播放逻辑仍可以在 `commonTest` 中独立测试。
