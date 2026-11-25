# VSC3 1.0.0-rc.1 发布说明草案

## 当前状态

本文件是候选版本草案，尚未对外发布。2026-11-25 已完成[本地发布前检查](recording-v3-release-preflight.md)。基础 SDK 声明 minSdk 19，但 VSC3 的 API 19 真机验收仍暂缓。不能将编译、lint 和 D8 通过解释为 Android 4.4 运行验收完成。

共享 API 文档的历史跨模块链接已清理。候选制品重新检查后，源码提交与制品哈希记录在发布前检查的候选版本绑定中。

## 变化

新录制入口为 `VisualReplay`。它直接采集视觉场景，只写 VSC3 容器，支持独立二进制图片资源、有界队列、容量终止、提交前缀恢复及可选认证加密。播放器按需读取视觉场景，不要求先展开旧完整节点树。

原生主页面、详情页、Compose 控件页和混合页已迁到新入口，并验证暂停恢复、窗口、隐私和页面切换。原生加密录制已通过实际强停、主页面密钥恢复、系统导出及桌面回放。设备证据见[原生迁移](recording-v3-native-migration.md)、[Compose 迁移](recording-v3-compose-migration.md)和[加密实际强停验收](recording-v3-native-encrypted-force-stop.md)。

Compose 是可选适配器，最低版本为 API 24。当前覆盖显式标记的普通文本、填充和隐私遮挡。Compose 图片、富文本、交错 AndroidView 和复杂变换尚未支持。应用须正确提供采集祖先关系、绘制顺序与内部透明度。

## 候选依赖

以下坐标目前用于本地候选仓库。实际远端发布后才能从远端解析。

```kotlin
dependencies {
    implementation(platform("io.github.abdulla-abs:replay-bom:1.0.0-rc.1"))
    implementation("io.github.abdulla-abs:replay-sdk")

    // 按应用需要选择。
    implementation("io.github.abdulla-abs:replay-crypto")
    implementation("io.github.abdulla-abs:replay-compose")
}
```

BOM 只提供版本约束，不主动加载可选库。基础 SDK 的运行依赖为 format、共享 API、Kotlin 标准库及 annotations，不包含 AndroidX、Compose、Protobuf、协程或旧 runtime。

`session-replay-api-base` 也升级到 `1.0.0-rc.1`。已发布的 `0.2.0` 缺少新录制器所需的隐私修订方法，不应强制降级共享 API，或用旧 AAR 手工替换传递依赖。

## 集成迁移

从旧 `SessionReplay` 配置与启动入口迁到 `VisualReplay.start`。新配置固定写当前 VSC3 容器，按输出目录创建唯一文件，不沿用旧格式枚举或覆盖文件名。保留旧文件原件，历史格式由播放器或独立导入工具消费。

在主线程启动会话，显式绑定 Activity、Dialog 或 PopupWindow。宿主退出时解除绑定，应用按前后台状态调用暂停与恢复。终止回调区分成功发布与 Capture、Write、Publish 失败；失败时按返回状态处理保留的待发布文件。

基础 SDK 默认明文录制，示例页面默认请求加密。应用需要加密时，应提供密钥实现，并显式选择 `EncryptedPortable`。Android SDK 的加密入口要求 API 24 及可用提供器；能力不可用时返回 `Unsupported`，不降级为明文。密钥应与录制分开管理。

选择 Compose 适配器时，将同一 `VisualComposeCapture` 实例传给配置与界面标记。具体边界见 [Compose 迁移验收](recording-v3-compose-migration.md)。仅原生页面的 API 19 应用无需引入 Compose。

## 保留事项

旧 runtime、旧临时文件恢复和混装保护继续保留。VSC3 通过分段恢复并不代表旧 `.tmp/.bak` 文件可以用新规则处理。API 19 真机验收、正式签名与远端发布仍待完成。本候选说明不新增性能收益承诺。
