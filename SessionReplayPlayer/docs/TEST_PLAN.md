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
