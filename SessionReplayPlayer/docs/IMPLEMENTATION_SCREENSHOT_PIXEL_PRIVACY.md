# PixelCopy Screenshot Frame 与像素级隐私实施方案

状态：**暂缓实施**

优先级：**暂缓，不阻塞后续非截图能力**

前置能力：Replay Format v1、Player Screenshot/Resource 解码与渲染、View 隐私、Compose 结构化采集与隐私、文件大小限制均已完成。

> 决策（2026-09-09）：截图关键帧会显著增加 Replay 文件体积、编码开销和内存压力，当前阶段继续以结构化 View/Compose Replay 为主。本方案保留，待产品确实需要 Canvas/复杂视觉兜底并完成独立截图预算设计后恢复；暂缓不代表已完成截图或像素级隐私验收。

## 1. 目标

让 Android Recorder 在不破坏现有结构化回放的前提下，按低频关键帧采集 Activity Window 的真实像素，生成 Replay Format v1 已定义的：

- `ScreenshotFrame`
- PNG `ReplayResource`
- 与结构化节点一致的时间戳和坐标元数据

截图进入压缩、队列、日志和 `.replay` 文件之前，必须对 View 与 Compose 的有效 `Mask`、`Block` 和密码输入区域执行不可逆的像素覆盖。

本专项完成后可以声明：

- Recorder 能生成 Player 可渲染的 Screenshot Frame；
- 已标记或默认受保护的区域不会以原始像素进入 Replay 数据；
- Canvas、复杂动画和部分无法结构化表达的内容有低频视觉兜底。

不能据此声明：

- 文件已经加密或具备未授权访问控制；
- Dialog、Popup、跨进程 Window 或系统界面已完整采集；
- 已完成持续录制性能、内存或丢帧验收；
- 未标记的普通图片会被自动识别为敏感内容。

## 2. 为什么截图与像素脱敏必须作为同一专项

现有链路已经完成结构化 View/Compose 隐私，但仍存在一个明确的产品与安全缺口：

1. v1 格式和 Windows Player 已支持 `screenshot` frame、图片资源、SHA-256、按需解码和 Screenshot base 开关。
2. Android Writer 已有 `ReplayResource` 模型和资源大小校验，但 Recorder 没有生成资源与 Screenshot Frame 的路径。
3. 只靠结构化节点无法还原 Canvas、自定义绘制、Surface 内容和复杂视觉效果。
4. 如果独立增加 PixelCopy 而不先复用 View/Compose 隐私策略，截图像素会绕过已经验证的文本脱敏。

因此“截图采集”和“像素级 Mask/Block”必须作为同一交付项，不允许先合入未脱敏截图。

## 3. 安全不变量

以下规则是实现门槛，不是优化项：

- PixelCopy 成功返回的原始 `Bitmap` 只能存在于截图工作线程的短生命周期内。
- 原始 Bitmap 不得进入 `RecorderTask`、`RecordingSessionBuffer`、日志、异常文本或磁盘。
- 必须先在原始分辨率上使用完全不透明、与内容无关的固定颜色覆盖隐私区域，再缩放和编码。
- 禁止使用模糊、马赛克或半透明遮罩；它们可能保留可辨识信息。
- 密码区域即使显式配置为 `Unmask`，也必须覆盖。
- `Block` 覆盖整个被阻止子树的根 bounds；不得遍历或采集其子节点来决定截图内容。
- `Mask` 覆盖有效 Mask 节点的完整 bounds。祖先 Mask 已覆盖时可去除被完全包含的子矩形。
- 默认受保护的 `EditText` 与 Compose 普通输入按现有 `maskEditTextContent` 策略覆盖。
- 隐私区域无效、坐标不可验证、Window 已失效或录制 generation 不匹配时，丢弃截图，不允许“尽量保存未遮罩图片”。
- 编码和哈希完成后，在 `finally` 中清空并回收原始与中间 Bitmap 引用。

允许原始像素在 PixelCopy 目标 Bitmap 中短暂存在，这是平台截图 API 的必要边界；安全承诺从“不离开专用截图工作线程且立即覆盖”开始。

## 4. 公共配置

在 `ReplayRecorderConfig` 增加：

```kotlin
val screenshotCaptureEnabled: Boolean = false
val screenshotIntervalMs: Long = 2_000L
val screenshotMaxDimensionPx: Int = 1_080
val screenshotRedactionColor: Int = 0xFF6B7280.toInt()
```

约束：

- 默认关闭，避免现有接入方在未评估文件体积与截图数据范围时自动扩大采集面。
- `screenshotIntervalMs > 0`。
- `screenshotMaxDimensionPx > 0`，且缩放后像素数不得超过 v1 Player 默认的约 8.3M 像素限制。
- 遮罩颜色必须保持 alpha 为 `0xFF`；若传入透明色，配置构造直接失败。
- MVP 固定输出 `image/png`，暂不开放 JPEG/WebP，避免质量参数和不同系统编码器造成不稳定契约。

fixture 和示例 App 必须显式开启截图；普通 Recorder 行为保持向后兼容。

## 5. 数据模型与 Writer 扩展

### 5.1 Recorder 模型

在 Android Writer 模型增加与 v1 规范完全一致的类型：

```kotlin
@Serializable
@SerialName("screenshot")
data class ScreenshotFrame(
    override val timestampMs: Long,
    val resourceId: String,
    val sourceWidthPx: Int,
    val sourceHeightPx: Int,
) : ReplayFrame
```

不得增加 v1 未定义的图片质量、裁剪或隐私字段。未来需要扩展时先更新格式 ADR。

### 5.2 队列任务

`RecorderTask` 增加非关键任务：

```kotlin
data class Screenshot(
    val timestampMs: Long,
    val resource: ReplayResource,
    override val critical: Boolean = false,
) : RecorderTask
```

任务中只允许出现已经脱敏、编码和哈希完成的资源。Bitmap 不得跨过该边界。

截图队列满时按普通 sample 丢弃，不得挤掉生命周期事件、首帧、恢复 Full Snapshot 或停止任务。

### 5.3 原子预算提交

资源和引用它的 Screenshot Frame 必须作为一个事务接受或拒绝：

```text
已脱敏 PNG
    → 构造 ReplayResource + ScreenshotFrame
    → 一次计算两者 JSON 增量及逗号开销
    → 同时加入 resources / frames，或两者都不加入
```

在 `ReplayEncodedSizeBudget` 增加 `tryAppendScreenshotPair`，在 `RecordingSessionBuffer` 增加 `tryAddScreenshot`。禁止先追加资源再追加 frame，因为第二步超限会留下无引用资源；也禁止先追加 frame 再追加资源，因为会生成悬空引用。

截图对超出 `maxFileBytes` 时：

- 丢弃该截图对；
- 触发现有 `RecordingStopReason.FileSizeLimit` 自动停止；
- 已接受的 Full Snapshot、事件和截图保持有效；
- 最终 stop event 仍使用现有 headroom 保证。

### 5.4 资源标识

使用不可包含用户内容的稳定格式，例如：

```text
screenshot-<recordingGeneration>-<sequence>
```

资源字段：

- `type = "image"`
- `mimeType = "image/png"`
- `width/height` 为最终 PNG 实际尺寸
- `byteSize` 为 PNG 字节数组长度
- `sha256` 为小写 SHA-256
- `data` 为 Base64

不根据像素摘要做跨帧去重。是否去重留到完成真机容量测量后评估，避免额外持有原图或内容指纹索引。

## 6. 采集组件

新增建议结构：

```text
recorder/capture/screenshot/
├── ScreenshotCaptureController.kt
├── PixelCopyGateway.kt
├── ScreenshotPrivacyCollector.kt
├── ScreenshotRedactor.kt
├── ScreenshotEncoder.kt
└── ScreenshotCaptureResult.kt
```

职责：

- `ScreenshotCaptureController`：间隔、单飞、generation、pause/stop/reattach 生命周期。
- `PixelCopyGateway`：对 `PixelCopy.request(Window, ...)` 的薄封装，便于用 fake 做 JVM 测试。
- `ScreenshotPrivacyCollector`：只在主线程读取 View/Compose 结构和有效隐私模式，输出不可变矩形列表；不读取敏感文本。
- `ScreenshotRedactor`：在原始 Bitmap 上做裁剪、向外取整和不透明覆盖。
- `ScreenshotEncoder`：可选缩放、PNG 编码、SHA-256、Base64 和资源构造。

`ScreenshotRedactor` 的矩形计算与绘制核心应拆成纯 Kotlin/可 JVM 测试逻辑；Android Canvas 只负责最终绘制。

## 7. PixelCopy 调度与生命周期

项目最低 API 为 24，可直接使用 PixelCopy，不增加旧系统 fallback。

### 7.1 触发时机

- 录制开始后的首个有效 draw 可请求一张截图，但不能阻塞首个 Full Snapshot。
- 后续截图按 `screenshotIntervalMs` 节流，并只在 `RecorderState.Recording` 时请求。
- `pause` 期间不请求；`resume` 的强制 Full Snapshot 后请求一张新截图。
- `stop` 不等待新截图，只等待已经成功进入 Recorder queue 的已编码任务。
- 同一 Window 同时最多一个 PixelCopy 请求。请求进行中遇到新的触发只记录 dirty，不累计请求。

### 7.2 线程边界

```text
Main thread
  收集 Window 尺寸 + 隐私矩形 + generation
  发起 PixelCopy
          ↓
Screenshot HandlerThread
  校验结果/generation
  不透明覆盖隐私区域
  必要时缩放
  PNG 编码 + SHA-256 + Base64
  offer 已完成资源任务
```

不得在主线程执行 Bitmap 压缩、Base64 或 SHA-256。

### 7.3 过期结果

每次 start 和 reattach 都更新 generation。PixelCopy 回调只有同时满足以下条件才能继续：

- Recorder 仍处于本次 recording generation；
- 回调属于当前 Window generation；
- 尚未 release；
- 隐私快照合法；
- PixelCopy 返回 `SUCCESS`。

否则立即清理 Bitmap。旧 Activity、旧 Window 和 stop 之后的回调不得进入队列。

### 7.4 失败策略

`ERROR_SOURCE_NO_DATA`、`ERROR_SOURCE_INVALID`、超时和编码失败均为非致命截图失败：

- 保留结构化录制；
- 记录不含 UI 内容、坐标和资源数据的计数指标；
- 不把异常消息中的潜在路径或数据写入 Replay；
- 下一间隔可以重试，但不得紧密循环。

当 Window 使用 `FLAG_SECURE` 时，不发起 PixelCopy，并记录安全跳过计数。不得通过清除 flag 或其他方式绕过宿主 App 的安全意图。

## 8. 隐私区域收集

### 8.1 View

从 decorView 开始使用现有 `PrivacyPolicyResolver` 递归解析：

- `Block`：加入当前 View 完整 bounds，停止遍历子树。
- `Mask`：加入当前 View 完整 bounds；子树无需再为像素覆盖重复加入矩形。
- 默认受保护的 `EditText`：加入完整 bounds。
- 密码 View：无条件加入完整 bounds。
- 显式 `Unmask` 的普通输入可以不覆盖，但不能解除密码保护。
- `INVISIBLE`、`GONE`、零面积和完全位于截图外的区域不加入。

收集器不得调用 `TextView.text.toString()`，也不得构造文本副本。

### 8.2 Compose

为 `ReplayComposeRegistry` 增加主线程只读接口：

```kotlin
fun privacyRegionsForHost(host: Any): List<ReplayPrivacyRegion>
```

该接口复用现有父子继承、密码提升、Block 截断和 host 过滤规则，但绝不调用 `textSupplier`。Compose 的 `boundsInWindow` 转为统一截图坐标后再输出。

如果 ComposeView 本身被 View 级 Mask/Block 覆盖，不再读取其 Compose 子区域。

### 8.3 矩形规范化

- 统一使用 Window screenshot 左上角为 `(0, 0)`。
- 现有 View `getLocationOnScreen` 和 Compose `boundsInWindow` 不能直接混用；新增 `CaptureCoordinateSpace`，显式保存 Window 在屏幕上的 origin 和截图尺寸。
- 所有矩形先转换到 Window 空间，再 `floor(left/top)`、`ceil(right/bottom)`，最后裁剪到 Bitmap 边界。
- 为抗浮点取整和字体抗锯齿，在四边使用内部固定的安全 padding，再裁剪；不得把 padding 做成可被接入方设为 0 的公共开关。
- 当截图缩放时，必须先在原始尺寸完成覆盖，再缩放，防止插值把敏感像素混入遮罩外侧。

同一坐标转换也应用于 Screenshot Frame 与 Player overlay 对齐测试。本专项不静默修改既有 Replay Format 坐标语义。

## 9. Window 与画面范围

MVP 只采集当前绑定 Activity 的 `Window`：

- 使用 Window PixelCopy，而不是截取单个 View。
- Screenshot Frame 的 `sourceWidthPx/sourceHeightPx` 必须等于最终资源的 `width/height`。
- Header 仍描述录制时屏幕；Player 使用现有 source 尺寸映射 Screenshot base。
- Activity reattach 后旧 Window 请求全部失效，新 Window 首帧重新采集。

本项不扩展到 Dialog、PopupWindow、IME、系统浮层或其他进程 Surface。必须在 fixture/文档中明确这些内容可能缺失，而不是把失败像素当作已覆盖。

## 10. 与 Player 的关系

Player 的 Screenshot Frame、资源校验、按需加载、缓存和 base layer 已存在，本专项原则上不改 UI 契约。只补充真实 Recorder fixture 回归：

- `Screenshot base` 开关可以显示/隐藏真机截图；
- structured overlay 与 screenshot 使用同一坐标系；
- `Block` 节点占位与截图中的不透明覆盖对齐；
- seek 选择不晚于目标时间的最近 screenshot；
- 截图资源损坏仍使用 Player 现有错误/占位路径。

如果真机 fixture 暴露坐标偏移，只修正 Recorder 的明确坐标转换或 Player 已定义映射，不新增 v1 字段。

## 11. 测试计划

### 11.1 JVM 单元测试

- 配置默认关闭与所有参数边界。
- View Mask/Block/默认输入/密码/Unmask 的区域决策。
- Compose 继承、Block 截断、密码提升、host 隔离，且测试证明不调用 text supplier。
- 非零 Window origin、负坐标、超出屏幕、零面积和浮点向外取整。
- 嵌套矩形去重与安全 padding。
- 先覆盖再缩放的顺序测试。
- 固定颜色 alpha 必须不透明。
- Screenshot resource 字段、PNG signature、byteSize、SHA-256 与 Base64。
- resource + frame 原子预算：全部接受、全部拒绝、逗号开销、headroom。
- Writer 校验 screenshot 引用、mime type、尺寸一致和缺失资源。
- queue 满时截图可丢弃且不会挤掉 critical task。
- generation 变化、stop、release、reattach 后的迟到回调被清理。

像素安全测试必须构造带已知“敏感色块”的 Bitmap，断言输出解码后保护区域内不存在该颜色；不能只检查矩形数量。

### 11.2 Android instrumentation

新增 `ReplayScreenshotPrivacyInstrumentedTest`，至少覆盖：

- 传统 View：普通文本、默认 EditText、密码、Mask、Unmask、Block。
- Compose：普通文本、输入、密码、Mask、Unmask、Block。
- View + Compose 混合页面。
- 非零状态栏/导航栏 inset 下的截图与结构节点对齐。
- pause 不产出截图，resume 后重新产出。
- reattach 后旧 Window callback 不落盘。
- `FLAG_SECURE` Window 不产出 Screenshot Frame。
- PixelCopy 失败时仍能生成只含结构化帧的有效 replay。

测试读取最终 `.replay`、解码 PNG，并在每个保护区域验证固定遮罩像素；同时在整个 JSON 文本中断言测试 secret 不存在。

### 11.3 跨项目 fixture

新增真机 fixture：

```text
screenshot-pixel-privacy/
├── screenshot-pixel-privacy.replay
├── manifest.json
└── expected.json
```

`expected.json` 至少声明：

- 存在 Full Snapshot 和 Screenshot Frame；
- Screenshot 引用存在且 SHA-256/byteSize 正确；
- 资源 mime type 和尺寸；
- Mask/Block/密码区域的预期矩形或采样点；
- 一个显式 Unmask 区域仍保留非敏感测试色块，用于证明不是整屏遮罩；
- Player 在 screenshot 时间点能加载 base layer 并保持节点选择/overlay 对齐。

fixture 只能使用专门构造的测试内容，不得提交真实账号、头像、设备通知或个人信息。

## 12. 实施顺序

1. 增加 ScreenshotFrame Writer 模型、校验和 resource/frame 原子预算测试。
2. 实现纯 Kotlin 隐私区域模型、矩形规范化和像素安全测试。
3. 为 View 与 Compose 提供不读取文本的隐私区域收集器。
4. 实现 PixelCopy gateway、专用 HandlerThread、generation 与单飞控制。
5. 实现原尺寸不透明覆盖、缩放、PNG、SHA-256、Base64 和 queue 接入。
6. 接入 start/pause/resume/stop/release/reattach 生命周期和失败指标。
7. 完成 Android instrumentation 与 `FLAG_SECURE` 回归。
8. 生成并 promote `screenshot-pixel-privacy` 真机 fixture。
9. 运行 Android JVM、instrumentation、Player shared 与 desktop UI 全量回归。
10. 验证通过后把本文档状态和路线图更新为“已验证”，再选择文件加密/访问控制作为下一项。

## 13. 验收命令

```powershell
cd AndroidSessionReplay
.\gradlew.bat :app:testDebugUnitTest --no-daemon
.\gradlew.bat :app:connectedDebugAndroidTest --no-daemon `
  -Pandroid.testInstrumentationRunnerArguments.class=fun.abbas.replay.recorder.ReplayScreenshotPrivacyInstrumentedTest

cd ..\SessionReplayPlayer
.\gradlew.bat :shared:jvmTest :desktopApp:test --no-daemon
```

真机 fixture promote 后再运行：

```powershell
cd AndroidSessionReplay
.\scripts\promote-fixture.ps1 -Name screenshot-pixel-privacy

cd ..\SessionReplayPlayer
.\gradlew.bat :shared:jvmTest :desktopApp:test --no-daemon
```

## 14. 完成标准

- Android Recorder 能输出符合 Replay Format v1 的真实 Screenshot Frame 和 PNG Resource。
- 每个 Screenshot Frame 都引用存在、尺寸一致、byteSize 和 SHA-256 正确的图片资源。
- View 与 Compose 的 Mask、Block、默认受保护输入和密码区域在编码前已被完全不透明覆盖。
- 测试证明原始敏感文本和敏感测试像素均不在 `.replay` JSON 或解码图片中。
- 不合法隐私元数据、`FLAG_SECURE`、PixelCopy 失败和迟到 callback 均安全丢弃截图，不影响结构化 replay 完成。
- 截图任务不阻塞主线程，不突破有界队列和文件大小限制。
- pause/resume/stop/release/reattach 生命周期无旧 Window 截图串入。
- 真机 fixture 在 Player 中可显示，Screenshot、结构化节点和隐私占位坐标一致。
- `:app:testDebugUnitTest`、目标 instrumentation、`:shared:jvmTest` 和 `:desktopApp:test` 全部通过。
- 文档明确保留“文件未加密、性能专项未验收、多 Window 未覆盖”的边界。
