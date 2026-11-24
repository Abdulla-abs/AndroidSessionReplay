# 轻量录制架构：同类 SDK 调研与重设计方案

## 决策摘要

建议为新录制设计独立协议，以“视觉场景的变化”作为基本单位。采集端可以遍历 View 和 Compose，但存储端不必保留它们的完整控件树。优先验证绘制元素裁剪、公共变换、静态资源复用和按需检查点，再选择二进制编码与压缩算法。

这份方案不以现有架构兼容为前提。旧文件通过离线转换器或旧解码器读取；新录制不必持续携带旧格式的字段。下面的架构是设计建议，尚未实现为 Android SDK，也没有证明它在所有场景下比现有格式更小。

调研日期为 2026-11-11。证据来自官方文档、上游源码和本地实验。公开文档里的带宽数字不是同一测试环境，不能据此给产品排名。网页分支可能变化，关键源码尽量固定到提交。

## 同类 SDK 的实际做法

| SDK | 录制表示 | 已确认的体积优化 | 对我们的启发 |
| --- | --- | --- | --- |
| Datadog Android | 有序的绘制元素列表，称为 wireframe | 裁剪无效和被遮挡元素、属性级差分、资源摘要缓存、WebP、Deflate | 最值得参考的原生结构化路线 |
| Amplitude Android | 初始 View 树快照和后续 diff | 变化记录、批处理、轻量压缩 | 保留状态变化；其文档没有披露具体压缩算法 |
| Sentry Android | 截图进入 H.264 视频分段，交互事件另记 | 默认低帧率、尺寸缩放、质量档位、视频编码 | 复杂视觉内容的候选方案，需要比较同等质量下的大小 |
| OpenReplay Android | 截图序列和事件流 | 降分辨率、JPEG 质量档位、压缩归档 | 说明图像编码方式会直接改变数据量 |
| Microsoft Clarity Mobile | 底层绘制指令 | 官方确认按绘制信息重建，未公开完整编码细节 | 可突破控件类型限制，但采集可行性必须单独验证 |
| rrweb（Web） | DOM 初始快照和增量事件 | 批内变更合并、独立滚动事件、可配置检查点 | 语义操作与检查点机制可借鉴，浏览器 API 不能直接搬到 Android |

### Datadog：先减少视觉对象，再记录差分

Datadog 官方明确采用平铺的绘制元素列表，按绘制顺序重建屏幕。文字、背景和图片分别表示；只更新变化的元素。它不是逐像素的 App 重现。[工作原理](https://docs.datadoghq.com/session_replay/)、[保真度说明](https://docs.datadoghq.com/session_replay/troubleshooting/)。

源码比“使用差分”更有参考价值：

- `NodeFlattener` 先计算裁剪，再过滤无效元素和被覆盖元素。覆盖判断要求上层有不透明背景，不能把透明弹窗下面的内容直接删掉。[NodeFlattener](https://github.com/DataDog/dd-sdk-android/blob/072a47688328649623e965ecf436fddb35531bb4/features/dd-sdk-android-session-replay/src/main/kotlin/com/datadog/android/sessionreplay/internal/processor/NodeFlattener.kt)、[WireframeUtils](https://github.com/DataDog/dd-sdk-android/blob/072a47688328649623e965ecf436fddb35531bb4/features/dd-sdk-android-session-replay/src/main/kotlin/com/datadog/android/sessionreplay/internal/processor/WireframeUtils.kt)。
- `MutationResolver` 根据稳定 ID 计算新增、删除、顺序与属性变化。未变化元素不产生更新；移动绘制顺序时，这个实现会生成删除和新增。[MutationResolver](https://github.com/DataDog/dd-sdk-android/blob/072a47688328649623e965ecf436fddb35531bb4/features/dd-sdk-android-session-replay/src/main/kotlin/com/datadog/android/sessionreplay/internal/processor/MutationResolver.kt)。
- `RecordedDataProcessor` 在新页面、方向变化或检查点到期时生成全量快照。所查版本检查点间隔是 3 秒；无变化时不写空更新。它并没有取消所有周期性全量数据。[RecordedDataProcessor](https://github.com/DataDog/dd-sdk-android/blob/072a47688328649623e965ecf436fddb35531bb4/features/dd-sdk-android-session-replay/src/main/kotlin/com/datadog/android/sessionreplay/internal/processor/RecordedDataProcessor.kt)。
- 图片采用质量参数 75 的有损 WebP；资源摘要持久化，缓存设置 30 天过期。这比只在单个录制文件内去重更进一步。[图片编码](https://github.com/DataDog/dd-sdk-android/blob/072a47688328649623e965ecf436fddb35531bb4/features/dd-sdk-android-session-replay/src/main/kotlin/com/datadog/android/sessionreplay/internal/recorder/resources/WebPImageCompression.kt)、[资源摘要缓存](https://github.com/DataDog/dd-sdk-android/blob/072a47688328649623e965ecf436fddb35531bb4/features/dd-sdk-android-session-replay/src/main/kotlin/com/datadog/android/sessionreplay/internal/resources/ResourceDataStoreManager.kt)。
- `BytesCompressor` 使用 `Deflater` level 6。这个实现不能称为 Zstd，也不能把它笼统写成 gzip。[压缩实现](https://github.com/DataDog/dd-sdk-android/blob/072a47688328649623e965ecf436fddb35531bb4/features/dd-sdk-android-session-replay/src/main/kotlin/com/datadog/android/sessionreplay/internal/net/BytesCompressor.kt)。

官方给出的 Android 平均带宽约为 1.22 KB/s，图片较多时初始数据会增加。这个数字只作为外部参考，不能与我们的无图片短样本直接比较。[性能文档](https://docs.datadoghq.com/session_replay/app_performance/)。

### Amplitude：快照和 diff，具体编码仍不透明

官方说明先记录完整 View 树，再按顺序应用变化；同时采用批处理和轻量压缩。页面还指出 Canvas View 不在当前支持范围内。[Android 官方文档](https://www.amplitude.com/docs/sdks/session-replay/session-replay-android-plugin)。

所查公开仓库提交只有 README 和仓库配置，没有核心 Android 实现。因此不能认定它采用了某种字段编码、压缩字典或资源去重算法。Web SDK 使用 fflate 的文章也不能作为 Android 实现证据。[所查仓库](https://github.com/amplitude/AmplitudeSessionReplay-Android/tree/3af13ddb3ec5bfe8a1d908a914ff4d94b2328aa6)。

### Sentry：视频路线，通过采样和质量控制数据量

源码默认帧率为 1 fps，视频分段为 5 秒。质量档位中的目标码率分别为 50、75、100 kbit/s；缩放比例以窗口 dp 尺寸为基础，不能直接当作物理截图分辨率比例。JPEG 质量参数分别为 10、30、50。[配置源码](https://github.com/getsentry/sentry-java/blob/072775b49cc11668b558df71091ca66e08d72152/sentry/src/main/java/io/sentry/SentryReplayOptions.java)。

编码器默认 MIME 为 AVC，即 H.264。目标码率不等于每段最终文件大小，也不包括所有事件和封装开销。[编码器](https://github.com/getsentry/sentry-java/blob/072775b49cc11668b558df71091ca66e08d72152/sentry-android-replay/src/main/java/io/sentry/android/replay/video/SimpleVideoEncoder.kt)。

Sentry 还支持错误触发前 30 秒的缓冲录制。它减少的是上传范围和总会话数量，不是同一条完整会话的编码体积；本项目应把这两类优化分别统计。[官方说明](https://docs.sentry.io/platforms/android/session-replay/)。

### OpenReplay：本地旧源码与上游已有差异

上游默认截图间隔由 `screenshotFrequency / fps` 计算，默认参数对应 1000 ms。截图会缩放后编码；当前 `ScreenshotManager` 已统一使用 JPEG。[参数源码](https://github.com/openreplay/android-tracker/blob/f1295c5e4051e04003feb5a698881a0ce9b4f20e/tracker/src/main/java/com/openreplay/tracker/models/OROptions.kt)、[截图实现](https://github.com/openreplay/android-tracker/blob/f1295c5e4051e04003feb5a698881a0ce9b4f20e/tracker/src/main/java/com/openreplay/tracker/managers/ScreenshotManager.kt)。

本仓库参考副本仍在 Android 11 以上使用 `WEBP_LOSSLESS`。上游源码注释说明，旧选择没有达到预期的质量降级效果，而且生成了更大的帧。这是一个具体教训：无损压缩的质量参数不能被当作有损画质旋钮。本次调研未把参考副本当成最新实现，也未更新它。

### Clarity：绘制指令是第三条架构路线

Clarity Mobile 官方说明通过采集底层绘制指令重建会话，官方隐私文档也明确区分它与截图、视频录制。其概览给出约 10 KiB/s 的带宽参考，并说明图片和图形多的应用会有初始资源上传开销。[架构与性能](https://learn.microsoft.com/en-us/clarity/mobile-sdk/mobile-sdk-overview)、[数据采集说明](https://learn.microsoft.com/en-us/clarity/mobile-sdk/sdk-google-playstore-privacy-guidance)。

公开材料没有充分披露其指令集、压缩字典或完整采集技术。我们可以借鉴“保存绘制结果的描述”，但不能假定复制一个 Canvas 代理就能覆盖硬件渲染、Compose、SurfaceView 和所有设备。

Android 的 `RenderNode` 是带显示列表和变换属性的渲染对象。它的公开接口不是“导出任意 App 全部绘制指令”的通用接口。因此低层采集应单独做技术验证，避免把新协议绑定到尚未验证的采集能力。[Android RenderNode 文档](https://developer.android.com/reference/android/graphics/RenderNode)。

### rrweb：合并无意义的中间状态，保留必要变化

rrweb 分别记录 DOM 变化、滚动、输入和指针等事件。它会在 MutationObserver 的批次内合并部分属性变化；回放时不重新执行原页面业务代码。[增量记录设计](https://github.com/rrweb-io/rrweb/blob/3339038d31bc15491e9def76fd4f4818b2eae6aa/docs/observer.md)。

它提供按时间或事件数量生成检查点的配置。依赖增量链时，不能任意截取最后若干事件，就假定它们可以独立回放。[检查点与缓冲示例](https://github.com/rrweb-io/rrweb/blob/3339038d31bc15491e9def76fd4f4818b2eae6aa/guide.md)。

对 Android 的借鉴是：滚动可以是一条变换记录，静止可以是一段持续时间。同一采样时刻未曾显示的中间属性修改可以合并。但不能只靠点击事件推导画面，也不能照搬浏览器的 DOM 观察机制。

## 我们的样本揭示了什么

对 `pulled-replays/demo-session.replay` 重新统计：

| 指标 | 结果 |
| --- | ---: |
| 原文件 | 262,993 字节 |
| 时间轴最大时间戳 | 16,001 ms |
| 快照 / 事件 | 54 / 254 |
| 记录的节点实例总数 | 1571 |
| 相邻帧能按 ID 匹配的节点 | 1495 |
| 其中完全不变 | 1299，约 86.9% |
| 不可见且面积为零的节点实例 | 162 |
| 变化字段次数 | top 153、bottom 153、text 44、children 17 |

这些统计支持继续研究公共位移和静态内容复用，但不能把 86.9% 直接当作最终可节省比例，通用压缩器已经利用了很多重复。也不能直接删除所有容器；容器可能贡献背景、裁剪、透明度或坐标变换。

本次增加两个保留 JSON 状态的研究原型：节点内容去重表、按节点属性记录变化轨迹。所有样本转换后都验证规范化 JSON 一致，保留事件和资源。主样本结果如下：

| 方案 | 压缩前载荷 | Brotli-11 后 |
| --- | ---: | ---: |
| 上轮字段结构紧凑化 | 129,592 字节 | 3701 字节 |
| 节点内容去重 + 字段结构紧凑化 | 37,864 字节 | 3788 字节 |
| 属性变化轨迹 | 51,939 字节 | 4979 字节 |

新原型没有超过上轮最佳结果。节点引用和属性时间索引增加了新开销；原始重复信息也可能更适合压缩器。两轮封装字段略有差异，因此不把相近的 3701 和 3788 字节作为架构优劣的统计结论。这些原型是整会话离线转换，还没有计入随机访问索引和独立恢复点。

复现命令：

```powershell
python tools/replay_temporal_probe.py pulled-replays/demo-session.replay AndroidSessionReplay/session-replay-legacy-smoke/pulled-replays/session.replay --out build/sdk-research/temporal-probe.json
```

该原型只接受全量快照输入。它不是新播放器格式。已有包含 diff 的录制，需要先重建每个采样时刻的状态，才能公平比较。

## 建议的新架构

### 先定义保留什么，再优化字节数

默认目标是保留采样时刻的可见结果、文本与交互时间轴。允许删除不影响回放的控件树元数据，但保留绘制顺序、裁剪、窗口层级和必要的变换。保留旧 JSON 的每一个字段可以作为验证模式，不必成为新格式的永久负担。

有损策略单独配置：图片降质、坐标量化、轨迹简化和降低采样频率，都需要在报告中标明误差。不能用降低画质后的体积，宣称无损编码取得同样收益。

### 统一成精简的视觉场景

```mermaid
flowchart LR
    A[View / Compose / 绘制适配器] --> P[隐私处理]
    P --> B[绘制元素与变换组]
    B --> C[可见性裁剪与静态内容复用]
    C --> D[状态变化和公共位移]
    D --> E[分段二进制编码与压缩]
    E --> F[认证加密与持久化]
    C --> G[内容寻址资源库]
    G --> F
    F --> H[离线或服务端重编码]
    H --> I[按需检查点和播放器]
```

建议把新的中间表示限制为少量视觉类型，例如文字、矩形、圆角形状、图片、路径和栅格块。容器只有在提供变换、裁剪或组合透明度时才保留为组；不要为每个布局层存一个对应节点。

采用有序绘制元素加少量变换组，兼顾两点：平铺列表方便裁剪；变换组避免滚动时重复修改全部子元素。普通 View 和 Compose 都映射到这个表示，复杂绘制采集可以后续接入。

### 把公共变化编码成操作

候选操作包括 `DefineAsset`、`Create`、`PatchProperties`、`Remove`、`SetOrder`、`TransformGroup`、`ReplaceRasterTile` 和 `Checkpoint`。它们是我们提出的协议候选，不代表上述 SDK 已经实现了同样指令集。

例如 40 个列表元素同时上移 12 px，若已确认属于同一滚动组且裁剪关系不变，就记录一次组位移，加上新进入视口的元素。无需给每个节点重复写 top 和 bottom。悬浮标题、局部动画、节点复用和布局变化要拆开处理；不能仅根据触摸位移推断滚动结果。

节点 ID 应在会话内局部编号，并为复用对象区分新旧实例。属性更新采用明确的存在位与清除位，区分“未改变”“设为默认值”和“设为空”。无变化时不写视觉更新，持续时间由时间轴表示；也要记录会话结束时间，避免静止尾段消失。

### 资源成为独立资产

资源按实际内容摘要寻址，帧内只使用短资源 ID。静态图标、字体和重复图片不随每个快照重发。资源目录需包含应用构建版本、主题或密度等变体的实际内容身份；单独的 Android resource ID 不足以保证一致。

在线模式可以跨会话复用资源，资源确认上传后再标记为可复用，并支持缺失补传。离线单文件导出时，将该会话依赖的所有资源装入包内，保持自包含。比较空间时必须同时统计资源库，不能只看变小的会话主文件。

图片较少变化时比较内容去重和变更瓦片；连续大面积变化时比较视频编码。瓦片边缘元数据、移动造成的失配、字体抗锯齿和高熵图片都可能抵消收益，因此按区域和场景选择。

### 采集格式与长期存储格式分开

客户端以低延迟记录追加式状态变化，写入独立压缩段；由时间、字节预算和恢复成本共同决定段边界。压缩段与场景检查点是两个概念：独立解压成功，不代表已经具备恢复场景所需的前置状态。

取消“每条事件一个压缩流”的设计作为优先候选。先测 16、64、256 KiB 等段大小和不同最大延迟。协议要明确字典重置、资源依赖、状态基线和损坏后的恢复点，不能把整场会话变成无法恢复的一条长依赖链。

客户端段内可比较紧凑 Protobuf、CBOR 和定制操作码，不预先认定手写协议更小。字段级候选包括局部 ID、时间差、整数变长编码、属性位图、样式表和字符串表。坐标可按整数或精确浮点选择编码；定点量化只进入明确允许误差的模式。

Zstd 小字典可以改善小载荷压缩，但要把字典分发成本计入体积，并用其他会话训练、在独立会话上测试。不能用同一会话训练和测试后，把收益当成泛化结果。[Zstd 官方说明](https://github.com/meta/zstd#the-case-for-small-data-compression)。

长期存储可以在录制结束后或服务端使用更重的压缩与全局去重。随机跳转检查点可按需生成并缓存，避免每次上传都携带大量相同全量快照。纯离线场景由本地导入器承担这一步。无论在哪一步重新压缩，顺序都是压缩后加密；更改载荷后重新生成完整性和认证数据。

## 选择顺序与验证标准

| 顺序 | 要验证的问题 | 通过条件 |
| --- | --- | --- |
| 1 | 精简视觉场景能否去掉无用结构 | 相同采样画面和事件下，压缩后总字节减少；窗口、透明度和裁剪正确 |
| 2 | 公共位移和资源复用能否降低重复 | 长列表、页面返回、重复图片场景有收益；冷资源和热资源分别统计 |
| 3 | 分段编码和算法怎么选 | 在总文件大小、主线程耗时、峰值内存、恢复能力之间得到可接受结果 |
| 4 | 复杂区域用指令、瓦片还是视频 | 同一视觉质量下比较，不以画质下降掩盖编码差异 |
| 5 | 离线重编码和按需检查点是否值得 | 上传量或归档大小下降，并满足跳转延迟目标 |

测试集至少包含静止页面、长列表滚动、重复导航、Compose 动画、图片列表、WebView、自定义 Canvas、地图、弹窗与多窗口。分别运行短会话与长会话，记录总字节、活跃时间字节率、完整时间字节率、资源首次成本和重复成本。

保真验证同时比较状态和截图。必须测节点重排、遮挡后的重新出现、RecyclerView 复用、字体变化、窗口方向切换、进程中断及损坏段。轨迹插值若引入了未采集的中间画面，应归为显示策略或有损模式，不能冒充真实采集帧。

现有旧 JSON 的数十倍缩小主要来自压缩冗余，不能拿它作为新架构的性能目标。新设计应与“同等内容、同等恢复能力、已经压缩过”的基线比较。只有两个无图片短样本时，不承诺新协议还能再减少某个固定百分比。

## 本次交付与证据范围

新增研究原型 `tools/replay_temporal_probe.py`，输出位于 `build/sdk-research/temporal-probe.json`。两份实机样本均通过还原检查；另验证了节点消失后重现、顺序变化、字段删除、空值和数值类型变化。

上游源码快照和提交记录放在被 Git 忽略的 `build/sdk-research/` 下。Datadog 提交为 `072a47688328649623e965ecf436fddb35531bb4`；其余关键提交已固定在正文链接中。未把第三方源码复制到 SDK，也未修改录制器和播放器的运行时行为。

实施方向：先建立“精简视觉场景 + 公共变换 + 独立资源”的新原型，并保留视频与绘制指令作为对照。等同等质量下的测试结果出来，再确定最终的线格式和压缩算法。
