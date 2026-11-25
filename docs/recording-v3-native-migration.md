# 原生主页面 VSC3 迁移验收

## 范围

2026-11-24。依据[新架构方案](recording-architecture-v3-proposal.md)和[历史兼容审查](recording-legacy-architecture-audit.md)，将示例应用的原生主页面及详情页迁到 VSC3 单写。Compose、混合页面和性能对照仍使用旧入口。录制期间不能从主页面进入这些独立页面，也不能进入 Glide 试点页。

本轮对应当前工作区。源文件、APK 和 AAR 的 SHA-256 记录在[归档清单](../build/native-migration-20261124/manifest.json)。清单记录基础提交和工作区状态，不代表这些改动已经提交或发布。

## 实现

`DemoApp.nativeReplay` 持有原生录制会话、密钥和导出文件。Activity 重建不会创建另一份录制。主页面与详情页显式绑定窗口。页面停止时解除绑定，没有前台宿主时暂停采样；重新进入时继续原会话。用户主动暂停的会话保持暂停。

SDK 新增 `pause()` 和 `resume()`。暂停期间停止采样及事件采集，保留连续时间轴和最后一份场景。已经接受的任务继续处理。图片结果提交时检查采集代次，跨暂停边界的结果不能重新绑定。恢复后立即安排一次采样。暂停期间仍可停止并发布文件。

主页面记录页面、按钮动作和触摸起止事件。触摸坐标使用已有事件 payload 字段。SDK 为事件名称和 payload 设置长度限制，并将 payload 计入队列字节预算。协议字节布局没有变化。

原生页面默认加密。录制开始后即可单独导出访问密钥。请求加密失败时不改写明文。恢复入口要求输入原密钥；成功恢复后清除上一轮录制的密钥导出状态，避免将旧密钥与恢复文件配对。恢复任务由进程会话持有。恢复过程中重建 Activity 后，仍能取得完成通知、恢复状态和导出文件。

VSC3 使用唯一文件名。原生页面不再按历史文件名参数覆盖固定目标。默认目录为 `filesDir/native-replays-v3`。测试可指定子目录及外部应用目录。页面改为可滚动，图片使用可采集的位图资源，保留 100 ms 采样、256 px 图片上限和无损 PNG。

旧 JSON 夹具和旧录制器测试改用 debug 专用的 `LegacyMainActivity`、`LegacyDetailActivity` 及原布局。它们不进入 release 源集。旧 runtime、历史恢复和混装保护继续保留。

## 验收证据

设备为 RMX3823，Android 16（API 36）。安装包使用 `.glidetest` 后缀，与原应用并存。本轮没有创建或启动模拟器。

| 检查 | 结果与范围 |
| --- | --- |
| 原生页面仪器测试 | 2 项通过。覆盖明文与加密、暂停和恢复、后台事件抑制、Activity 重建、详情页往返、Dialog、PopupWindow、图片、密码和祖先隐私、导出状态 |
| SDK 原生采集仪器测试 | 10 项通过。新增暂停时间轴、事件抑制、幂等暂停和恢复、暂停后停止，以及事件 payload 回读 |
| 历史停止与恢复测试 | 4 项通过。使用 debug 专用历史入口，验证停止后重启、有效临时文件恢复和坏临时文件隔离 |
| SDK 单元测试 | 14 项通过，0 跳过、0 失败 |
| 桌面播放器测试 | 2 项通过，0 跳过、0 失败。验证图片、隐私、各页面渲染、正序与倒序跳转，以及强停文件恢复前后的提交一致性 |
| 构建与 lint | debug 应用、仪器测试 APK、基础 SDK release AAR 和启用 R8 的应用 release APK 构建通过。SDK lint 有 6 项警告，应用 lint 有 225 项警告，均无错误 |

明文仪器测试生成的 [home.vsc3](../build/native-migration-20261124/home.vsc3) 可直接打开。桌面测试检查暂停期间文本、密码、Mask 和 Block 内容没有进入场景，并回读 PNG 资源。测试输出[图片阶段](../build/native-migration-20261124/native-image.png)、[详情页](../build/native-migration-20261124/native-detail.png)、[Dialog](../build/native-migration-20261124/native-dialog.png) 和 [Popup](../build/native-migration-20261124/native-popup.png) 的渲染结果。这些图用于验证受支持的绘制原语，不能解释为手机屏幕逐像素一致。

加密用例通过主页面正常录制和停止，再复制已认证提交前缀，模拟缺失结束记录的待发布文件。缺密钥和错误密钥时，原文件字节保持不变。正确密钥恢复为 `RecoveredPartial`。测试延迟密钥获取，在恢复过程中重建 Activity。恢复完成后，通知和导出文件仍可用，旧密钥导出按钮禁用。再次重建后仍显示恢复状态。测试密钥只在内存中使用。

明文另做了实际强停：在原生主页面开始录制并点击 Bump text，执行 `am force-stop`，重新进入主页面，点击恢复按钮并留空密钥。恢复前后的文件均归档，桌面测试验证提交数、时间轴、事件和场景一致，完成状态为 `RecoveredPartial`。强停录制所用 APK 另存为 `manual-writer.apk`。最终 APK 又通过主页面恢复同一份归档待发布文件，结果逐字节一致。

恢复文件经系统文件选择器保存到 Download。该设备将扩展名改为 `.bin`。导出文件共 14,036 字节，与应用内恢复文件逐字节一致，SHA-256 为 `b5e04e65f917d8e815582d1b60229e5f13f8c62a6e74b54b5ab2e155e0012374`。桌面默认筛选器已加入 `.bin`，读取仍由文件内容决定。

## 复现

在仓库根目录执行。`$serial` 必须是已有设备的 adb 序列号；以下命令不会创建模拟器。设备应支持 debug 应用的 `run-as`。本轮仪器测试使用 API 36。

```powershell
.\AndroidSessionReplay\gradlew.bat -p AndroidSessionReplay :app:assembleDebug :app:assembleDebugAndroidTest :replay-sdk:assembleDebugAndroidTest :replay-sdk:testDebugUnitTest :replay-sdk:lintDebug :app:lintDebug :replay-sdk:assembleRelease -PglideReplayTestInstall=true --console=plain
adb -s $serial install -r AndroidSessionReplay/app/build/outputs/apk/debug/app-debug.apk
adb -s $serial install -r AndroidSessionReplay/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s $serial shell am instrument -w -r -e class fun.abbas.replay.NativeReplayMigrationTest fun.abbas.replay.glidetest.test/androidx.test.runner.AndroidJUnitRunner
adb -s $serial install -r AndroidSessionReplay/replay-sdk/build/outputs/apk/androidTest/debug/replay-sdk-debug-androidTest.apk
adb -s $serial shell am instrument -w -r -e class fun.abbas.replay.sdk.NativeCaptureInstrumentedTest fun.abbas.replay.sdk.test/androidx.test.runner.AndroidJUnitRunner
adb -s $serial shell am instrument -w -r -e class fun.abbas.replay.recorder.ReplayRecorderStopInstrumentedTest,fun.abbas.replay.recorder.ReplayPendingRecoveryInstrumentedTest fun.abbas.replay.glidetest.test/androidx.test.runner.AndroidJUnitRunner

$env:VSC3_NATIVE_MIGRATION_FILE = (Resolve-Path build/native-migration-20261124/home.vsc3).Path
.\SessionReplayPlayer\gradlew.bat -p SessionReplayPlayer :desktopApp:test --tests '*NativeMigrationPlaybackTest' --console=plain
```

桌面测试需要同目录的 `force-stop-pending.vsc3`、`force-stop-recovered.vsc3` 和 `force-stop-exported.bin`。请使用本轮完整归档，或重做强停与导出。仅重跑仪器测试不会生成这组手动验收文件。

## 后续边界

本轮没有重做 API 19 实机验收、磁盘耗尽、长时内存或性能基线。新主页面的加密恢复验证使用提交前缀截断；尚未重做其加密录制的实际强停与系统导出。Glide 试点的相关历史证据见[加密专项审查](visual-scene-v3-encryption-review.md)。

下一步核对 Compose 和混合页面的适配能力，再迁移调用方。API 19 实机验收和正式版本发布仍待完成，旧 runtime 暂不删除。

2026-11-25 更新：Compose 控件页和混合页已迁到同一 VSC3 会话。主页面录制期间可以进入两页并返回，原生迁移测试继续回归。支持范围及证据见 [Compose 迁移验收](recording-v3-compose-migration.md)。API 19 真机、加密实际强停与系统导出的待验收项保持不变。

2026-11-25 后续验收：原生主页面已完成加密实际强停、三种密钥恢复检查、系统选择器导出和桌面回放。三份密文均为 8,230 字节且逐字节一致，恢复状态为 `RecoveredPartial`。详情见[加密实际强停验收](recording-v3-native-encrypted-force-stop.md)。API 19 真机与正式发布仍待完成。
