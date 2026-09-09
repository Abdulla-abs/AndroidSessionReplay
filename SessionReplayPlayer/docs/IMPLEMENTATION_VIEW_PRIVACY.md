# Android Recorder View 隐私控制实施方案

状态：**已验证**
优先级：**已完成**
范围：传统 Android View 的采集前脱敏、`mask/unmask/block` API、格式契约与跨项目验证。
不包含：Compose Modifier、真实截图采集、Replay 文件加密、上传与服务端权限。

### 验证记录（2026-09-09）

| 项 | 结果 |
|---|---|
| JVM | `PrivacyPolicyUnitTest` **13/13** 通过 |
| Android instrumentation | `ReplayPrivacyInstrumentedTest` **2/2** 通过；`generatePrivacyControlsFixture` **1/1** 通过 |
| 设备 | TCL `ak30a5`，Android 9 / API 28 |
| 真机 fixture | `privacy-controls` 已 promote；4 frames、7 events、19,449 bytes，SHA-256 `5ba292b0f951…` |
| Player 回归 | `:shared:jvmTest :desktopApp:test` 通过；含真机 `privacy-controls` 与 Blocked Inspector UI 用例 |

真机 fixture 首个 Full Snapshot 的时间戳为 21ms。Desktop UI 用例已覆盖“加载后 t=0 状态为空时步进到首帧”的真实文件行为。

## 1. 目标

在敏感内容进入 Recorder buffer、日志或 `.replay` 文件之前完成脱敏，并把现有的内部实现整理成可供接入方稳定使用、可自动验证的隐私能力：

- 密码输入框始终脱敏，不能被 `unmask` 覆盖；
- 普通 `EditText` 默认不记录文本；
- 支持 View 级和 ViewGroup 子树级 `mask/unmask/block`；
- `block` 不再删除布局位置，而是输出不含内容的占位节点；
- 不把敏感文本、图片资源引用或原始输入写入 frame、event、日志和异常消息；
- Android 生成隐私 fixture，Windows Player 自动验证和显示占位节点；
- 保持 Replay Format v1 向后兼容。

本专项完成后，只能声明“传统 View 结构化录制的隐私基线已通过”，不能据此声明 Compose、截图或端到端数据安全已经完成。

## 2. 实施结果与剩余边界

已完成：

- 公共 `ReplayPrivacyMode` / `ReplayPrivacy` API，支持 Java `@JvmStatic` 与 Kotlin 扩展；
- 只读写 `R.id.replay_privacy_mode` keyed tag，通用 `view.tag` 不再参与隐私决策；
- `PrivacyPolicyResolver` 和 `PrivacySanitizer` 统一驱动 ViewTreeCapture 与 ViewTreeSignature；
- password、Mask 和默认受保护 EditText 在读取 `CharSequence.toString()` 前完成分支，避免额外复制原文；
- `Block` 输出保留几何与层级位置的 `type = blocked` 占位节点，不遍历其子树；
- Desktop Player 对 blocked 节点进行裁剪后的中性斜线渲染，Inspector 仅显示安全摘要和几何信息；
- 真机 `privacy-controls` fixture 覆盖默认输入框、密码、继承 Mask、显式 Unmask、Block 占位和业务 tag 冲突；
- promote 契约验证每个 blocked 节点的空文本、空资源、空 children 和有限非零 bounds。

仍不在本专项范围：

- Recorder 尚未生成真实 Screenshot Frame；PixelCopy/截图进入资源前的像素遮挡必须作为独立专项实现；
- `contentDescription` 当前没有进入 v1 Recorder Node；未来若采集该字段，必须复用本隐私决策；
- Compose、文件加密、上传、服务端权限和保留/删除策略仍待后续专项。

## 3. 安全原则

1. **采集前脱敏**：原始敏感内容不得先进入 buffer，再依赖 Writer 或 Player 清理。
2. **默认拒绝**：无法确定是否安全时按 mask/block 处理，不按 unmask 处理。
3. **密码不可解封**：任何配置、父节点模式或 API 都不能让密码明文进入 Replay。
4. **占位保形**：block 隐藏内容，但保留区域的 bounds、visibility 和层级位置。
5. **单一决策器**：View 树、签名计算、未来的截图遮挡和资源采集使用同一隐私解析结果。
6. **不在下游补救**：Player 遮挡只能用于显示，不能作为防止敏感数据落盘的安全边界。
7. **无敏感诊断信息**：错误和日志可以包含节点 ID、类型和模式，不能包含原始文本或图片字节。

## 4. 行为契约

### 4.1 默认策略

| View 类型 | 默认行为 |
|---|---|
| 密码 `EditText` | 始终输出固定占位文本 `••••` |
| 普通 `EditText` | `text = null` |
| 普通 `TextView/Button` | 保留文本 |
| `ImageView` | 当前不采集像素资源；保留结构节点 |
| 未知 View | 只采集已有结构字段，不推断业务内容 |

固定占位符不能根据原文长度变化，避免泄漏密码长度。密码判断继续覆盖：

- `PasswordTransformationMethod`；
- text password；
- web password；
- visible password；
- number password。

### 4.2 模式语义

```kotlin
enum class ReplayPrivacyMode {
    Default,
    Mask,
    Unmask,
    Block,
}
```

- `Default`：使用 Recorder 默认策略；
- `Mask`：保留节点结构，对该节点或子树中的文本使用固定占位/空值，不保留图片资源；
- `Unmask`：允许记录非密码文本；密码仍然强制 mask；
- `Block`：把目标 View 输出为一个不含内容的占位节点，并停止遍历其子树。

### 4.3 子树继承和优先级

隐私解析必须确定且可测试：

1. 祖先为 `Block` 时，后代不会被访问，后代设置不能解除 block；
2. 否则，从当前节点向根查找最近的显式 `Mask/Unmask`，最近设置生效；
3. 当前节点显式设置优先于父节点继承值；
4. 没有显式设置时使用 `Default`；
5. 最终若节点是密码输入框，无条件提升为密码 mask。

示例：

```text
root(Default)
└── accountCard(Mask)
    ├── accountName(inherit Mask)
    ├── publicAlias(Unmask)
    └── password(Unmask requested → password Mask)
```

### 4.4 Block 占位节点

`Block` 不能继续表现为“节点不存在”。建议输出：

```json
{
  "id": 42,
  "parentId": 10,
  "type": "blocked",
  "left": 20,
  "top": 300,
  "right": 1060,
  "bottom": 700,
  "visibility": "visible",
  "alpha": 1.0,
  "children": []
}
```

约束：

- 保留稳定 ID、父节点、bounds、visibility、alpha 和父节点中的子节点顺序；
- 强制 `text = null`、`resourceId = null`、`children = []`；
- 不访问被 block 子树中的文本、contentDescription 或资源；
- Player 将 `type = blocked` 渲染为中性占位矩形，不显示真实控件类型；
- Inspector 只显示 `Blocked content`、节点 ID 和几何信息。

Replay Format v1 已允许非空的开放式 Node `type`，所以 `blocked` 不需要提升主版本，也不增加新字段。实施时需在 `REPLAY_FORMAT_V1.md` 中补充该保留语义，并新增兼容性 fixture。

### 4.5 Mask 输出规则

- 密码输入框始终写入固定 `••••`，不保留原始长度；
- 显式 `Mask` 的非空 TextView 使用固定 `••••`；
- 默认受保护的普通 EditText 保持 `text = null`，兼容现有 fixture；
- 空文本可以保持 `null` 或空字符串，但同一 View 类型必须稳定，避免产生无意义帧变化；
- mask 后的文本必须参与 ViewTreeSignature，原文变化但脱敏结果不变时不应仅因原文变化产生新帧；
- 任何受 mask/block 保护的节点都不得携带 `resourceId`。

### 4.6 Event、日志和错误

- touch/click/scroll 只记录坐标、动作和允许列表中的结构信息；
- 不新增键盘字符、输入值、剪贴板文本或 View 文本到 event payload；
- 隐私诊断事件如确有需要，只允许包含模式、节点 ID 和控件类别；
- 日志和异常不得拼接 `view.text`、contentDescription、Base64 数据或资源摘要前的原始内容。

## 5. 公共 API

把隐私 API 移到稳定的 `recorder.api` 包，业务方不应依赖 `capture` 内部实现：

```kotlin
enum class ReplayPrivacyMode {
    Default,
    Mask,
    Unmask,
    Block,
}

object ReplayPrivacy {
    @JvmStatic
    fun set(view: View, mode: ReplayPrivacyMode)

    @JvmStatic
    fun clear(view: View)
}
```

可补充 Kotlin 扩展，但不能只提供扩展，以便 Java 项目调用：

```kotlin
fun View.setReplayPrivacy(mode: ReplayPrivacyMode) = ReplayPrivacy.set(this, mode)
```

实现要求：

- 只读写 `R.id.replay_privacy_mode` keyed tag；
- 删除对通用 `view.tag` 的回退读取；
- 非法 tag 值按 `Default` 处理并输出不含内容的诊断；
- `clear()` 使用 `setTag(key, null)` 恢复继承/默认策略；
- API 调用不修改 View 的可见性、文本、布局或业务行为。

示例：

```kotlin
ReplayPrivacy.set(profileCard, ReplayPrivacyMode.Mask)
ReplayPrivacy.set(publicNickname, ReplayPrivacyMode.Unmask)
ReplayPrivacy.set(paymentWebView, ReplayPrivacyMode.Block)
```

## 6. 组件调整

### 6.1 `PrivacyPolicyResolver`

把模式读取、继承、密码强制规则从 `PrivacyMask` 中拆出：

```kotlin
data class ResolvedPrivacy(
    val mode: ReplayPrivacyMode,
    val isPassword: Boolean,
)

class PrivacyPolicyResolver {
    fun resolve(view: View, inherited: ReplayPrivacyMode): ResolvedPrivacy
}
```

遍历时显式传递已解析的父级模式，避免每个节点重复向上查找：

```kotlin
walk(view, parentId, inheritedPrivacy, nodes)
```

### 6.2 `PrivacySanitizer`

统一输出安全字段：

```kotlin
data class SanitizedNodeContent(
    val type: String,
    val text: String?,
    val resourceId: String?,
    val traverseChildren: Boolean,
)
```

`ViewTreeCapture` 和 `ViewTreeSignature` 都必须使用 Sanitizer 的结果，不能各自实现一套隐私分支。

### 6.3 `ViewTreeCapture`

调整遍历：

1. 解析当前节点有效模式；
2. 读取必要的几何和显示字段；
3. 生成已脱敏内容；
4. Block 时写占位节点并返回；
5. 非 Block 时按子节点顺序继续遍历；
6. 父节点 `children` 必须与最终输出节点一致。

不得先读取整个子树内容再决定 block。

### 6.4 `ViewTreeSignature`

签名必须基于将要落盘的脱敏表示：

- Block 子树只计算占位节点字段，不扫描后代；
- Mask 节点只计算占位文本，不计算原文；
- 隐私模式变化必须使签名变化并触发新 Full Snapshot；
- 被 mask 的原文变化但脱敏结果不变时，签名保持不变。

这样既防止原文经哈希侧信道进入内部状态，也避免敏感输入每次变化触发无价值采样。

### 6.5 Player

Player 对 `type = blocked` 增加最小支持：

- 使用统一的中性填充和斜线/锁形提示；
- 不尝试加载图片资源；
- 不显示被遮挡的真实节点类型、文本或子节点数量；
- 缩放、选择、高亮和 Inspector 不得改变其 bounds。

未知旧 Player 仍可把 `blocked` 当普通未知节点绘制，因此格式保持可降级读取。

## 7. 截图安全边界

Recorder 当前尚未生成真实 Screenshot Frame。本专项不实现 PixelCopy，但必须冻结以下上线门槛：

- 在像素级遮挡实现并通过测试前，Recorder 不得开启真实 Screenshot Frame 输出；
- 未来截图流水线必须在压缩、Base64、哈希和加入 `ReplayResource` 之前遮挡敏感区域；
- 遮挡区域来自与结构化采集相同的 `PrivacyPolicyResolver`；
- Block 使用不透明填充，不能只降低 alpha 或依赖 Player 覆盖；
- 截图遮挡失败时丢弃该截图帧，不能降级写入原图；
- 原始 Bitmap 不进入 buffer、磁盘缓存、日志或重试队列。

截图隐私应单独建立 `IMPLEMENTATION_SCREENSHOT_PRIVACY.md`，并以真实 PixelCopy fixture 验收。

## 8. 格式与兼容性

本专项保持：

```text
format = android-session-replay
version = 1
```

不新增 Replay Node 字段，仅新增约定的开放式类型值 `blocked`。需要同步：

- `REPLAY_FORMAT_V1.md`：补充 blocked 节点语义；
- `FORMAT_COMPATIBILITY.md`：补充旧 Player 的降级行为；
- Recorder 和 Player Validator：确认 `blocked` 满足普通节点结构校验；
- 当前帧 JSON 导出：只导出占位节点，不产生额外隐私元数据。

如果未来需要在格式中表达 mask 原因、策略来源或审计标签，应新增可选字段并单独评审；不得在 v1 中复用现有字段表达不同含义。

## 9. 实施顺序

### 步骤 1：冻结测试和 API

- 新增 `ReplayPrivacyMode` 与 `ReplayPrivacy` 公共 API；
- 移除通用 `view.tag` 回退；
- 为默认、继承、覆盖和密码强制规则建立测试。

### 步骤 2：统一隐私决策

- 引入 `PrivacyPolicyResolver` 和 `PrivacySanitizer`；
- `ViewTreeCapture` 与 `ViewTreeSignature` 共用解析结果；
- 保证脱敏发生在提交 writer task 之前。

### 步骤 3：实现 Block 占位

- 输出 `type = blocked` 的稳定节点；
- 保留父子关系中的占位位置；
- 停止遍历 block 子树；
- 验证隐私模式动态切换后的 frame 正确。

### 步骤 4：Player 支持

- 增加 blocked 占位渲染；
- Inspector 隐藏内容细节；
- 增加 Compose Desktop UI 测试。

### 步骤 5：真机 fixture 与跨项目回归

- Android 真机生成 `privacy-controls.replay`；
- promote 到 Player 的 v1 fixture 目录；
- 更新 Runner allowlist 和 expected 契约；
- 扫描 Replay 原文，确认秘密标记完全不存在；
- 执行 Recorder JVM、Android instrumentation、shared 和 desktop UI 回归。

### 步骤 6：文档与示例

- 在 Recorder 示例页面展示三种模式；
- 更新接入说明和格式文档；
- 记录设备、API、测试命令和结果；
- 验证通过后把本文状态改为“已验证”。

## 10. 测试计划

### 10.1 JVM/本地单元测试

若 View 相关测试需要 Android Runtime，使用现有 Android 单元测试能力或将纯策略部分保持为无 Android 依赖的可测试函数。至少覆盖：

- 默认普通 TextView 保留文本；
- 默认 EditText 不保留文本；
- 所有密码 inputType 和 PasswordTransformationMethod 都固定 mask；
- `Unmask` 可以开放普通 EditText，但不能开放密码；
- `Mask` 不泄漏原始长度；
- 父级 Mask 被子级 Unmask 覆盖；
- 父级 Block 不能被子级 Unmask 覆盖；
- `clear()` 恢复继承策略；
- 普通 `view.tag = "unmask"` 不改变隐私行为；
- 日志/错误不包含测试秘密字符串。

### 10.2 Android instrumentation

新增 `ReplayPrivacyInstrumentedTest`，至少覆盖：

- 真实 View 树中的 TextView/EditText/password；
- ViewGroup Mask 继承；
- 嵌套 Unmask 覆盖；
- Block 节点 bounds 与真实 View bounds 一致；
- Block 子树节点 ID、文本和资源引用均不存在；
- 录制过程中从 Default 切换到 Block 能产生安全的新状态；
- 脱敏设置不改变真实 View 的 text、visibility、尺寸和点击行为；
- stop 后文件通过完整性校验。

### 10.3 Fixture 契约

新增：

```text
fixtures/v1/privacy-controls/
├── privacy-controls.replay
├── manifest.json
└── expected.json
```

测试页面应使用不可误判的秘密标记，例如：

```text
SECRET_EDIT_TEXT_9F31
SECRET_PASSWORD_7A22
SECRET_BLOCKED_CHILD_4C18
```

`expected.json` 至少断言：

- 文件全文不包含三个秘密标记；
- 存在普通 EditText 且 `text == null`；
- 存在密码节点且文本等于固定占位；
- 存在显式 Unmask 的公开文本；
- 存在一个 `blocked` 节点且 bounds 非零；
- blocked 节点没有 children、text 和 resourceId；
- Replay 通过格式、时间戳、树拓扑和完整性校验。

### 10.4 Player UI 测试

- blocked 节点显示占位样式；
- 点击占位节点时 Inspector 不显示隐藏内容；
- 时间轴拖动前后占位 bounds 稳定；
- 当前帧 JSON 导出不包含秘密标记；
- 旧的 `privacy-edit-text` fixture 继续通过。

### 10.5 建议回归命令

```powershell
cd AndroidSessionReplay
.\gradlew.bat :app:testDebugUnitTest --no-daemon
.\gradlew.bat :app:compileDebugAndroidTestKotlin --no-daemon
.\gradlew.bat :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=fun.abbas.replay.recorder.ReplayPrivacyInstrumentedTest" --no-daemon

cd ..\SessionReplayPlayer
.\gradlew.bat :shared:jvmTest :desktopApp:test --no-daemon
```

真机验证记录必须包含设备型号、Android/API 版本、用例数量和结果。合成 fixture 不能替代 Android 真机隐私验证。

## 11. 验收标准

以下条件全部满足才可把专项标记为完成：

- 密码和默认 EditText 的原始内容不会出现在内存 buffer 的可序列化模型或 `.replay` 文件中；
- `mask/unmask/block` 具有公开、稳定且 Java/Kotlin 可调用的 API；
- 密码不能通过任何 Unmask 组合写入明文；
- Block 保留准确区域和父节点顺序，但不保留子树内容与资源引用；
- ViewTreeCapture 和 ViewTreeSignature 使用同一隐私决策；
- 通用 `view.tag` 不再影响隐私行为；
- Player 能安全显示和检查 blocked 占位；
- fixture 中的秘密标记在 Replay JSON、导出 JSON和日志中均不存在；
- Recorder JVM/专项 instrumentation、`:shared:jvmTest` 和 `:desktopApp:test` 全部通过；
- Replay Format v1 和兼容性文档已同步；
- 不把本次结果描述为 Compose、截图、加密或上传隐私已经完成。

## 12. 后续专项

建议按以下顺序继续：

1. Compose 隐私 Modifier 与语义采集；
2. PixelCopy/截图采集前像素遮挡；
3. Replay 文件静态加密与密钥管理；
4. 导出授权、保留与删除策略；
5. 分片上传、重试和服务端访问控制。

其中截图能力必须与截图隐私同时上线，不能先采集原始截图再补遮挡。
