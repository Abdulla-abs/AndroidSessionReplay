# Android Recorder Compose 采集与隐私实施方案

状态：**已验证**
优先级：**已完成**
范围：Jetpack Compose 的显式结构化节点采集、`mask/unmask/block`、状态变化 Dirty Hint、传统 View 与 ComposeView 混合回放。
不包含：Compose 内部 `LayoutNode` 反射、未标记 Composable 的自动抓取、PixelCopy 截图、文件加密、上传与服务端权限。

### 验证记录（2026-09-09）

| 项 | 结果 |
|---|---|
| JVM | `ComposePrivacyPolicyUnitTest` + `PrivacyPolicyUnitTest` 通过 |
| Android instrumentation | `ReplayComposePrivacyInstrumentedTest` **2/2** 通过；`generateComposeControlsFixture` / `generateMixedViewComposeFixture` **1/1** 通过 |
| 设备 | TCL `ak30a5`，Android 9 / API 28 |
| 真机 fixture | `compose-controls`、`mixed-view-compose` 已 promote 并纳入 `CrossProjectFixtureTest` |
| Player 回归 | `:shared:jvmTest` + Desktop `composeControlsBlockedAndPublicAliasRenderInInspector` 通过 |

### 实施进度

| 步骤 | 状态 |
|---|---|
| 1. 纯 Kotlin 策略与模型边界 | 已完成 |
| 2. Registry 与 Modifier Node | 已完成 |
| 3. Window 合并与签名 | 已完成 |
| 4. 文本、输入和 Lazy list | 已完成（真机 instrumentation 通过） |
| 5. fixture、Player 与文档 | 已完成 |

本专项完成后，只能声明“Compose 显式结构化录制的隐私基线已通过”，不能据此声明截图像素脱敏、文件加密或端到端数据安全已经完成。

## 1. 目标

让使用 Jetpack Compose 的页面可以在不重跑业务逻辑的前提下，写入与传统 View 相同的 Replay Format v1 Full Snapshot：

- `Text`、`Button`、`TextField`、`LazyColumn` 和自定义容器可显式记录；
- Compose 节点可在同一 Replay 树中与 `ComposeView` 外的传统 View 共存；
- Compose 文本和输入框复用传统 View 已验证的 `Default/Mask/Unmask/Block` 语义；
- 密码输入无论配置或 Modifier 如何组合都不得记录明文；
- 无用户交互的 Compose state 更新可唤醒采样，但不在每次重组时写帧；
- Lazy list 滚动可记录结构状态与 scroll Dirty Hint；
- Player 不需要新增格式版本即可渲染和检查 Compose 节点。

本专项只录制已经发生的视觉状态，绝不重新执行 Compose state、ViewModel、网络请求或用户操作。

## 2. 设计边界

### 2.1 不使用内部 API

不得反射或依赖 Compose 内部 `LayoutNode`、slot table、recomposer 私有字段或未稳定的 semantics 内部实现。它们会随 Compose 版本变化，并可能绕过业务明确标记的隐私边界。

第一版采取 **显式 opt-in marker**：只有调用方添加 Replay Modifier 的 Composable 才会进入结构化树。未标记内容仍可在未来通过已脱敏的 Screenshot Frame 兜底，但截图采集和像素遮挡必须作为同一专项上线。

### 2.2 不创建全局 CompositionLocal

不要用隐式全局 `CompositionLocal` 寻找 Recorder。调用方将本次录制的 `ReplayComposeCaptureScope` 明确传给需要标记的界面或组件；这样依赖关系、录制边界与隐私模式在代码审查中可见。

`ReplayComposeCaptureHost` 只负责 session 生命周期的 `DisposableEffect` 清理，不保存业务状态。业务 state 仍由现有 ViewModel/StateFlow 拥有。

### 2.3 数据最小化

Compose Collector 只记录回放必需字段：稳定 ID、父 ID、节点类型、bounds、visibility、alpha、已脱敏文本、子顺序和资源引用。不得采集：

- raw `TextFieldValue`、selection、composition、键盘字符、剪贴板或 semantics 的未知 payload；
- 未明确允许的 testTag、contentDescription、业务 key 或调试日志；
- Bitmap、ImageBitmap、Painter 或网络数据。

## 3. 与现有 View 隐私能力的关系

权威语义由 [IMPLEMENTATION_VIEW_PRIVACY.md](IMPLEMENTATION_VIEW_PRIVACY.md) 定义。本专项必须复用：

- `ReplayPrivacyMode`：`Default`、`Mask`、`Unmask`、`Block`；
- password 强制脱敏；
- 固定占位符 `••••`，不得泄漏原始长度；
- `blocked` 节点格式、Player 渲染和 Inspector 行为；
- 采集前脱敏、签名仅基于脱敏输出、日志不含明文；
- 嵌套时最近的 `Mask/Unmask` 优先，祖先 `Block` 不可被后代解除。

Compose 不应重复实现另一份 `PrivacySanitizer`。应将纯 Kotlin 的策略核心抽为共享实现，或让 Compose adapter 调用同一策略入口；Android `View` 类型判断只能保留在 View adapter 中。

## 4. 对外 API

### 4.1 Capture scope

每次 Recorder session 创建一个 scope，并仅在 Recording/Paused 的有效 Window 生命周期内使用：

```kotlin
interface ReplayComposeCaptureScope {
    val isActive: Boolean

    fun markDirty(reason: ReplayComposeDirtyReason)
    fun unregister(key: String)
}
```

`key` 是应用提供的、会话内稳定且非敏感的结构标识。不能使用用户名、手机号、订单号、输入文本或 URL。Lazy item 必须使用业务稳定 ID，不得使用可见位置或随机 UUID。

### 4.2 标记 Modifier

Modifier 必须是普通的 `Modifier` factory / `Modifier.Node` 实现，不能写成 `@Composable fun Modifier...`：

```kotlin
fun Modifier.replayCapture(
    scope: ReplayComposeCaptureScope,
    key: String,
    parentKey: String? = null,
    kind: ReplayComposeNodeKind,
    privacy: ReplayPrivacyMode = ReplayPrivacyMode.Default,
    text: (() -> CharSequence?)? = null,
    inputKind: ReplayComposeInputKind = ReplayComposeInputKind.None,
): Modifier
```

建议节点类型：

```kotlin
enum class ReplayComposeNodeKind {
    Container, Text, Button, Input, Image, LazyList, Custom,
}

enum class ReplayComposeInputKind {
    None, PlainText, Password,
}
```

使用示例：

```kotlin
Text(
    text = uiState.publicAlias,
    modifier = Modifier.replayCapture(
        scope = replayScope,
        key = "profile-alias",
        parentKey = "profile-card",
        kind = ReplayComposeNodeKind.Text,
        privacy = ReplayPrivacyMode.Unmask,
        text = { uiState.publicAlias },
    ),
)

OutlinedTextField(
    value = uiState.password,
    onValueChange = onPasswordChanged,
    visualTransformation = PasswordVisualTransformation(),
    modifier = Modifier.replayCapture(
        scope = replayScope,
        key = "login-password",
        kind = ReplayComposeNodeKind.Input,
        inputKind = ReplayComposeInputKind.Password,
        text = { uiState.password }, // policy must never invoke this supplier
    ),
)
```

`text` supplier 只在策略明确允许明文时调用。Password、Mask、Block 和默认受保护 Input 必须在调用 supplier 前直接返回占位或 `null`，避免把敏感 `CharSequence` 复制成 `String`。

### 4.3 结构容器与 Block

调用方以显式 `parentKey` 表示回放层级。一个被 Block 的容器仍输出自身 `blocked` 占位节点，但不会注册或读取其子节点：

```kotlin
Box(
    modifier = Modifier.replayCapture(
        scope = replayScope,
        key = "payment-web-content",
        kind = ReplayComposeNodeKind.Container,
        privacy = ReplayPrivacyMode.Block,
    ),
) {
    // 此 subtree 不应添加可采集子 marker。
}
```

Registry 必须在父级 Block 时拒绝子节点注册和任何 text supplier 调用；仅依赖调用方“不写子 marker”并不安全。

### 4.4 Lazy list

```kotlin
fun Modifier.replayLazyListCapture(
    scope: ReplayComposeCaptureScope,
    key: String,
    parentKey: String? = null,
    state: LazyListState,
    privacy: ReplayPrivacyMode = ReplayPrivacyMode.Default,
): Modifier
```

- 每个 `items`/`itemsIndexed` 使用稳定 `key`；
- 可见 item 使用 `"$listKey/item/$stableId"` 作为 Replay key；
- 不把 index 作为稳定 ID；
- `LazyListState` 只用于读取可见项和触发 Dirty Hint，不能由 Recorder 修改；
- 通过局部、可取消的 `LaunchedEffect(scope, state)` 收集 `snapshotFlow`，在 Host dispose 时自动取消；
- 滚动事件 payload 只包含允许的位移/位置，不包含 item 文本。

## 5. 采集架构

```text
Composable + replayCapture Modifier
          │ bounds / kind / privacy / optional text supplier
          ▼
ReplayComposeRegistry（每个 Recorder session）
          │ sanitized Compose nodes + Dirty Hint
          ▼
WindowCaptureSession
          │ OnPreDraw 统一确认 / Full Snapshot
          ▼
ViewTreeCapture + ComposeTreeCapture
          ▼
ReplayNode tree → writer queue → .replay
```

### 5.1 Registry

`ReplayComposeRegistry` 在主线程维护会话内结构映射：

- `key → stable ReplayNode id`；
- `key → parentKey`；
- 最新 `boundsInWindow`、visibility、alpha、kind、隐私声明；
- 可选 text supplier，仅在安全策略允许时求值；
- 注册次序，用于稳定 children 顺序；
- dirty revision 与原因计数。

同 key 被不同节点同时注册、parentKey 不存在、父子环、跨 Window 注册或不安全 key 都必须产生内容无关的诊断并拒绝该节点，而不是猜测修复。

### 5.2 Bounds 与坐标

Modifier Node 使用 `onGloballyPositioned` / LayoutCoordinates 的公开 API 获取 `boundsInWindow()`。`ComposeTreeCapture` 将其转换为当前 Replay screen 的 source 坐标：

```text
composeBoundsInWindow - decorViewOriginInWindow = ReplayNode bounds
```

要求：

- 只接受有限 bounds；
- 右边界不得小于左边界，底边界不得小于顶边界；
- 已 detach、未 placement 或零面积节点不作为可见内容输出；
- 屏幕旋转、Window 变更、ComposeView 重建后建立新的 capture 基线并写 Full Snapshot。

### 5.3 合并传统 View 与 Compose

`ComposeView` 在 View 树中仍保留一个普通容器节点。它的 Compose 节点应挂到该容器的 Replay node ID 下：

```text
View root
└── ComposeView (container)
    ├── Compose Text
    ├── Compose Input
    └── Compose LazyList
```

不能为 Compose 另起一个不关联 Window 的树。一个 Window 有多个 ComposeView 时，每个 registry 绑定自己的 host View，节点只能挂到对应 ComposeView。

### 5.4 采样与 Dirty Hint

Compose 的重组、layout callback、文本变化和 LazyList 滚动只能标记 Dirty，不直接写 frame：

1. Modifier/registry 更新 node revision，并调用 `markDirty(...)`；
2. `WindowCaptureSession` 在现有采样间隔和 `OnPreDraw` 中统一比较 View + Compose 的脱敏签名；
3. 签名变化或周期性 Full 到期时才捕获；
4. writer queue 满时沿用当前有界队列与丢弃策略，绝不因 Compose 增加无界任务。

不得在每次 recomposition 进行 JSON、哈希大文本、文件 I/O、截图、网络调用或单独协程写盘。

## 6. Compose 隐私决策

### 6.1 默认规则

| Compose 类型 | 默认输出 |
|---|---|
| `Text` / `Button` | 记录显式提供的文本 |
| Plain `TextField` / `OutlinedTextField` | `text = null` |
| Password TextField | 固定 `••••` |
| Image / Icon | 只记录结构，不记录像素资源 |
| 未标记 Composable | 不记录 |

`inputKind = Password` 优先于 `privacy = Unmask`。调用方即使错误提供 password text supplier，也不能触发其读取。

### 6.2 继承

registry 在 snapshot 时解析显式 parentKey 链：

1. 任一祖先为 Block：只输出该祖先 blocked node，后代不读取、不输出；
2. 最近的 Mask/Unmask 覆盖更远祖先；
3. 无显式设置时使用 Default；
4. Password 最终覆盖为固定脱敏。

隐私模式改变必须触发 Dirty Hint 和新的 Full Snapshot。原文在 Mask 后变化而输出仍相同，不得只因原文变化产生新帧。

### 6.3 自定义 Composable

自定义控件必须显式选择：

- `Custom + Default`：仅结构；
- `Custom + Mask`：固定占位文本或无文本；
- `Custom + Block`：占位节点；
- 对可能展示敏感画布/图片的 custom content，当前必须 Block，直到截图像素遮挡专项完成。

## 7. Replay Format 与 Player

本专项保持：

```text
format = android-session-replay
version = 1
```

Compose 节点映射为现有开放式 Node `type`，推荐输出：

```text
container, text, button, editText, image, recyclerView, view, blocked
```

不新增 Compose 专属字段、原始 semantics dump、Modifier 名称或隐私审计文本。`screenId`、节点层级、bounds、text 和 blocked 语义均沿用 v1。

Player 可以把 Compose `text/button/editText/recyclerView` 与传统同类节点统一渲染；Inspector 不应显示来源于 App 的 capture key。若未来需要诊断来源，可新增可安全忽略的可选字段并单独评审。

## 8. 实施顺序

### 步骤 1：纯 Kotlin 策略与模型边界

- 从现有 View 隐私实现抽出不依赖 `android.view.View` 的文本/模式决策核心；
- 定义 Compose node kind、input kind、dirty reason、稳定 key 校验；
- 为 resolver 编写 JVM 单元测试，确保 View 与 Compose 对同一模式得到相同输出。

### 步骤 2：Registry 与 Modifier Node

- 新建 `ReplayComposeRegistry`、`ReplayComposeCaptureScope`；
- 用公开 Modifier Node/布局回调注册、更新和解除节点；
- 通过 `DisposableEffect` 处理 host/session 销毁；
- 实现 parentKey 树校验、Block 短路和稳定 ID 分配。

### 步骤 3：Window 合并与签名

- 将 Compose registry 绑定到对应 ComposeView；
- 在 `WindowCaptureSession` 中合并 View + Compose 脱敏签名；
- 在 Full Snapshot 中把 Compose nodes 挂入 ComposeView；
- 覆盖 Activity、旋转、ComposeView 重建和 session stop 后清理。

### 步骤 4：文本、输入和 Lazy list

- 实现 Text/Button/TextField 标记；
- 验证默认 TextField、Password、Mask/Unmask/Block；
- 实现 `LazyListState` Dirty Hint 与稳定 item key；
- 验证无交互 state 更新和滚动都被采样器确认。

### 步骤 5：fixture、Player 与文档

- 新增真机 `compose-controls` 与 `mixed-view-compose` fixture；
- 通过 promote 提交到 Player 的 v1 fixture 目录；
- 新增 Desktop UI 用例：选择 Compose 节点、检查器、blocked、首帧非零时间戳；
- 更新格式、兼容性、Recorder 实施文档和路线图。

## 9. 测试计划

### 9.1 JVM 单元测试

- Compose Text、Input、Password 的默认/Mask/Unmask 输出；
- password supplier 在所有模式下均不被调用；
- Mask 输出不泄漏长度，原文变化不改变脱敏签名；
- Block 祖先阻止后代注册、文本读取和 children 输出；
- parentKey 缺失、环、重复 key、跨 host key 被拒绝；
- Lazy item key 稳定，重组不生成新 node ID；
- registry stop 后不保留 Composable、LayoutCoordinates 或 Activity 引用。

### 9.2 Android instrumentation

新增 `ReplayComposePrivacyInstrumentedTest`，使用真实 ComposeView：

- Text、Button、普通 TextField、Password TextField；
- 父级 Mask + 子级 Unmask；
- 父级 Block 和秘密子节点；
- View root + ComposeView 混合层级；
- `mutableStateOf` 改变文本但没有触摸事件；
- LazyColumn 滚动、recomposition 和稳定 key；
- stop 后输出文件完整性校验及原文扫描；
- 旋转或 ComposeView 重建后写入可恢复 Full Snapshot。

### 9.3 Fixture 契约

```text
fixtures/v1/compose-controls/
├── compose-controls.replay
├── manifest.json
└── expected.json

fixtures/v1/mixed-view-compose/
├── mixed-view-compose.replay
├── manifest.json
└── expected.json
```

`compose-controls` 至少断言：

- Text/Button/TextField/LazyList 节点存在；
- 普通 Input 明文、密码明文和 Block 子树秘密标记不出现在 replay bytes 或解码模型；
- public Unmask 文本存在；
- blocked 节点具有有限非零 bounds、空 text/resource/children；
- 无用户事件的状态改变后存在新的 Full Snapshot；
- timestamps 非递减且格式校验通过。

`mixed-view-compose` 必须断言 Compose 节点位于 ComposeView 容器下，而不是独立根节点。

### 9.4 回归命令

```powershell
cd AndroidSessionReplay
.\gradlew.bat :app:testDebugUnitTest --no-daemon
.\gradlew.bat :app:compileDebugAndroidTestKotlin --no-daemon
.\gradlew.bat :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=fun.abbas.replay.recorder.ReplayComposePrivacyInstrumentedTest" --no-daemon

cd ..\SessionReplayPlayer
.\gradlew.bat :shared:jvmTest :desktopApp:test --no-daemon
```

真机 fixture 生成完成后，使用现有 `promote-fixture.ps1` 的 freshness/SHA-256 校验提升正式资源。合成 fixture 不能替代 Compose 真机验证。

## 10. 验收标准

以下全部满足才可标记专项完成：

- API 不依赖 Compose 内部反射、全局 CompositionLocal 或未标记节点扫描；
- Text、Button、TextField、Password、LazyColumn 和自定义 Block 容器在真机上可录制；
- Compose 与传统 View 在同一 Replay 树中有正确父子关系；
- Compose 隐私语义与传统 View 一致，Password 不能被 Unmask；
- 所有受保护路径在读取 `CharSequence.toString()` 前完成策略分支；
- Block 不读取后代、不输出后代，且保留安全占位 bounds；
- 无交互 state 更新与 Lazy scroll 都可被 `OnPreDraw` 采样确认；
- 没有无限队列、每次重组写盘或对 Composable/Activity 的持久引用；
- 真机 fixture、`:shared:jvmTest`、`:desktopApp:test` 与专项 instrumentation 全部通过；
- 文档明确 Compose 结构化采集不等同于截图、加密或上传安全能力。

## 11. 后续专项

完成 Compose 后，按以下顺序继续：

1. PixelCopy/Screenshot Frame 与像素级 Mask/Block；
2. Dialog、Popup、多 Window 和独立 ComposeView 跟踪；
3. Replay 文件静态加密、密钥管理和导出授权；
4. 数据保留/删除、分片上传、失败重试和服务端访问控制。

截图能力必须与其像素脱敏实现同时上线。
