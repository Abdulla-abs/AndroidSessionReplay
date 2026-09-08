# 跨项目 Fixture 契约与生成链路

## 1. 目标

建立 Android Recorder 到 KMP Player 的自动化回放闭环：

```text
Android Instrumentation Test
    → 真实操作示例 App
    → Recorder 生成 .replay
    → fixture 校验与归档
    → Player common/jvmTest 读取
    → 解码、时间轴恢复和状态断言
```

本流程验证的是 Recorder 与 Player 之间的真实文件兼容性，不替代各项目内部的单元测试。

## 2. 项目职责

### AndroidSessionReplay

负责：

- 启动示例 App；
- 执行稳定、可重复的用户操作；
- 生成真实 `.replay`；
- 校验文件符合 Replay Format v1；
- 输出 fixture manifest 和生成摘要。

不负责：

- 断言 Desktop UI 是否正确绘制；
- 依赖 Player 内部实现；
- 手工拼接或修改 `.replay` 内容。

### SessionReplayPlayer

负责：

- 从 fixture 目录加载真实 `.replay`；
- 使用正式 decoder、validator 和 timeline resolver；
- 验证关键时间点的状态、节点和事件；
- 验证损坏或不兼容 fixture 的失败行为。

不负责：

- 重新执行 Android 操作；
- 假设 Android View 的运行时对象仍然存在；
- 依赖 Android cache 目录或设备路径。

## 3. Fixture 目录契约

建议在两个项目的共同父目录中建立共享目录：

```text
F:/AndroidSessionReplay/fixtures/
  v1/
    basic-view/
      basic-view.replay
      manifest.json
      expected.json
    pause-resume/
      pause-resume.replay
      manifest.json
      expected.json
```

生成中的临时文件放在独立目录，不得直接覆盖已提交 fixture：

```text
fixtures/.generated/<fixture-name>/
```

最终 fixture 文件名必须与目录名一致。目录名只使用小写字母、数字和连字符。

## 4. Fixture 文件组成

每个 fixture 至少包含：

```text
<name>.replay
manifest.json
expected.json
```

### manifest.json

`manifest.json` 描述来源、版本和允许范围，不描述 Player 内部实现：

```json
{
  "fixtureId": "v1/basic-view",
  "format": "android-session-replay",
  "version": 1,
  "producer": {
    "project": "AndroidSessionReplay",
    "recorderVersion": "0.1.0",
    "scenario": "basic-view"
  },
  "replayFile": "basic-view.replay",
  "requirements": {
    "minimumFullSnapshots": 3,
    "requiredEvents": [
      "recordingStarted",
      "click",
      "scroll",
      "recordingStopped"
    ],
    "timestampsNonDecreasing": true
  }
}
```

必填字段：

- `fixtureId`：全局唯一；
- `format`、`version`：必须与 `.replay` 顶层字段一致；
- `producer.project`、`producer.recorderVersion`、`producer.scenario`；
- `replayFile`：只能指向当前 fixture 目录内的文件；
- `requirements.minimumFullSnapshots`；
- `requirements.requiredEvents`；
- `requirements.timestampsNonDecreasing`。

manifest 不得包含设备绝对路径、用户数据、临时目录或不可重复的时间戳。

### expected.json

`expected.json` 描述 Player 在关键时间点必须恢复出的结果：

```json
{
  "fixtureId": "v1/basic-view",
  "checkpoints": [
    {
      "name": "initial",
      "positionMs": 0,
      "requiredNodeTexts": ["Dynamic text: 0"]
    },
    {
      "name": "after-text-change",
      "positionMs": 1200,
      "requiredNodeTexts": ["Dynamic text: 1"]
    }
  ],
  "requiredEventTypes": ["click", "scroll"],
  "forbiddenPlainTexts": ["secret-password"]
}
```

检查点应优先使用稳定语义：节点文本、节点类型、bounds 和事件类型。不要断言节点 id 必须等于某个设备相关数值，也不要直接比较完整 JSON 字符串。

时间点应使用录制输出中的实际时间范围。若操作时序存在轻微波动，断言应允许明确的窗口：

```json
{
  "name": "after-text-change",
  "positionWindowMs": { "min": 900, "max": 1800 },
  "requiredNodeTexts": ["Dynamic text: 1"]
}
```

只有在确实需要时才使用时间窗口；不能用过宽窗口掩盖时间轴错误。

## 5. 第一批 fixture

第一批只建立 3 个稳定场景：

### basic-view

覆盖：

- 初始 Full Snapshot；
- TextView 主动变化；
- Button click；
- 至少一次 RecyclerView scroll；
- 最终 Full Snapshot。

### pause-resume

覆盖：

- `recordingStarted`；
- pause 期间不产生普通状态帧；
- `recordingPaused` / `recordingResumed`；
- resume 后立即 Full Snapshot；
- `recordingStopped`。

### privacy-edit-text

覆盖：

- 普通 EditText；
- 密码输入框；
- `.replay` 中不出现明文敏感内容；
- 脱敏后的节点仍保留可回放的 bounds 和类型。

大文件、长时间录制、性能和丢帧场景不放入第一批 fixture，留给后续专项测试。

## 6. Android 端生成链路

### 6.1 测试入口

新增 instrumentation test，测试名称与 fixtureId 对应，例如：

```text
generateBasicViewFixture
generatePauseResumeFixture
generatePrivacyEditTextFixture
```

测试必须通过可见 UI 或稳定的测试入口操作 App，不得直接调用 Recorder 内部方法制造假数据。

### 6.2 生成步骤

每个场景执行：

1. 清理上一次测试的临时输出目录；
2. 启动并等待 Activity 完成布局；
3. 调用示例 App 的 Start 操作；
4. 执行场景定义的点击、文本变化、滚动和 pause/resume；
5. 等待必要的 `OnPreDraw` 和 writer drain；
6. 调用 Stop，并等待异步 completion callback；
7. 确认 `.replay` 文件存在且大小大于 0；
8. 用 Recorder 侧 Validator 校验；
9. 生成 `manifest.json` 和 `expected.json`；
10. 将结果复制到共享 fixture 目录。

测试等待 Stop completion，不得用固定的短暂 sleep 代替完成信号。

### 6.3 输出路径

设备端只使用 app-specific cache 或 files 目录：

```text
<app cache>/fixtures/<fixtureId>/<name>.replay
```

测试完成后通过 Android test runner 输出目录或 adb pull 拉回主机。设备路径不得写入 manifest。

### 6.4 复制规则

复制前执行：

- 文件名和目录名校验；
- JSON 可解析；
- manifest 的 format/version 与 replay 一致；
- fixtureId 与目录结构一致；
- 禁止复制临时文件；
- 禁止覆盖已存在 fixture，除非明确使用 `--replace`。

默认生成到 `.generated`，经过校验后再显式提升为正式 fixture。这样测试失败或设备断连不会破坏仓库中的基准文件。

## 7. Player 端自动回放链路

Player 测试从 `commonTest/resources/fixtures` 加载 fixture，使用正式 `JsonReplayDecoder` 和 `FullSnapshotTimeline`：

```text
manifest.json
  → 加载 replayFile
  → decode
  → validate
  → 检查 frame/event 基本契约
  → 对 expected.checkpoints 逐个 resolve(positionMs)
  → 断言节点、文本、事件和脱敏结果
```

测试不得直接读取原始 JSON 字段绕过 decoder。若需要测试原始格式，应放在 decoder 专项测试中。

每个 fixture 至少验证：

- 可解码；
- format/version 正确；
- Full Snapshot 数量达标；
- event 类型包含要求集合；
- frame/event 时间戳非递减；
- 所有检查点可恢复；
- 指定节点文本存在；
- `forbiddenPlainTexts` 不出现在 decoded model 的文本和资源数据中。

## 8. 共享 fixture 的提交策略

正式 fixture 应提交到 Player 项目可读取的资源目录，推荐：

```text
SessionReplayPlayer/shared/src/commonTest/resources/fixtures/v1/<fixture-id>/
```

Android 项目保留生成测试和生成摘要，但不复制一份相同的 `.replay`。这样只有一份正式基准文件，避免两边漂移。

如果仓库结构暂时不支持共同资源目录，则使用根目录 `fixtures/v1` 作为源目录，并在 Player 测试任务前执行同步脚本。同步必须是显式步骤，不能依赖开发者本机路径。

## 9. 失败分类

自动化输出应区分：

- `GenerationFailed`：Android 操作或 Recorder 生成失败；
- `ContractFailed`：fixture manifest/replay 不符合契约；
- `DecodeFailed`：Player 无法解码；
- `TimelineFailed`：时间轴无法恢复或时间戳错误；
- `ExpectationFailed`：关键时间点状态不符合 expected；
- `PrivacyFailed`：发现禁止出现的敏感文本。

失败信息至少包含 fixtureId、scenario、checkpoint 和相关时间点，不输出敏感文本内容本身。

## 10. CI 运行边界

第一阶段 CI 分为两层：

### 每次提交

- Player 读取已提交 fixture；
- 执行 decoder、validator、timeline 和 expected 断言；
- 不要求连接 Android 设备。

### 设备/模拟器任务

- 生成真实 fixture；
- 校验 Recorder 输出；
- 可选地比较生成结果是否满足 manifest；
- 生成的新 fixture 默认作为构建产物，不自动覆盖正式 fixture。

生成 fixture 的测试不应要求每次普通提交都启动模拟器。只有当 Recorder、Replay Format 或跨项目契约发生变化时，才需要更新并审核正式 fixture。

## 11. 版本与更新规则

- Replay Format v1 的兼容性变化必须先更新格式文档和 fixture 契约；
- Recorder 输出变化必须重新生成受影响 fixture；
- Player 修复解析 bug 时必须使用旧 fixture 验证向后兼容；
- 改变字段含义、时间单位或恢复语义时，建立 `v2` fixture 目录，不覆盖 `v1`；
- 每次 fixture 更新必须说明变更原因和预期变化。

## 12. 实施顺序

1. 建立 `fixtures/v1` 目录和本契约文档；
2. 先实现 `basic-view` 生成测试；
3. 增加主机侧复制与 manifest 校验；
4. 将生成结果接入 Player `commonTest/resources`；
5. 编写通用 fixture runner 和 checkpoint 断言；
6. 加入 `pause-resume` 和 `privacy-edit-text`；
7. 在 CI 中先运行 Player fixture 回放，再按需运行设备生成任务。

完成后，跨项目链路应从“手工拷贝并观察能否打开”升级为“Recorder 生成真实文件，Player 自动恢复并断言关键状态”。

## 13. 实施状态

已落地：

1. 根目录 `fixtures/` 契约目录与 `.generated` 暂存；
2. Android instrumentation：`FixtureGenerationInstrumentedTest`（basic-view / pause-resume / privacy-edit-text），经可见 UI 操作；产物镜像到 `Download/asr-fixtures/`；
3. 主机脚本：`AndroidSessionReplay/scripts/promote-fixture.ps1`、`build-fixture-artifacts.py`；
4. Player `jvmTest`：`CrossProjectFixtureRunner` + `CrossProjectFixtureTest` + `IllegalReplayFixtureTest`；
5. 正式 fixture 源目录（SoT）：
   `SessionReplayPlayer/shared/src/commonTest/resources/fixtures/v1/`
6. 设备生成（Full-only）：
   - `basic-view` / `pause-resume` / `privacy-edit-text`
7. 合成包（Recorder 尚未输出 Diff/Screenshot 前的契约覆盖）：
   - `full-then-diff` / `diff-recovery` / `diff-then-late-full` / `screenshot-only`
8. 设备场景脚手架（待真机 generate + promote）：
   - `recycler-scroll` — 长列表滚动 Full + scroll 事件
   - `screen-navigation` — MainActivity ↔ DetailActivity，`screenId` + 页面文案串联
9. promote 新鲜度校验（P1）：`summary.json` 含 `runId` / `generatedAtMs` / `deviceFingerprint` / `recorderVersion` / `replaySha256`；默认拒绝超过 `MaxAgeMinutes`（120）的 Downloads 残留，可用 `-ExpectedRunId` 精确匹配。

契约扩展：`minimumDiffFrames` / `minimumScreenshotFrames`、checkpoint `requiredFrameKind` / `requiredScreenId`。

生成新设备 fixture：

```powershell
cd AndroidSessionReplay
.\gradlew.bat :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=fun.abbas.replay.fixture.FixtureGenerationInstrumentedTest

cd scripts
.\promote-fixture.ps1 -Name recycler-scroll -Promote
.\promote-fixture.ps1 -Name screen-navigation -Promote
```

然后把 `recycler-scroll` / `screen-navigation` 加入 Player `CrossProjectFixtureTest` 期望列表。
