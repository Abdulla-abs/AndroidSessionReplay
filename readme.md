如果只录制**你自己的 App**，不需要 `AccessibilityService`。你完全可以从当前 `Activity` 的 `Window/DecorView` 出发读取自己的 View 树；这是普通应用进程内访问，不涉及无障碍权限。`AccessibilityService` 主要是“跨 App / 系统级读取当前界面结构”时才有价值。

你担心“差量帧”会导致不同机型复现不一致，这里有个关键区别：**差量帧不应该用来重新跑业务逻辑，而是用来压缩已经真实发生过的 UI 变化。** 也就是说，回放端不重新请求网络、不重新执行 ViewModel、不重新触发动画，而只是按照录制时的时间戳把当时采集到的 UI 状态重新画出来。所以老设备 800ms 才加载完、快设备 200ms 加载完，录制出来的时间轴自然就是 800ms 和 200ms，不会被“统一复现”。这和“自动化测试重放”是两种东西。

我更推荐你做成下面这种架构：

```text
真实 App UI
   │
   ├── View hierarchy 轻量扫描
   │       ↓
   │   Wireframe frame
   │
   ├── Touch / Scroll
   │
   └── timestamp
           ↓
     Recorder Buffer
           ↓
     后台压缩 / 落盘
           ↓
       上传服务器
           ↓
   按原始 timestamp 回放
```

核心原则是：**录制“结果”，不要录制“业务状态”。**

---

你当前这个需求，其实已经有成熟产品和开源实现可以参考。

### 1. OpenReplay Android Tracker

这个最值得你先看。

OpenReplay 已经有开源 Android Tracker，支持 session replay、触摸/滑动、网络、输入框以及截图隐私处理，而且 Android SDK 是公开源码。([GitHub][1])

它目前比较偏“截图式 replay”，并不是你最开始说的纯线框 UI Tree，但非常适合参考：

```text
Lifecycle 管理
Screenshot 调度
触摸采集
本地 Buffer
上传协议
隐私 Mask
内存泄漏处理
慢设备处理
```

尤其值得注意的是，它的实现已经暴露出 Android session replay 的几个真实工程问题，比如 Window、Dialog、BottomSheet 和截图范围等。它文档明确提到目前截图方案对独立 Window 有局限。([GitHub][1])

[OpenReplay Android Tracker GitHub](https://github.com/openreplay/android-tracker?utm_source=chatgpt.com)

如果你准备自研，我会建议**先 clone 这个仓库，而不是从零写 Recorder 框架**。

---

### 2. AmplitudeSessionReplay-Android

Amplitude 的 Android Session Replay SDK 也已经开源。

它非常值得研究的原因不是“直接拿来用”，而是它已经处理了大量你后面一定会碰到的问题：

```text
View hierarchy
Compose
隐私 masking
异步处理
录制调度
序列化
上传
```

官方说明它会把主要采集和处理异步化；UI 主线程只做必须做的 View hierarchy 分析，其余 snapshot 调度和额外处理放后台，同时采用 batching 和压缩减少网络开销。([Amplitude][2])

它也支持 View 和 Compose 层面的：

```text
mask
unmask
block
```

这说明其底层已经存在对 UI hierarchy 的处理机制。([GitHub][3])

[AmplitudeSessionReplay-Android GitHub](https://github.com/amplitude/AmplitudeSessionReplay-Android?utm_source=chatgpt.com)

这个仓库我也很建议你读。

---

### 3. Sentry Android Session Replay

Sentry 的 Android SDK 更值得研究“生产环境怎么控制性能”。

目前 Sentry Android Replay 已经是实际产品功能，其 Android 方案使用 `PixelCopy` 等机制采集窗口，而且内部同样会遍历 View hierarchy 做 masking 和 Compose 处理。其公开 issue 甚至能看到：

```text
PixelCopyStrategy
ViewHierarchyNode
ComposeViewHierarchyNode
traverse()
```

这样的内部调用链。([GitHub][4])

更有价值的是，他们已经踩过你担心的“老机器”问题。

比如高帧率、复杂 View Tree、慢设备下，如果上一帧还没有处理完成，下一次采集又启动，就可能出现竞争问题。Sentry 后来的处理思路就是：

> 上一帧还在处理 → 直接丢掉下一帧。

而不是排队积压。([GitHub][5])

这点我认为对你的方案非常重要。

---

## 所以我会把你的 Recorder 设计成“允许丢帧”

比如你设：

```text
目标采样：

普通设备        4 FPS
低端设备        2 FPS
极低端设备      1 FPS
```

但不是：

```java
每 250ms 必须执行一次
```

而是：

```java
if (isCapturing) {
    // 上一帧还没完成
    return;
}

capture();
```

也就是：

```text
0ms     capture
250ms   忙 → DROP
500ms   capture
750ms   capture
1000ms  忙 → DROP
```

最终回放：

```text
Frame A @ 0ms

Frame B @ 500ms

Frame C @ 750ms
```

播放器根据 timestamp 保持真实时间轴。

这样有三个好处：

```text
不会阻塞 UI
不会形成任务积压
低端机器自动降低实际帧率
```

这实际上比你人为检测：

```java
if (isLowEndDevice)
```

更加可靠。

Sentry 自己也遇到过类似问题；其公开 issue 明确提到高帧率、重 View Tree 和慢设备更容易让捕获任务重叠。([GitHub][5])

---

## 对你来说，其实未必需要“截图”

这是我认为最有意思的地方。

UXCam 官方公开描述过一种非常接近你看到的方案：

> Schematic Recording

即不是显示真实像素，而是记录屏幕结构，以 wireframe 的形式回放。它的 Android 方案基于 View hierarchy rendering，并记录 screen snapshot、touch 和 metadata，再在播放端重建 session，而不是传统意义上的持续视频录像。([UXCam Documentation][6])

也就是说，你在那个诈骗 App 里看到的东西，并不是什么很奇怪的黑科技。

工业界确实存在类似思路。

---

# 我会怎么给你的项目实现

考虑你项目里传统 Android View 较多，而且你很在意低端设备性能，我不会采用：

```text
每帧：
DecorView
 → DFS 所有 View
 → JSON
 → 上传
```

这种方案。

我会使用：

```text
FrameScheduler
       ↓
ViewTreeCollector
       ↓
FrameSnapshot
       ↓
BoundedQueue
       ↓
EncoderThread
       ↓
Local File
```

其中主线程只完成：

```text
遍历 View
读取：
x/y
width/height
visibility
text
class
少量 flags
```

**禁止在主线程做：**

```text
JSON
GZIP
Protobuf encode
文件 IO
网络 IO
Bitmap
Hash
字符串复杂处理
```

---

## Node 建议压到极简

不要：

```java
class Node {
    String className;
    String idName;
    String text;
    String contentDescription;
    Rect bounds;
    boolean clickable;
    boolean focusable;
    ...
}
```

内部录制格式直接：

```java
class RawNode {

    int stableId;

    short type;

    int left;
    int top;
    int right;
    int bottom;

    int flags;

    CharSequence text;
}
```

甚至最终 binary：

```text
int32 id
uint16 type
int16 x
int16 y
uint16 width
uint16 height
uint16 flags
string text
```

1080×2400 的手机坐标根本不需要 `int32` 保存每一个坐标。

这样一帧几十到几百个 View，非常小。

---

# 最重要的优化：不要按固定 FPS 无脑扫描

我会做成：

```text
Choreographer
        ↓
UI 是否发生变化？
        ↓
YES
        ↓
距离上次采样 >= 250ms？
        ↓
YES
        ↓
capture
```

例如利用：

```java
ViewTreeObserver
OnGlobalLayoutListener

OnScrollChangedListener

Window Callback

Touch Event
```

作为“可能发生 UI 变化”的提示。

但是注意：

**这些只负责唤醒采样器。**

不是：

```text
Button clicked
→ 手动告诉 Recorder
→ btn loading
→ 网络结束
→ Recorder.change(...)
```

所以完全不侵入业务。

你的业务代码：

```java
viewModel.loadData();
```

完全不用动。

Recorder 只是旁观：

```text
View 发生变化
      ↓
下一采样周期读取真实 View Tree
```

---

## 比如用户进入商品页

真实设备：

```text
0ms
Activity 出现

↓ capture

300ms
Skeleton 出现

↓ capture

1860ms
接口回来

↓ capture

1910ms
RecyclerView layout 完成

↓ capture

2300ms
图片加载完

↓ capture
```

服务器保存的是：

```text
frame 0     timestamp=0
frame 1     timestamp=312
frame 2     timestamp=1873
frame 3     timestamp=1921
frame 4     timestamp=2318
```

开发者播放出来就是：

```text
0.3 秒 Skeleton
1.5 秒 Loading
1.9 秒内容出来
2.3 秒图片区域变化
```

因此：

**网络慢本身就是 replay 的一部分。**

完全不需要重新执行网络请求。

---

# 这也解释了为什么“差量”其实不会破坏你的需求

你刚才担心的是：

```text
录了：
A → B → C

开发人员手机：
A → B速度不同 → C速度不同
```

这个担心针对的是：

**Action Replay**

也就是：

```text
重新点击
重新请求
重新运行 App
```

这种方案确实会有严重的不确定性。

但是我说的其实是：

**Visual Replay**

例如原始帧：

```text
Frame1

TextView:
x=100
text="加载中"
```

500ms 后：

```text
Frame2

TextView:
x=100
text="加载完成"
```

Diff 只是：

```text
500ms:

node 38:
text:
"加载中"
    →
"加载完成"
```

服务器还原：

```text
Frame1 + diff = Frame2
```

它和：

```text
git commit
```

差不多。

并不是要求 App 再执行一次。

所以我反而仍然强烈建议你最后采用：

```text
Keyframe + UI Diff
```

例如：

```text
0s     FULL
0.3s   DIFF
1.8s   DIFF
2.1s   DIFF
5s     FULL
5.2s   DIFF
...
```

每 5～10 秒一个 Full Snapshot。

这样即使某个 diff 包损坏：

```text
0──diff──diff──❌──diff──5s FULL──diff
```

也不会导致整个录像废掉。

---

# 一个更适合你的最终方案

我会叫：

**Wireframe Session Recorder**

Android：

```text
Application
    │
ActivityLifecycleCallbacks
    │
    ▼
Current Activity
    │
    ▼
Window.getDecorView()
    │
    ▼
WireframeCollector
    │
    ├── View bounds
    ├── Text
    ├── Type
    ├── Visibility
    └── z/order
             │
             ▼
       FrameScheduler
       2~4 FPS max
             │
             ▼
        FrameBuffer
             │
        background
             ▼
       Binary Encoder
             │
      Keyframe + Diff
             │
             ▼
       replay.xxx
```

同时：

```text
Window.Callback

dispatchTouchEvent()
        ↓
TouchRecorder
        ↓
timestamp + x/y/action
```

这样回放就能看到：

```text
┌───────────────────────────┐
│ ProductDetail             │
│                           │
│ ┌───────────────────────┐ │
│ │ ImageView             │ │
│ └───────────────────────┘ │
│                           │
│ ¥99                       │
│                           │
│                  ◉        │ ← 用户点击
│          ┌────────────┐   │
│          │ 立即购买    │   │
│          └────────────┘   │
└───────────────────────────┘

00:04.320
```

这已经基本就是你最开始看到的那种东西。

---

## 关于性能，我给你一个比较现实的优先级

不要一开始追求：

```text
10 / 15 / 30 FPS
```

这东西不是视频。

对于 Bug Replay：

```text
1 FPS        已经能看页面状态

2 FPS        通常够用

4 FPS        用户交互已经很清晰

触摸事件     独立高精度 timestamp
```

甚至可以：

```text
静止状态：
0 FPS

Touch：
立即采样

Scroll：
4 FPS

Loading：
2 FPS

UI稳定：
0.5 FPS
```

这种 adaptive sampling 会比固定采样省非常多性能。

---

## GitHub 上，我建议你阅读顺序是

1. **AmplitudeSessionReplay-Android**
   看 View hierarchy、隐私处理和整体 Android Replay 架构。([GitHub][3])

2. **OpenReplay/android-tracker**
   这个更适合直接 fork / 拆代码，看看生命周期、触摸、截图、网络、上传等工程实现。([GitHub][1])

3. **getsentry/sentry-java 的 Replay 模块**
   重点看：
   `PixelCopyStrategy`
   `viewhierarchy`
   `ComposeViewHierarchyNode`
   以及他们如何做 frame dropping。公开 issue 已经能看到这些内部结构和很多真实的性能坑。([GitHub][4])

4. UXCam 不开源，但它公开描述的 **Schematic Recording** 和你想做的东西概念上最接近。([UXCam Documentation][6])

---

结合你的需求，我其实**不建议直接接 Sentry / UXCam SDK 当最终方案**。你的目的非常具体：用户主动开启 → 录制几分钟 → 提交 Bug → 开发者回放，而且你要兼顾大量老旧 Android 设备。

这种情况下，自研一个很小的：

```text
bug-replay-core
```

反而非常合理。

甚至第一版都不需要服务器播放器。可以先实现：

```text
Android Recorder
        ↓
.replay 文件
        ↓
Desktop Java/Kotlin Player
```

你本身也在用 Compose for Desktop，这恰好非常适合做一个内部 Replay Viewer。它读 `.replay`，用 Canvas 画线框和文字即可。这样第一版整个系统甚至不需要视频编码、FFmpeg、MediaProjection 或 Accessibility 权限。

如果你愿意，我下一步可以直接按你现在常用的 **Java Android 项目** 给你设计一套可落地的 `BugReplay SDK` 目录结构，并把最关键的 `ViewTreeCollector + FrameScheduler + FrameEncoder + TouchRecorder` 第一版代码写出来，重点按**低端设备、低侵入、可插拔**来设计。

[1]: https://github.com/openreplay/android-tracker?utm_source=chatgpt.com "GitHub - openreplay/android-tracker: Android Tracker and SDK · GitHub"
[2]: https://www.amplitude.com/docs/sdks/session-replay/session-replay-android-standalone?utm_source=chatgpt.com "Session Replay Android Standalone SDK | Amplitude Docs"
[3]: https://github.com/amplitude/AmplitudeSessionReplay-Android?utm_source=chatgpt.com "GitHub - amplitude/AmplitudeSessionReplay-Android · GitHub"
[4]: https://github.com/getsentry/sentry-java/issues/5086?utm_source=chatgpt.com "Session replay not working · Issue #5086 · getsentry/sentry-java · GitHub"
[5]: https://github.com/getsentry/sentry-java/issues/5340?utm_source=chatgpt.com "Session Replay: race between PixelCopy.request and executor compositing/masking on shared screenshot bitmap · Issue #5340 · getsentry/sentry-java · GitHub"
[6]: https://developer.uxcam.com/docs/how-session-recording-works?utm_source=chatgpt.com "How Session Recording Works"

---

# 当前确定方案

本项目只做 Visual Replay：录制真实发生过的 UI 结果，不重新执行网络请求、ViewModel、页面跳转或业务逻辑。Android 端负责采集，播放器负责按时间戳重建视觉状态。

```text
Android Recorder SDK
  ├── ViewTreeCollector / ComposeCollector
  ├── Touch / Scroll / Lifecycle / Window Tracker
  ├── OnPreDraw State Verifier
  ├── Privacy Filter
  └── Full Snapshot + Diff Encoder
          ↓
       .replay 文件
          ↓
 KMP Decoder / Timeline
          ↓
 Compose Multiplatform Player
```

## 录制可靠性

点击、滚动、生命周期、布局和 Compose 状态变化只作为 `Dirty Hint`，用于尽快安排采样，不能作为页面变化的唯一依据。真正的结构化状态确认发生在 `OnPreDraw`：View 树完成布局、即将绘制时读取当前状态并与上一帧比较。即使没有收到事件，也通过周期性 Full Snapshot 兜底。

对于 Canvas、自定义 View、复杂动画或无法完整结构化描述的内容，使用截图/PixelCopy 作为视觉兜底。纯布局边界无法保证所有像素变化都被捕获。

## 录制格式

采用：

```text
Full Snapshot + Diff Frame + Events
```

节点至少包含 ID、父节点、类型、层级顺序、bounds、visibility、alpha、translation、text、contentDescription、交互状态、滚动位置和必要的视觉 flags。独立事件包含 touch、click、scroll、Activity/Window 切换及录制生命周期。

录制使用自适应采样：稳定页面低频采样，滚动和动画期间提高采样频率；上一帧仍在处理时允许丢帧。主线程只读取 UI 状态，序列化、压缩、编码和文件 IO 放到后台线程。

## 技术选型

- 录制端：Kotlin Android SDK，传统 View 从 `Window.decorView` 采集
- 视觉检查点：`ViewTreeObserver.OnPreDrawListener`
- Compose：公开 Modifier/节点标记，不依赖内部 LayoutNode 反射
- 共享层：KMP 数据模型、解码器、Diff 应用器和时间轴
- 播放器：Compose Multiplatform，优先支持 Desktop
- 文件格式：第一版 JSON，稳定后迁移 Protobuf 或自定义二进制

具体阶段、业务特性和验收标准见 [BUSINESS_PLAN.md](BUSINESS_PLAN.md)。
## API 19 legacy artifacts

The SDK has a shared `session-replay-api-base` contract (`minSdk 19`) and two
runtime lines. Hosts select exactly one facade: `session-replay-api` for the
modern API 24+ runtime, or `session-replay-api-legacy` for API 19. The legacy
line supports View capture, plaintext replay, integrity checks, and
process-death recovery; it does not support Compose capture, RecyclerView
integration, Android Keystore encryption, or portable encrypted replay.

`SessionReplay` is owned by the selected API artifact. Its corresponding core
artifact is a runtime implementation that registers the backend; it is not the
owner of the public facade. See
[`MODULE_ARCHITECTURE.md`](AndroidSessionReplay/docs/MODULE_ARCHITECTURE.md)
for module, ABI, encryption, and bootstrap boundaries.

Artifacts for version `0.1.2`:

- `io.github.abdulla-abs:session-replay-api-legacy:0.1.2`
- `io.github.abdulla-abs:session-replay-file-legacy:0.1.2`
- `io.github.abdulla-abs:session-replay-core-legacy:0.1.2`

The legacy line was validated on Android 4.4.2 / Hi3798MV300H. See
`AndroidSessionReplay/docs/API19_COMPATIBILITY.md` for the compatibility and
recovery contract.
