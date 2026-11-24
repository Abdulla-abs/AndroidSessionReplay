# VSC3 验收缺口与证据清单

## 范围与结论

2026-11-13。依据[新架构方案](recording-architecture-v3-proposal.md)和[历史兼容审查](recording-legacy-architecture-audit.md)，核对当前工作区的实现、测试、报告及归档录制文件。工作区已有大量未提交改动，本清单对应当前文件内容，不代表某个已发布版本。

本次补充 12 个回归测试。格式、加密、SDK 和选定桌面测试共 66 项通过，失败、错误和跳过均为 0。SDK lint 通过，有 6 项警告。归档设备文件已用当前播放器复验；本次没有重新执行设备录制或性能采集。

API 19 实机验收暂缓。旧 runtime、历史恢复代码及混装保护继续保留。后续在 Android 16 真机补测了在途图片、Dialog 重挂与重排、PopupWindow、祖先裁剪与透明度。Glide 页随机密钥试点已在 Android 16 真机和 API 24 模拟器通过。完整调用方迁移和正式制品仍待验收。重复图片页帧工作 P95 的配对差中位数为 +1.22 ms，记为观察项。 [加密专项审查](visual-scene-v3-encryption-review.md)

## 证据口径

- **本次通过**：本轮实际运行的测试、检查或归档文件复验。
- **部分覆盖**：已检查实现和已有测试，但证据没有覆盖整项要求。
- **历史报告**：已有报告和原始数据，本次未重做对应设备实验。
- **暂缓**：用户明确暂缓的 API 19 实机工作。

代码目录简写：[SDK](../AndroidSessionReplay/replay-sdk/src/main/java/fun/abbas/replay/sdk/)、[格式](../AndroidSessionReplay/replay-format/src/main/kotlin/fun/abbas/replay/format/)、[加密](../AndroidSessionReplay/replay-crypto/src/main/kotlin/fun/abbas/replay/crypto/)、[桌面](../SessionReplayPlayer/desktopApp/src/main/kotlin/fun/abbas/session_replay_player/ui/)、[导入器](../SessionReplayPlayer/replay-import/src/main/kotlin/fun/abbas/replay/importer/)。表内文件名均相对这些目录。

测试入口：[格式测试](../AndroidSessionReplay/replay-format/src/test/kotlin/fun/abbas/replay/format/)、[加密测试](../AndroidSessionReplay/replay-crypto/src/test/kotlin/fun/abbas/replay/crypto/)、[SDK 测试](../AndroidSessionReplay/replay-sdk/src/test/java/fun/abbas/replay/sdk/)、[桌面测试](../SessionReplayPlayer/desktopApp/src/test/kotlin/fun/abbas/session_replay_player/ui/)。

## 逐项核对

| 编号 | 验收要求 | 实现、测试与报告证据 | 状态与缺口 |
| --- | --- | --- | --- |
| A01 | 一个 minSdk 19 基础内核，显式组装 | SDK `VisualReplay.kt`；`replay-sdk/build.gradle.kts`；本次 `releaseRuntimeClasspath` 仅含共享 API、格式、Kotlin 标准库及 annotations | 本次依赖检查通过。旧 runtime 仍在工程中，调用方迁移未完成 |
| A02 | 新路径直接生成视觉场景，不经过旧树和 Base64 | SDK `NativeSceneCapture.kt`、`SceneWriter.kt`；格式 `VisualSceneCodec.kt`。检索新 SDK 和格式源码，未发现 ReplayNode、ReplayDocument、Base64 或 Bootstrap 引用 | 本次静态核对通过；不等于所有旧入口已迁走 |
| A03 | API 19 平台调用及类加载兼容 | SDK 的 `Api21`、`Api26`、`PictureApi28`、`TraceApi29` 隔离；API 19 使用 PNG、Java IO 和 `filesDir`；本次 lint 无错误 | 部分覆盖。`@TargetApi` 会抑制内部警告，lint 不能代替 Dalvik。物理设备验收暂缓 |
| A04 | API 19 加密能力查询，不静默降级 | `VisualReplay.supportsEncryption/start/recoverPending` 明确检查 API 24 和提供器 | 静态覆盖；API 19 上 Unsupported、不创建明文文件的设备断言暂缓 |
| A05 | 稳定窗口身份、代次、重排 | `VisualRecording.attach/WindowBinding`；`deltaTracksWindowGenerationsAndElementDrawOrder`；真机录制并回读各阶段窗口顺序与身份 | Android 16 通过。重排保持身份，重挂保持窗口 ID 并递增代次，旧绑定无法改变新窗口 |
| A06 | Dialog/Popup 宿主接入 | `VisualRecording.attach`、`VisualRecording.attachPopup`；Android 16 真机双弹窗录制与回读 | Dialog 和 PopupWindow 均通过。关闭后场景移除弹窗。同一实例再次显示时保留 ID，代次递增并排到上层 |
| A07 | 密码、Mask/Block、祖先隐私、FLAG_SECURE | `NativeSceneCapture.walk/isPassword/allowed/isCurrent`；smoke 与 tint 归档回放；Android 16 真机测试在取出图片任务后改变隐私 | 祖先 Mask/Block 和 FLAG_SECURE 均拒绝旧任务。保护期间没有新的图片任务，解除保护后可生成新任务 |
| A08 | 旧图片不能回填到复用元素 | 采集器 revision、窗口 active、隐私 revision 校验；`SceneWriter.bind` 再核对修订；后台修订测试和原生采集仪器测试 | Android 16 通过。原生 ListView 复用和同一 View 重新挂载均拒绝旧任务，当前图片成功写入 |
| A09 | 裁剪、透明度、平移与绘制顺序 | `NativeSceneCapture.walk`、`VisualDeltaCodec.kt`、Android 16 真机 Canvas 像素对照 | 静态裁剪、原生属性动画和 padding 专项通过。API 19–20 兼容分支已在 Android 16 强制执行。API 19 实机验收暂缓 |
| A10 | 图片像素、tint、动态到达、质量不变 | `ImagePixels.kt`；[像素仪器测试](../AndroidSessionReplay/app/src/androidTest/java/fun/abbas/replay/performance/VisualImagePixelsInstrumentedTest.kt)；Glide、tint 归档；[Perfetto 报告](visual-scene-v3-perfetto-results.md) | 归档回放本次通过；像素仪器测试为历史证据。当前只接受精确类型 ColorDrawable/BitmapDrawable，硬件位图不采集，不能外推所有 Drawable |
| A11 | 两个图片槽、所有权与有界队列 | `NativeSceneCapture.nextImage`、`ImagePixels`、`CaptureQueue`；条目/字节预算测试及新增中止测试 | 本次队列测试通过。深度 64、访问 32,768、场景预算等有实现；完整 Android 生命周期下的任务回收仍需设备专项 |
| A12 | 有界去重缓存，复用已提交资源 | `SceneWriter.ImageCache`；`SceneWriterImageCacheTest`；修订版 2 明密文 dormant-image 向量 | 本次通过。缓存淘汰、跨修订失效、历史资源重绑均有测试 |
| A13 | 协议版本、类型化字段、未知必要操作拒绝 | `VisualBlocks.kt`、`VisualSceneCodec.kt`；`VisualProtocolVectorsTest`；[字节协议](visual-scene-v3-protocol.md) | 本次通过。SDK 开图片写 V2，关图片写 V1；格式 writer 默认 V1。不能把“当前容器”误写成只有一个修订号 |
| A14 | 块上限、解压边界、最大场景 | 块 1 MiB、场景 4 MiB；`acceptsTheMaximumSceneAndRejectsOneByteOverBeforeCommit`；新增 `VisualBlockBoundsTest` | 本次通过：负数、零、超大长度、压缩超声明大小、尾随数据、缺尾及未知 codec。尚非全解析器模糊测试证明 |
| A15 | 事务提交、缺资源、截断与坏块 | `VisualTransactions.kt`、`VisualRecordingReader.kt`；逐字节截断、缺资源向量、多块原子提交、早期坏块恢复 | 本次格式测试通过。明文保留有效前缀；认证失败拒绝相应密文内容 |
| A16 | 索引分页、按需读取、随机跳转 | `VisualIndex.kt`、读取器、桌面 `VisualDesktopSession.kt`；索引扇出、缺尾重建、历史段不扫描测试 | 本次通过，包括长录制归档随机跳转；正常按需打开不代表提前验证了全部历史块，恢复使用 `openForRecovery` 全前缀校验 |
| A17 | 容量预算与正常结束状态 | writer 的事务和结束预算；`limitReservesEndAndKeepsTheCommittedPrefix`；加密开销测试；设备 limit 文件 | 本次通过。队列溢出单测验证已接受前缀；低速设备上的实际压力仍属设备验收 |
| A18 | 唯一文件、不覆盖、发布冲突与重试 | SDK `PendingVisualFiles.kt`；新增六项单测；smoke 的写目录失败、发布冲突及恢复文件 | 本次通过。只承诺同目录、单进程语义；不扩大为跨进程或断电安全保证 |
| A19 | 磁盘满后明密文恢复 | `tools/run_vsc3_smoke.py --disk-full`；Android 12 AVD 归档；桌面两个 diskFull 测试 | 归档本次通过；未重新耗尽磁盘。保留正确提交数、事件、图片和 RecoveredPartial |
| A20 | 加密认证、错误密钥、重排、结束缺失 | `VisualEncryption.kt`、`VisualAesGcm.kt`、独立 HKDF/GCM 向量、桌面密文用例和[加密专项审查](visual-scene-v3-encryption-review.md) | 审查和 Glide 随机密钥试点通过。Android 16 真机和 API 24 模拟器均验证导出、重启恢复和桌面回放。API 24 验证缺失提供器时无明文降级 |
| A21 | 长时内存、缓存和索引有界 | [12 分钟报告](visual-scene-v3-long-recording-results.md)；`VisualLongRecordingTest`；桌面长录制测试 | 归档读取本次通过。设备内存曲线为历史证据，仅覆盖单次现代设备明文；不能外推 API 19 或任意时长 |
| A22 | 历史格式导入且保留原件 | `LegacyReplayImporter.kt`；`LegacyReplayImportTest` 12 类输入、错误密钥/截断/坏 diff、截图切片、CLI 图片录制 | 本次通过。转换报告保留不可还原信息；旧临时文件恢复继续由旧 runtime 处理 |
| A23 | 历史临时文件与混装保护保留 | legacy `BakCrashRecoveryTest`、`AtomicPromoteStagedTest` 等仍在；新恢复新增测试确认忽略 `.tmp/.bak/.bak.previous/.publish.tmp` | 本次只验证新恢复不触碰旧文件，未重跑全部旧 runtime 测试；未删旧模块或构建保护 |
| A24 | 性能主线程 P50/P95/P99、CPU、分配、PSS、图片到达 | [最终版性能验收](visual-scene-v3-performance-acceptance.md)、[重复图片页逐帧诊断](visual-scene-v3-aligned-frame-diagnosis.md) | 观察项。重复图片页帧工作 P95 的配对差中位数为 +1.22 ms。出现可重复的帧超时、掉帧或交互延迟退步时重新评估 |
| A25 | AAR、DEX 和传递依赖体积 | 架构方案已列 AAR 101,746 B、格式 JAR 129,487 B、DEX 252,728 B；`build/vsc3-sdk-dex-20261113`；本次依赖树 | 体积为历史构建数据。本次未重新测量制品；正式发布前应绑定制品哈希、源码版本和依赖版本 |

## 本次新增测试

| 文件 | 新增数量 | 保护的行为 |
| --- | ---: | --- |
| [PendingVisualFilesTest.kt](../AndroidSessionReplay/replay-sdk/src/test/java/fun/abbas/replay/sdk/PendingVisualFilesTest.kt) | 6 | 活跃文件跳过；发布冲突后重试且不覆盖；截断尾部保留提交；忽略历史文件；密文无密钥保留；唯一预留和目录失败 |
| [VisualBlockBoundsTest.kt](../AndroidSessionReplay/replay-format/src/test/kotlin/fun/abbas/replay/format/VisualBlockBoundsTest.kt) | 3 | 非法长度在分配前拒绝；压缩流大小与结束边界；未知编码即使 CRC 正确也拒绝 |
| [SceneWriterImageCacheTest.kt](../AndroidSessionReplay/replay-sdk/src/test/java/fun/abbas/replay/sdk/SceneWriterImageCacheTest.kt) | 1 | 元素移除和修订变化后，旧任务不写入资源或改变过去时间轴 |
| [CaptureQueueTest.kt](../AndroidSessionReplay/replay-sdk/src/test/java/fun/abbas/replay/sdk/CaptureQueueTest.kt) | 2 | 中止唤醒消费者、拒绝后续任务；丢弃待处理项后允许当前任务完成，不伪造正常停止 |

本轮没有修改生产代码。新增测试全部通过，没有据此引入新的库或测试框架。

## 本次执行结果与复现

| 测试组 | 通过 | 跳过 | 失败/错误 |
| --- | ---: | ---: | ---: |
| replay-format | 29 | 0 | 0 |
| replay-crypto | 11 | 0 | 0 |
| replay-sdk | 13 | 0 | 0 |
| 桌面 VisualDesktopSessionTest、LegacyReplayImportTest、VisualEncryptedOpenUiTest | 13 | 0 | 0 |

SDK lint 的 6 项警告为 1 项 compileSdk 更新提示和 5 项 `UseRequiresApi` 建议。本次未改依赖或注解，未把 lint 通过解释为物理设备兼容通过。`autocorrect` 未安装，文档按写作技能手动检查空格、标点及措辞。

在仓库根目录执行。以下路径指向本机已有归档，其他机器应先复制同组证据。环境变量缺失会让若干测试跳过，验收时必须检查 XML 中的 skipped 数量。

```powershell
$env:VSC3_LONG_RECORDING = (Resolve-Path build/vsc3-long-api36-720/long.vsc3).Path
.\AndroidSessionReplay\gradlew.bat -p AndroidSessionReplay :replay-format:test :replay-crypto:test :replay-sdk:testDebugUnitTest :replay-sdk:lintDebug --rerun-tasks --console=plain
.\AndroidSessionReplay\gradlew.bat -p AndroidSessionReplay :replay-sdk:dependencies --configuration releaseRuntimeClasspath --console=plain
python tools/generate_vsc3_vectors.py --check

$env:VSC3_SMOKE_DIR = (Resolve-Path build/vsc3-smoke-20261113-api36-r2).Path
$env:VSC3_ENCRYPTED_SMOKE_DIR = (Resolve-Path build/vsc3-encrypted-api36).Path
$env:VSC3_DISK_FULL_DIR = (Resolve-Path build/vsc3-enospc-api31-final).Path
$env:VSC3_ENCRYPTED_DISK_FULL_DIR = (Resolve-Path build/vsc3-enospc-encrypted-api31-repeat).Path
$env:VSC3_GLIDE_PILOT_FILE = (Resolve-Path build/vsc3-glide-pilot-20261113/glide.vsc3).Path
$env:VSC3_TINT_SMOKE_FILE = (Resolve-Path build/vsc3-perfetto-smoke-api36/tint.vsc3).Path
$env:VSC3_IMPORTED_IMAGE_SAMPLE = (Resolve-Path build/v3-legacy-import/protobuf-images.vsc3).Path
.\SessionReplayPlayer\gradlew.bat -p SessionReplayPlayer :desktopApp:test --tests '*VisualDesktopSessionTest' --tests '*LegacyReplayImportTest' --tests '*VisualEncryptedOpenUiTest' --rerun-tasks --console=plain
```

本轮日志：[Android](../build/vsc3-audit-android.log)、[桌面](../build/vsc3-audit-desktop.log)、[依赖](../build/vsc3-audit-dependencies.log)。JUnit XML 分别位于 `AndroidSessionReplay/build/replay-format/test-results/test`、`AndroidSessionReplay/build/replay-crypto/test-results/test`、`AndroidSessionReplay/replay-sdk/build/test-results/testDebugUnitTest` 和 `SessionReplayPlayer/desktopApp/build/test-results/test`。这些构建输出会被后续运行覆盖，发布验收应另行归档。

## 原生采集专项复测

RMX3823（Android 16，API 36）运行 4 项仪器测试，全部通过。SDK 的 13 项单元测试和 lint 也通过。测试 Activity、清单和依赖位于 `androidTest` 配置。

- 图片任务取出后，在下一次采样前切换祖先 Mask、Block 或窗口 `FLAG_SECURE`。测试确认旧任务不能绑定，保护期间没有新任务，解除保护后可以重新采集。
- 首轮复现祖先变为完全透明后，旧任务仍通过提交检查。采集器现在在取图和接受结果时复用祖先可见性判定，按场景采集顺序累乘透明度。回归测试在修复前失败，修复后通过。
- Dialog 用例通过公开录制入口采集并回读文件。测试验证重排、解除绑定、重挂、代次递增和过期绑定失效。
- 裁剪用例比较同一组原生 View 的 Canvas 输出和从采集场景绘制的矩形。逐像素核对 120 × 120 范围内的 alpha，允许 1 个 8 位级差。用例覆盖祖先 `clipBounds`、padding 裁剪及两级透明度相乘。

测试和运行证据见[仪器测试](../AndroidSessionReplay/replay-sdk/src/androidTest/java/fun/abbas/replay/sdk/NativeCaptureInstrumentedTest.kt)、[修复前日志](../build/vsc3-native-capture-red.log)和[复测日志](../build/vsc3-native-capture-final.log)。

```powershell
.\AndroidSessionReplay\gradlew.bat -p AndroidSessionReplay :replay-sdk:connectedDebugAndroidTest :replay-sdk:testDebugUnitTest :replay-sdk:lintDebug --console=plain
```

## 列表复用与 View 重新挂载复测

RMX3823（Android 16，API 36）运行全部 6 项原生采集测试，0 失败、0 跳过。新增两项使用原生 View，测试按指定顺序交付图片任务，再读取实际写出的 VSC3 文件。

- 原生 ListView 通过 `convertView` 将同一行从红图重新绑定为蓝图。旧任务在新任务挂起时返回，采集器拒绝旧修订。旧任务返回后场景仍无图片引用，新任务提交后读取到蓝色 PNG。
- 同一 ImageView 携带原 Drawable 重新挂载。脱离、重挂和旧任务返回之间没有新采样，采集器仍拒绝旧任务。新修订的任务提交后读取到正确的 PNG。

现有失效检查通过了两项回归。测试与结果见[仪器测试](../AndroidSessionReplay/replay-sdk/src/androidTest/java/fun/abbas/replay/sdk/NativeCaptureInstrumentedTest.kt)和[Android 16 运行日志](../build/vsc3-image-reuse-device.log)。复用上一节的 Gradle 命令可重跑。

## 原生属性动画复测

RMX3823（Android 16，API 36）运行全部 7 项原生采集测试，0 失败、0 跳过。新增用例用原生 `ObjectAnimator` 控制父子 View 的平移与透明度，取 0～400 ms 的 9 个进度点。子 View 移入并移出祖先的裁剪区域，祖先最终淡出。

每个进度点在同一次主线程调用中采集场景，并用原生 `View.draw(Canvas)` 保存参考帧。测试将同一批场景写入 VSC3，倒序跳转读回。每帧逐像素核对可见范围，8 位 alpha 允许 1 级差。9 帧全部通过。测试覆盖平移与淡出，参考对照采用软件 Canvas 和单个纯色子 View。

测试与结果见[仪器测试](../AndroidSessionReplay/replay-sdk/src/androidTest/java/fun/abbas/replay/sdk/NativeCaptureInstrumentedTest.kt)和[Android 16 运行日志](../build/vsc3-native-animation-device.log)。复用原生采集专项的 Gradle 命令可重跑。

## PopupWindow 宿主接入与复测

宿主在主线程显示弹窗后调用 `recording.attachPopup(popup, ownerWindow)`。按从底到顶的顺序绑定窗口，宿主明确调整层叠时可调用 `bringToFront()`。在宿主的关闭回调里调用本次绑定的 `detach()`。再次显示时重新绑定。SDK 通过公开的 `PopupWindow` 和 View 接口查找可见根视图。关闭回调仍由宿主管理。

```kotlin
popup.showAsDropDown(anchor)
val binding = recording.attachPopup(popup, activity.window)
popup.setOnDismissListener {
    binding.detach()
    // Run the host's existing dismiss logic here.
}
```

传入实际拥有弹窗的 Activity 或 Dialog 窗口。宿主或弹窗窗口带有 `FLAG_SECURE` 时，采集器跳过弹窗。每次显示使用独立绑定，过期绑定无法改变重新显示后的窗口。

RMX3823（Android 16，API 36）运行 8 项原生采集测试，0 失败、0 跳过。弹窗用例录制两个重叠弹窗，检查关闭、重显、窗口 ID 和代次。测试倒序跳转回读 VSC3，并用 Canvas 验证重叠像素在重显后从蓝色变为红色。用例还验证宿主开启 `FLAG_SECURE` 后所有受保护窗口从场景中消失。SDK 的 13 项单元测试和 lint 通过。

测试与结果见[仪器测试](../AndroidSessionReplay/replay-sdk/src/androidTest/java/fun/abbas/replay/sdk/NativeCaptureInstrumentedTest.kt)和[Android 16 运行日志](../build/vsc3-popup-device.log)。复用原生采集专项的 Gradle 命令可重跑。

## 低版本 padding 裁剪复测

API 19–20 原先始终裁剪父容器的 padding。现在仅在这两个版本读取 ViewGroup 的裁剪标志。找不到或无法读取字段时，沿用开启裁剪的保守行为。API 21 起使用公开 getter。实现依据见 [Android 4.4 源码](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-4.4.2_r1/core/java/android/view/ViewGroup.java)、[Android 4.4W 源码](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-4.4w_r1/core/java/android/view/ViewGroup.java)和 [ViewGroup API 文档](https://developer.android.com/reference/android/view/ViewGroup#getClipToPadding())。

同一父容器依次切换 `true → false → true`。每次在同一主线程调用里取一份采集场景并保存原生 Canvas 参考帧。场景绘制与参考帧的 112 × 96 个像素完全一致。关闭裁剪时，子 View 绘制到 padding 的部分保留。重新开启后，padding 内的像素恢复透明，内容区保持可见。

RMX3823（Android 16，API 36）通过 9 项常规仪器测试。另用同一台设备强制执行 API 19、20 和 36 的裁剪路径，专项测试通过。现代系统默认限制读取旧框架字段，兼容性复测用 `am instrument --no-hidden-api-checks` 仅对测试进程开放。生产代码只在 API 19–20 使用反射。API 19 实机测试仍按原计划暂缓。13 项 SDK 单元测试和 lint 通过。见[常规真机日志](../build/vsc3-padding-suite.log)、[兼容分支日志](../build/vsc3-padding-compat.log)和[构建与 lint 日志](../build/vsc3-padding-final.log)。

```powershell
.\AndroidSessionReplay\gradlew.bat -p AndroidSessionReplay :replay-sdk:assembleDebugAndroidTest
adb -s $serial install -r AndroidSessionReplay/replay-sdk/build/outputs/apk/androidTest/debug/replay-sdk-debug-androidTest.apk
adb -s $serial shell am instrument --no-hidden-api-checks -w -r -e exerciseKitKatPadding true -e class 'fun.abbas.replay.sdk.NativeCaptureInstrumentedTest#paddingClipMatchesCanvasForModernAndKitKatCapturePaths' fun.abbas.replay.sdk.test/androidx.test.runner.AndroidJUnitRunner
```

## 剩余工作的顺序

1. 2026-11-24 已将原生主页面和详情页迁到 VSC3 单写，见[原生迁移验收](recording-v3-native-migration.md)。下一步核对并迁移 Compose 和混合页面。正式制品版本和体积仍需绑定到可追溯的提交，旧 runtime 和旧文件恢复测试继续保留。
2. API 19 实机恢复排期后，执行其独立的功能、恢复、图片、窗口、padding 裁剪和性能验收。
