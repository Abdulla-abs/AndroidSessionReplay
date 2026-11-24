# 录制架构的历史兼容审查

## 审查结论

2026-11-12，本次只审查架构并给出替换方案，不再修改录制性能代码。Android 4.4 对应 API 19，是新架构的最低运行要求。

建议替换以旧完整节点树为中心的录制和回放内核。保留 API 19、隐私、安全发布、损坏检测、恢复和历史文件可读性；移除新录制路径中的旧格式写出、旧模型中转和两套平台业务实现。详细目标见 [新架构方案](recording-architecture-v3-proposal.md)。

下表中的“移除”指从新主线移除，不表示现在删除旧工程、用户文件或已发布制品。

## 代码审查记录

| 现状与代码证据 | 对架构的影响 | 决定 |
| --- | --- | --- |
| [modern core](../AndroidSessionReplay/session-replay-core/build.gradle.kts) 为 minSdk 24，直接依赖 Compose、RecyclerView、AndroidX Core 和协程；[legacy core](../AndroidSessionReplay/session-replay-core-legacy/build.gradle.kts) 为 minSdk 19 | 平台依赖与录制业务捆绑，增加能力就容易分裂整套 runtime | 建立 API 19 共用内核；UI 库集成独立为可选适配器 |
| core 的 modern/legacy 有 18 个同相对路径 Kotlin 文件，file 有 21 个，包括队列、采集、生命周期、校验、发布和恢复 | 这不是 39 个逐字相同文件，但证明多个业务职责存在平行实现；新修复容易只落在 modern | 合并业务实现；只隔离确实不同的平台操作，不以降 minSdk 代替迁移 |
| [现有模块契约](../AndroidSessionReplay/docs/MODULE_ARCHITECTURE.md) 的两套 facade 同包同名，通过反射 Bootstrap 注册后台 | 两条配置和生命周期入口长期分叉，依赖选择也进入运行正确性范畴 | 新 major 只保留一套 facade/config；正常安装显式组装，适配器显式注册 |
| [发布能力补丁](../AndroidSessionReplay/gradle/session-replay-runtime-capability.gradle.kts) 修改 legacy Gradle metadata，阻止两条 runtime 共存 | 复杂，但当前用于避免重复类，不能在双线仍存在时直接删掉 | 迁移期保留冲突检查；单线替换完成后移除双线专用补丁 |
| [SessionReplayConfig](../AndroidSessionReplay/session-replay-api/src/main/java/fun/abbas/replay/recorder/api/SessionReplayConfig.kt) 默认 JSON，注释明确保留旧 Player 兼容；另有 `imageCaptureEnabled` 与可空 `imageMode` 两套开关 | 新能力受旧客户端默认行为约束，配置存在隐式优先级 | 新 major 固定当前写入格式，图片使用一个显式策略；旧参数只在迁移工具中映射 |
| [DefaultReplayRecorder](../AndroidSessionReplay/session-replay-core/src/main/java/fun/abbas/replay/recorder/DefaultReplayRecorder.kt) 仍把 CapturedTree 转为 ReplayWindowSnapshot 后交给 sink | 即使选择 VSC2，主链仍先生成旧完整节点模型，再精简成视觉项 | 新采集器直接产出 VisualScene/VisualDelta，不经过 ReplayNode/ReplayDocument |
| [RecordingReplaySink](../AndroidSessionReplay/session-replay-file/src/main/java/fun/abbas/replay/recorder/sink/ReplaySink.kt) 同时暴露 full snapshot、scene、windowDiff 和旧资源模型 | “抽象 sink”实际携带旧格式语义；新格式成功结果用 nullable payload format 绕过旧枚举 | 替换为强类型记录和提交接口；格式身份独立、不可用 null 冒充未注册格式 |
| [ImageResourceWriter](../AndroidSessionReplay/session-replay-core/src/main/java/fun/abbas/replay/recorder/capture/image/ImageResourceWriter.kt) 先把图片字节变为 Base64；[LiveVisualStream](../AndroidSessionReplay/session-replay-file/src/main/java/fun/abbas/replay/recorder/sink/LiveVisualProbe.kt) 再解回字节 | 文件虽然保存独立二进制资源，中间路径仍受旧资源 DTO 约束 | 资源接口直接传有所有权的字节块或有界流；Base64 只留在旧文件导入端 |
| [ReplayEncodedSizeBudget](../AndroidSessionReplay/session-replay-file/src/main/java/fun/abbas/replay/recorder/writer/ReplayEncodedSizeBudget.kt) 用旧文档序列化估算大小 | 预算模型与 JSON 文档布局耦合，难统一限制新块格式 | 新路径按实际块字节和事务预留空间计费；保留容量控制，移除旧文档预算器 |
| [LiveVisualStream](../AndroidSessionReplay/session-replay-file/src/main/java/fun/abbas/replay/recorder/sink/LiveVisualProbe.kt) 使用 JsonArray/JsonElement 表达视觉项和操作 | 已验证视觉语义，但后台仍建立大量中间对象；研究探针和真实编码器还在同一文件 | 保留已验证语义；改为类型化记录直接写块；双写探针归入测试工具 |
| [VisualReplayDecoder](../SessionReplayPlayer/shared/src/jvmMain/kotlin/fun/abbas/session_replay_player/replay/decoder/VisualReplayDecoder.kt) 重建 SceneSnapshotFrame，把资源再编码成 Base64，并累计展开节点数到 200 万上限 | 新文件小不等于播放器省内存；长会话受整文件展开模型限制 | 新播放器按段读取并直接绘制视觉项，不重建原生节点树；旧渲染桥只留作对照 |
| [格式兼容策略](../SessionReplayPlayer/docs/FORMAT_COMPATIBILITY.md) 同时维护 JSON v1/v2、ASRP、ASRENC01/02 | Android 版本、场景版本、序列化格式、加密封装形成多个组合 | 新录制器只写一个当前容器；旧组合保留为独立导入器，不能继续扩张新 runtime 的组合数 |
| [现有 VSC2 协议](visual-scene-v2-protocol.md) 无 seek 索引、崩溃前缀恢复或加密；超限直接失败 | 仅换写入格式还不具备正式产品需要的恢复、访问和安全能力 | 新容器从首版规定提交边界、分段索引、加密扩展和异常终止状态 |
| [API 19 原子发布](../AndroidSessionReplay/session-replay-file-legacy/src/main/java/fun/abbas/replay/recorder/writer/AtomicFileMoves.kt) 与恢复处理 `.tmp/.bak/.bak.previous/.publish.tmp` | 文件覆盖需求引入多份备份状态；其中保护旧文件的语义是必要的 | 新录制默认唯一会话文件、禁止覆盖，简化状态机；旧备份恢复继续留在旧目录迁移器 |
| [API 19 契约](../AndroidSessionReplay/docs/API19_COMPATIBILITY.md) 明确无加密实现时返回 Unsupported，禁止明文降级 | 这是安全能力边界，不是可删除的历史负担 | 保留；新核心支持 API 19 不等于宣称平台加密、Compose 都可用 |

## 必须保留的能力

隐私必须先于数据离开 UI 线程生效。密码、Mask/Block、祖先隐私、窗口安全标记、图片版本失效与后台重新验证，都不能为了减少类或接口而删除。

有界队列、在途位图预算、采样时间顺序、窗口分离、写入失败、磁盘限额、损坏检测和恢复，都有独立的正确性理由。实现可以替换，语义不能消失。CRC 用于损坏检测，不替代加密认证。

旧文件仍须可读取，但可以通过独立导入/转换器实现。禁止“用户升级 SDK 后，新文件仍必须被旧 Player 打开”继续成为新协议的默认要求。旧文件转换必须保留原文件，报告无法映射的内容；不能凭空补回旧录制里缺失的图片。

原生 View 的容器可能没有自身像素，但仍决定子元素的裁剪、位置和透明度。移除完整层级模型不等于忽略祖先状态。已验证的有序裁剪链与 Float 透明度行为应转为新协议的黄金样例。

## API 19 专项发现

当前 VSC2 实验接在 modern 路径上，不能把已有 Android 16 实测当成 API 19 验收。仓库记录的 Hi3798MV300H / Android 4.4.2 通过结果，针对的是旧 legacy 明文路径；本轮没有重新执行该设备测试。

不能只把 Gradle 的 minSdk 改成 19。需要消除基础依赖中的高版本 API、第三方库 minSdk 和类加载引用，并执行真实 Dalvik 测试。以下风险已经出现在当前代码中：

| 位置/能力 | 审查结果与处理 |
| --- | --- |
| VSC2 编码器使用 `java.util.Base64` | 平台类从 API 26 才提供；不能默认宿主已配置 desugaring。新资源路径直接去掉 Base64，旧导入端自行选择实现。[官方 API](https://developer.android.com/reference/java/util/Base64) |
| 图片编码使用 `WEBP_LOSSLESS` | 明确的无损 WebP 枚举从 API 30 提供。API 19 新录制以无损 PNG 为基线，不能为了体积改用有损 WebP。[官方 API](https://developer.android.com/reference/android/graphics/Bitmap.CompressFormat) |
| 默认路径调用 `getNoBackupFilesDir()` | 从 API 21 提供。API 19 使用应用私有 filesDir，但不能称其天然具有 no-backup 保证；备份责任单独说明。[官方 API](https://developer.android.com/reference/android/content/Context#getNoBackupFilesDir()) |
| modern 原子文件移动、原子累加和平台扩展 | 基础实现复用 legacy 已验证的低版本语义；高版本调用隔离到实现类，基础接口和静态初始化不得引用它们 |
| Compose、当前 AndroidX/协程依赖 | 不进入基础 runtime 的传递依赖。可选集成包自身的 minSdk 不得通过文档伪装成 API 19 能力 |
| Perfetto 与追踪 | 性能诊断不是录制前置依赖。API 19 保留计时、内存统计与其系统支持的 Trace 方法，不强求现代 Perfetto 采集方式。[Trace API](https://developer.android.com/reference/android/os/Trace) |

## 不建议引入的替代复杂性

不为“轻量”引入默认 JNI 压缩库、多套可选线格式、无限跨会话资源库或多线程并行编码调度器。当前证据不足以证明这些复杂性值得承担。

不建立通用 UI 引擎或插件平台。首版只需要原生适配器、可选 UI 库适配器、一个录制状态机、一个块写入器和一个按段播放器。完整业务 View Inspector 属于可选诊断产品，不再是标准录制文件的强制能力。

不立刻删除旧平台兼容层。替换顺序必须是新 API 19 最小闭环通过实机验收，再迁移调用方，最后清理旧 runtime。否则“简化架构”会实际变成取消 Android 4.4 支持。
