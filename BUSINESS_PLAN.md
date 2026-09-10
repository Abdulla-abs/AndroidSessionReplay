# Android Session Replay 业务与实施文档

## 1. 产品定义

### 目标

用户主动开启录制，App 记录真实发生过的页面视觉状态、用户操作和时间轴，导出 `.replay` 文件，由专用播放器进行离线视觉回放。

### 非目标

- 不重新执行业务逻辑或网络请求
- 不使用 AccessibilityService 读取其他 App
- 不追求视频级 30/60 FPS
- 不承诺仅凭结构化布局还原所有 Canvas 像素

### 核心流程

```text
开启录制 → 操作 App → 停止录制 → 导出 .replay → 播放器回放
```

## 2. 核心业务规则

1. 录制视觉结果，不录制可重新执行的业务脚本。
2. 事件只是加速采样的提示，不能作为变化判断的唯一依据。
3. `OnPreDraw` 是结构化 UI 状态的统一确认点。
4. 周期性 Full Snapshot 防止监听器遗漏变化。
5. 自定义绘制和复杂动画允许使用截图/PixelCopy 兜底。
6. 录制不能阻塞主线程；处理不过来时允许丢帧。
7. 敏感文本、图片和输入默认可脱敏。

## 3. 分阶段实施

### 阶段 0：技术验证

特性：

- 遍历 `Window.decorView`
- 采集节点类型、层级、bounds、visibility、text
- 记录单调时钟、touch 和 click
- 导出 JSON
- 播放器绘制矩形、文字和点击点

验收：可录制 TextView、Button、RecyclerView 页面；可导出并重新打开文件；至少回放 3 个 UI 状态；不明显阻塞主线程。

### 阶段 1：Android Recorder MVP

特性：

- `start/pause/resume/stop`
- Activity、Window 和 DecorView 跟踪
- `OnPreDraw` 状态检查
- Dirty Hint 调度
- 状态签名比较
- 有界队列和后台文件写入
- 文件头、版本号和屏幕元数据

验收：程序主动修改 TextView 时，即使没有用户事件也能被记录；页面切换生成 Full Snapshot；不会无限增长内存或泄漏 Activity/View。

### 阶段 2：Full Snapshot + Diff + Events

特性：

- 节点新增、删除和属性修改
- Full Snapshot、Diff Frame 和 Keyframe
- click、scroll、touch、lifecycle 事件
- 时间轴排序、版本校验和文件校验

建议：页面进入和录制结束立即 Full；普通变化写 Diff；每 5～10 秒写 Full；滚动和动画期间提高采样频率。

验收：丢失一个 Diff 不会破坏下一个 Full 之后的播放；相比全量 JSON 显著降低文件大小；点击和滚动具备独立时间戳。

### 阶段 3：隐私与视觉完整性

特性：

- 密码和输入框默认 mask
- View 级 `mask/unmask/block`
- Compose 脱敏 Modifier
- 敏感图片占位
- PixelCopy/截图关键帧
- 自定义 View 兜底配置

验收：敏感内容不会进入文件；block 区域尺寸一致；Canvas 变化可以正确回放；脱敏不改变原 App 行为。

### 阶段 4：Compose 支持

特性：

- Compose 节点标记 Modifier
- bounds、语义、文本和输入框采集
- Compose 点击、滚动和状态变化 Dirty Hint
- ComposeView 与传统 View 层级衔接
- 不依赖内部 LayoutNode 反射

验收：Text、Button、TextField、LazyColumn 可录制；无用户事件的 Compose 状态变化可被发现；XML 和 Compose 页面可在同一文件中回放。

### 阶段 5：KMP 播放器

特性：

- KMP 数据模型、文件解析和 Diff 应用器
- Full Snapshot 恢复
- 播放、暂停、拖动、倍速
- Compose Canvas 线框渲染
- 点击/滚动轨迹和节点属性检查
- 分辨率缩放和截图关键帧

验收：Desktop 播放器可打开版本化文件；可定位任意时间点；播放顺序和时间轴一致；损坏文件给出错误而非崩溃。

### 阶段 6：生产化

> 当前状态（2026-09-10）：`0.1.2` 已发布，Recorder SDK 化、可靠性覆盖、加密与 release 人工闭环均已完成。此前的 RC 冻结与稳定性观察已结束；阶段 6 中的性能基线、长时间录制、低端设备压力和丢帧专项按决策跳过，不作为当前待办。服务器上传暂不实施。后续功能按独立专项重新排期。

特性：

- 自适应采样、丢帧和背压
- 文件大小/时长/磁盘空间限制
- 异常退出后的文件恢复
- 加密或访问控制
- 分片上传
- 录制性能指标
- Android 兼容性测试
- R8/ProGuard 规则

验收：低端设备自动降低采样；不会持续占用大量主线程时间；异常退出后文件尽可能可恢复；Android 7.0 及以上通过回归测试。

## 4. 推荐模块

```text
recorder-android/   View、Compose、事件、调度、隐私、存储
replay-format/      model、encoder、decoder、diff
replay-player/      timeline、renderer、inspector
sample/              示例 App 和测试数据
```

## 5. 主要风险

| 风险 | 应对 |
|---|---|
| 只监听布局导致漏变化 | OnPreDraw 比较 + 周期性 Full Snapshot |
| Compose 内部 API 不稳定 | 公开 Modifier/语义标记，复杂内容截图兜底 |
| 采样任务堆积 | 有界队列、单飞任务、允许丢帧 |
| Diff 链损坏 | 周期性 Full Snapshot、版本和 CRC 校验 |
| Dialog/Popup 独立 Window | Window 级跟踪 + PixelCopy/截图 |
| 敏感数据泄漏 | 默认 mask/block，录制前校验配置 |

## 6. 第一版范围

第一版限定为：单 Activity 内的传统 View 页面、基础控件、点击/滚动/Activity 切换、JSON 导出、Desktop Compose 播放和默认敏感文本脱敏。Diff、Compose、截图关键帧、Dialog 和上传在后续阶段加入。
