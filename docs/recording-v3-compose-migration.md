# Compose 与混合页面 VSC3 迁移

## 范围

2026-11-25。依据[新架构方案](recording-architecture-v3-proposal.md)和[历史兼容审查](recording-legacy-architecture-audit.md)，将示例的 Compose 控件页和 View/Compose 混合页迁到 VSC3 单写。两页与原生主页面共用进程会话、密钥、暂停恢复和导出状态。录制期间可以从原生主页面进入这两页，再返回原生页面。

本轮对应当前工作区，未提交或发布。源码、APK、AAR 和录制文件的 SHA-256 见[归档清单](../build/compose-migration-20261125/manifest.json)。本轮仅使用已有的 RMX3823（Android 16 / API 36），没有创建模拟器。

## 适配与依赖

新增可选模块 `replay-compose`，最低版本为 API 24。基础 `replay-sdk` 仍为 API 19，运行依赖仍只有共享 API、格式、Kotlin 标准库和 annotations。Compose 不进入基础 SDK 的传递依赖。

SDK 新增 `VisualViewAdapter` 接口。适配器在主线程接收可见的 ViewGroup 宿主，返回脱离 UI 的视觉元素。原生采集器在宿主的绘制位置插入这些元素，叠加原生祖先的透明度和裁剪，并统一执行场景、队列与文件预算。窗口的 Block、密码和 FLAG_SECURE 判断先于适配器调用。容器字节布局没有变化。

`VisualComposeCapture` 通过显式的 `visualCapture` 标记登记节点。每次 SDK 采样时，适配器重新读取布局坐标。节点退出组合时注销。一个适配器最多登记 1,023 个节点，每个节点最多返回 32 个原语。登记槽位在节点存续期间保持稳定，不保存历史节点。

`parentKey` 表达采集祖先关系，`order` 表达同级绘制顺序。Mask 向下继承，显式 Unmask 可以覆盖 Mask。Block 和密码节点终止后代采集。默认输入框生成遮挡。受保护节点的内容回调不会执行。缺少父节点或形成独立环的标记不作为公开根节点采集。

文本根据 `TextLayoutResult` 生成逐行文本原语，包括位置、基线、字号、颜色、粗体和斜体。未指定的字号使用 Compose 自身的默认样式解析。文本、资源和场景均不经过旧节点树或 Base64。

宿主创建一个 `VisualComposeCapture`，将同一实例传给 `VisualReplayConfig(adapters = listOf(capture))` 和各个 `Modifier.visualCapture(capture, key)`。标记的内容回调只返回局部视觉原语。普通文本可以在该回调中调用 `visualText(layout, argb)`。嵌套标记须传入准确的 `parentKey`；自定义透明度须与实际界面使用同一值。

## 页面迁移

`ComposeControlsActivity` 和 `MixedViewComposeActivity` 使用共用的 `ComposeReplayActivity` 控件。新页面不再调用旧录制器启动、停止或取得旧 Compose scope。迁移期只查询旧录制器是否忙碌，防止两种录制同时启动。

会话由 `NativeReplaySession` 持有。Activity 重建会重新绑定窗口，不创建新录制。页面退到后台时暂停采样；主动暂停的会话继续保持暂停。界面恢复录制时，SDK 立即观察当前已完成布局的内容。测试在恢复前等待 Compose 完成本次界面更新。

两页默认加密，失败时不降级。密钥和录制文件分别导出。恢复入口要求原密钥，恢复成功后清除上一轮密钥状态。录制文件使用唯一名称，历史文件名 extra 不再指定覆盖目标。

旧 Compose 页面、内容和布局保留在 debug 源集，用于历史 JSON 回归与夹具生成。历史测试兼容单窗口快照和多窗口场景快照。旧 runtime、历史文件恢复和混装保护继续保留。

## 当前支持边界

本轮适配器覆盖示例所需的普通文本、填充与隐私遮挡。它是显式标记接口，未标记的 Compose 绘制内容不会自动采集。祖先关系、同级顺序及 Compose 内部透明度需要标记方准确提供；原生宿主的祖先状态由 SDK 读取。

当前不支持 Compose 图片资源、Compose 内嵌 AndroidView 的交错采集、富文本、任意路径、复杂字体及旋转或缩放。适配器拒绝图片原语和富文本映射，检测到非平移坐标时报告 Capture 失败。原生 View 与 ComposeView 作为同一页面的兄弟元素已覆盖。不能把此结果解释为所有 Compose 组件均已适配。

录制继续使用 100 ms 周期。基础原生图片配置仍为 256 px 上限和无损 PNG，本轮没有修改图片质量或采样率。回放图片用于检查受支持的绘制原语，不代表与手机屏幕逐像素一致。

## 验收与复现

| 检查 | 本轮结果 |
| --- | --- |
| 新迁移真机测试 | 5 项通过，覆盖容量终止、隐私、暂停恢复、列表、重建、页面往返和加密 |
| 原生迁移真机回归 | 2 项通过 |
| 历史 Compose 真机回归 | 2 项通过，分别运行混合页和输入页，输入页最后执行 |
| SDK 单元测试 | 14 项通过，0 跳过、0 失败 |
| 桌面回放测试 | 1 项通过，核对四份设备文件、渲染和正反向跳转 |
| 构建 | debug、仪器测试 APK、启用 R8 的 release APK 和可选适配器 release AAR 均通过 |
| lint 与依赖 | SDK 和适配器均无错误，分别有 6 项和 1 项警告；基础 SDK 无 Compose/AndroidX 依赖 |

`ComposeV3MigrationTest` 覆盖动态文本、Mask/Block、密码与默认输入、列表滚动及复用、暂停恢复、Activity 重建、连续两次录制、原生页面往返、混合绘制顺序、加密文件回读、导出按钮状态、FLAG_SECURE、裁剪与透明度。它不会将测试密钥写入归档。

容量用例登记 1,024 个标记，确认组合阶段不会抛错。SDK 在采样边界以 `SceneLimit` 正常终止并发布可读文件。超过容量的标记不进入适配器的登记表。

桌面 `ComposeMigrationPlaybackTest` 读取四份真机明文录制，核对隐私文本和阶段内容，并比较顺序渲染与倒序跳转的像素结果。输出 [Compose 控件页](../build/compose-migration-20261125/controls.png)、[混合页](../build/compose-migration-20261125/mixed.png)、[隐私切换](../build/compose-migration-20261125/privacy.png)和[页面往返](../build/compose-migration-20261125/navigation.png)。

在仓库根目录构建。`$serial` 必须来自 `adb devices` 中的已有设备，并允许 debug 应用执行 `run-as`。运行仪器测试时保持设备解锁。

设备的密码管理器可能在输入用例结束后弹出保存提示。本轮将历史输入用例放在最后，分三次运行设备测试（1 项、7 项、1 项），共 9 项通过。早期受锁屏、前台切换或系统提示干扰的运行不作为通过证据，也不用于性能判断。

```powershell
.\AndroidSessionReplay\gradlew.bat -p AndroidSessionReplay :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease :replay-sdk:testDebugUnitTest :replay-sdk:lintDebug :replay-compose:lintDebug :replay-compose:assembleRelease -PglideReplayTestInstall=true --console=plain
adb -s $serial install -r AndroidSessionReplay/app/build/outputs/apk/debug/app-debug.apk
adb -s $serial install -r AndroidSessionReplay/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s $serial shell am instrument -w -r -e class fun.abbas.replay.ComposeV3MigrationTest fun.abbas.replay.glidetest.test/androidx.test.runner.AndroidJUnitRunner
```

测试将明文文件保存在应用内部 `files/compose-migration/`，文件名为 `controls.vsc3`、`mixed.vsc3`、`privacy.vsc3` 和 `navigation.vsc3`。使用二进制安全的方式通过 `adb exec-out run-as` 导出，或使用本轮完整归档，再执行桌面验收。

```powershell
$env:VSC3_COMPOSE_MIGRATION_DIR = (Resolve-Path build/compose-migration-20261125).Path
.\SessionReplayPlayer\gradlew.bat -p SessionReplayPlayer :desktopApp:test --tests '*ComposeMigrationPlaybackTest' --console=plain
```

## 后续工作

API 19 真机验收继续暂缓。正式制品发布、原生主页面加密录制的实际强停与系统导出仍待完成。本轮不重做磁盘耗尽、长时内存或性能基线，也不扩展 Compose 图片和复杂绘制能力的承诺。

2026-11-25 后续更新：原生加密实际强停与系统导出已通过独立验收，见[专项报告](recording-v3-native-encrypted-force-stop.md)。API 19 真机、正式发布和 Compose 能力扩展仍待完成。
