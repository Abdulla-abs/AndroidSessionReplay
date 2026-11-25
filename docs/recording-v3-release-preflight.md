# VSC3 候选制品发布前检查

## 结论与边界

2026-11-25。本轮完成本地发布、制品检查和独立消费端构建。候选版本暂定为 `1.0.0-rc.1`。本轮没有发布 Maven Central，没有调用 GPG 签名，也没有创建或使用模拟器。

检查发现，共享 API 已发布的 `0.2.0` 缺少当前录制器调用的 `ReplayPrivacy.revision()`。因此，共享 API 与四个 VSC3 模块、独立 BOM 一起纳入新候选版本。继续让新 SDK 依赖远端 `0.2.0` 会存在运行时缺方法的风险。

**本地发布前检查通过，正式发布条件尚未全部满足。** API 19 真机验收仍暂缓，远端凭据、GPG 签名和实际上传未验证。旧 runtime、历史文件恢复和混装保护继续保留。

源码内容和制品 SHA-256 见[最终检查清单](../build/vsc3-release-preflight-20261125-doc-clean/preflight.json)。提交后的源码提交、树和制品绑定见[候选版本绑定](../build/vsc3-release-preflight-20261125-doc-clean/release-binding.json)。候选说明与集成方式见[发布说明草案](recording-v3-release-notes.md)。

## 候选制品

以下制品使用 group `io.github.abdulla-abs`，版本均为 `1.0.0-rc.1`。

| 制品 | 主要文件 | 平台边界 |
| --- | --- | --- |
| `replay-sdk` | AAR，108,840 字节 | minSdk 19，基础录制与恢复；不依赖 AndroidX、Compose 或旧 runtime |
| `replay-format` | JAR，129,487 字节 | JVM 字节码版本 52，容器、场景与读写接口 |
| `replay-crypto` | JAR，6,326 字节 | JVM 字节码版本 52；Android SDK 的加密入口仍要求 API 24 及可用提供器 |
| `replay-compose` | AAR，22,285 字节 | minSdk 24，可选的显式 Compose 适配器 |
| `session-replay-api-base` | AAR，55,405 字节 | minSdk 19，包含隐私修订接口的共享契约 |
| `replay-bom` | POM 与 Gradle 元数据 | 统一上述五个库的候选版本，不主动引入可选模块 |

五个库均生成源码 JAR 和包含 HTML 页面的 API 文档 JAR。所有候选制品均包含完整的 POM 名称、说明、许可证、开发者和 SCM 元数据。新 BOM 与历史 `session-replay-bom` 分开，避免将两个版本体系混在一起。

## 已发布共享 API 的核对

本轮下载了 [Maven Central 上的共享 API 0.2.0](https://repo.maven.apache.org/maven2/io/github/abdulla-abs/session-replay-api-base/0.2.0/session-replay-api-base-0.2.0.aar)。其 SHA-256 为 `a58fa11fd20fb526c9d201ec35c90388d7969466e3e5db8c91e3cd0af7bf0332`。

远端与当前候选均包含 47 个 class。`ReplayPrivacy` 和 `ReplayPrivacyKt` 的字节不同。`javap` 确认远端缺少 `public static final long revision()`，候选包含该方法。原始文件及接口输出保存在检查目录的 `published-api-baseline/` 中。

新 SDK 的 POM 和 Gradle 元数据现在都指向 `session-replay-api-base:1.0.0-rc.1`。独立消费端检查会拒绝共享 API 版本偏离候选版本，也会拒绝 `ASR` 或 `unspecified` 这类错误发布坐标。

## 原有 BOM 与 protocol 改动

工作区原有改动为历史 BOM 添加签名，为 protocol 添加源码、Javadoc 和 POM 元数据。它们属于发布配置补全，不修改录制逻辑。

本轮保留这些补全，并将签名策略统一到共享脚本。protocol 的脚本路径按模块目录解析，保证 Android 与桌面两个 Gradle 宿主都能使用。历史制品只在独立的 `historical-review-maven/` 目录复建检查，不进入 VSC3 候选仓库。

Maven Central 已有 `session-replay-bom:0.2.0` 和 `session-replay-protocol:0.2.0`。这些变更不能通过覆盖旧版本交付；未来维护历史制品时需要确定新的版本。本轮六个候选制品不依赖历史 protocol 或旧 runtime。

## 消费端与制品检查

独立工程位于 `tools/vsc3-consumer-fixture`，没有包含源码工程、复合构建或库的 `project(...)` 依赖。测试库的 group 只从本轮新建的本地 Maven 仓库解析。

| 检查 | 结果 |
| --- | --- |
| 基础 SDK 消费端 | minSdk 19，debug 与启用 R8 的 release 构建通过 |
| 加密消费端 | minSdk 24，SDK 加 crypto，debug 与 R8 release 构建通过 |
| Compose 消费端 | minSdk 24，SDK 加适配器、Foundation 和 Activity 集成，debug 与 R8 release 构建通过 |
| Gradle 元数据与纯 POM | 三种消费端分别验证，两种模式共 12 个构建组合通过 |
| 基础依赖 | 仅 BOM、SDK、format、共享 API、Kotlin 标准库及 annotations；未解析 AndroidX、Compose、协程、序列化库、crypto 或旧 runtime |
| AAR 与 JAR | 检查最低系统版本、源码包、API 文档及 JVM 字节码版本，均通过 |
| 基础消费端 lint | 无错误；有示例图标、文本国际化两项警告 |
| 桌面宿主 | 主代码和测试代码编译通过，JVM 共享模块保持可用 |
| 相关单元回归 | format 29 项、crypto 11 项、SDK 14 项、protocol 31 项，无失败或跳过；未变更的测试结果由 Gradle 缓存复用 |

共享 API 中引用旧 facade 的悬空 KDoc 链接已清理，文档保留历史接口归属，并澄清保护策略不绑定旧文件扩展名。最终发布日志没有未解析链接警告；检查脚本会拒绝包含这类警告的候选文档。消费端构建仍有工具链弃用提示，桌面保留已有剪贴板 API 弃用提示，不能宣称所有工具输出均无警告。本轮没有运行设备版消费端，API 19 APK 构建成功不能替代 Dalvik 真机验收。

## 本地发布与签名

`LocalBuild` 发布始终跳过签名，供无私钥环境复验。`CentralPortal` 发布任务进入任务图时，签名变为必需，并使用原有 GPG 配置。此策略使用 Gradle 的 `setRequired` 和 `onlyIf`，参考 [Gradle 签名文档](https://docs.gradle.org/9.4.1/userguide/signing_plugin.html)。

本轮只验证本地路径。没有读取或测试私钥，没有验证远端发布账号，也没有上传或关闭远端暂存库。实际发布须绑定最终源码提交、版本和新生成的已签名制品，不直接上传本轮未签名检查目录。

## 复现

在仓库根目录执行。脚本使用现有 Android SDK 和 Gradle wrapper，不调用任何设备或模拟器命令。输出目录必须为空。

```powershell
python tools/run_vsc3_release_preflight.py build/vsc3-release-preflight-new-run
```

脚本将六个候选制品发布到输出目录的 `maven/`，将历史元数据检查放在另一目录。随后验证 POM、Gradle 元数据、源码、文档、最低版本和已发布 API 基线，再构建两种元数据模式下的消费端，最后检查桌面宿主。

输出包括候选 Maven 仓库、12 份消费端 APK、依赖报告、构建日志及 `preflight.json`。脚本固定使用本地发布任务，Maven Central 只用于读取已发布的基线制品。`release-binding.json` 在最终提交后生成，绑定该提交与已检查的制品，不属于远端发布记录。

## 正式发布前仍需完成

- 完成 API 19 真机验收，或明确保留候选版本状态及未验收范围。
- 确定对外发布的最终版本；源码与本地 `1.0.0-rc.1` 制品已固定，版本或源码改变时需要重新检查。
- 在获准发布后，验证真实 GPG 签名、远端凭据及上传结果。

历史 runtime 的删除仍以替换验收完成为条件，本轮不删除。
