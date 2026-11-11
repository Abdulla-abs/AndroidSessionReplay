# Test Plan

## Unit tests in `commonTest`

- Header parsing and version validation.
- JSON decoding.
- Full Snapshot restoration.
- Add/remove/update Diff operations.
- Timeline ordering and timestamp gaps.
- Seek reconstruction from the nearest Full Snapshot.
- Coordinate scaling and letterboxing.
- Unknown optional fields.
- Damaged Diff recovery.
- Missing resource placeholders.

## Platform tests

- Desktop file picker opens a replay file.
- Android host supplies a file to shared decoding.
- iOS host launches and displays the shared player.
- Platform image loading fails gracefully.

## Compose UI tests

Desktop（`:desktopApp:test`，`ReplayPlayerComposeUiTest`）：

- 打开 replay（`FileSelected` 注入，绕过 Swing 文件选择器）
- 播放 / 暂停
- 上一帧 / 下一帧
- 时间轴拖动
- 倍速切换
- 事件列表跳转
- 画布节点点击 → 右侧检查器更新
- Recovery / Screenshot-only 状态显示与 Recovery banner dismiss

运行：

```powershell
cd SessionReplayPlayer
.\gradlew.bat :desktopApp:test --tests "fun.abbas.session_replay_player.ui.ReplayPlayerComposeUiTest" --no-daemon
```

仍规划中：空文件/损坏文件 UI 表现、窗口尺寸变化、golden 截图。

## Golden tests

Use fixed replay fixtures to verify:

- basic node layout
- text placement
- click marker position
- Full + Diff rendering
- screenshot keyframe rendering
- viewport scaling

Every format change must add or update a fixture and a compatibility test.

## 异常退出恢复与文件完整性专项

专项实施方案见 [IMPLEMENTATION_RECOVERY_INTEGRITY.md](IMPLEMENTATION_RECOVERY_INTEGRITY.md)（状态：**已验证**）。

Android Recorder JVM 覆盖（`:app:testDebugUnitTest`）：

- 合法 `.replay.tmp` 恢复、截断/结构非法拒绝、资源 SHA-256 正负例；
- 非法 UTF-8 严格拒绝（不得替换后误判为有效）；
- 正式文件有效时不被覆盖、损坏正式文件可被有效临时文件替换；
- 恢复幂等、失败保留临时文件、正常写入后文件可复验；
- 后台恢复异常映射为 `PendingReplayResult.Failed`（不得伪装成空结果）。

Android 集成（`ReplayPendingRecoveryInstrumentedTest`）：

- 真实 `Context` 私有目录扫描；后台线程恢复；拒绝损坏临时文件后仍可新录制；正常 stop 文件可完整性复验。
- **真机验证（2026-09-09）**：TCL `ak30a5`，Android 9 / API 28，3/3 通过。

上述测试属于可靠性验证，不作为真实设备性能验收的替代品。

## Recorder 容量与存储限制专项

实施与测试设计见 [IMPLEMENTATION_RECORDING_LIMITS.md](IMPLEMENTATION_RECORDING_LIMITS.md)（状态：**已实施**；真机结果见该文档验证记录）。

已覆盖：

- 最大时长在静止页面上也能自动停止；
- 文件大小预算与最终 UTF-8 JSON 字节数一致或保持保守上界；
- 超限候选任务不会污染最后有效 buffer；
- 启动前空间不足和存储探针失败返回明确错误；
- 运行中低空间只触发一次自动停止；
- 用户 stop 与自动 stop 竞态不会双重 finalize 或双重回调；
- `Finalizing` 状态拒绝提前 restart；
- 自动停止生成的文件通过完整性复验且不超过上限；
- API 28 真机 instrumentation 验证时长、低空间 fake probe 和自动停止后的再次录制（见专项文档验证记录）。

低空间测试使用可注入 fake storage probe，不通过填满真实设备磁盘实施。

## ImageView 采集专项

Recorder 的 `ImageCaptureInstrumentedTest` 使用同一场景分别录制 JSON 和 Protobuf。测试检查 FIT_CENTER 留白、Drawable 原地更新、继承 Mask、资源去重、窗口增量替换和清空引用，以及帧时间顺序。
