# VSC3 加密专项审查

## 审查结论

2026-11-13 审查当前工作区的 `VSC3ENC1` 和 `VSC3ENC2`。范围包括文件密钥、nonce、块认证、按需读取、崩溃恢复和 SDK 加密入口。代码基于 `77ff789`，VSC3 实现含未提交改动。结论对应本轮工作区，发布时需关联实际制品。

内置加密实现与字节协议一致。现有向量和回归测试验证了密钥错误、块篡改、重排、跨文件移植、截断及随机跳转。审查未发现需要修改字节格式的问题。11 月 15 日补做了 Glide 页随机访问密钥试点，结果见下文。 [字节协议](visual-scene-v3-protocol.md)

## 密钥和 nonce

`VisualAesGcm` 要求调用方提供 32 字节随机访问密钥的独立副本。它使用 HKDF-SHA256 和文件级随机盐派生 32 字节 AES 密钥。`SecureRandom` 为每个新文件生成 32 字节盐。访问密钥副本和 HKDF 中间密钥在使用后清零，文件密钥数组在关闭时清零。桌面端打开文件后销毁持有的可移植密钥对象。JCA 提供器内部副本和桌面输入字符串的内存清理由运行时管理。 [VisualAesGcm.kt](../AndroidSessionReplay/replay-crypto/src/main/kotlin/fun/abbas/replay/crypto/VisualAesGcm.kt) · [VisualReplayPane.kt](../SessionReplayPlayer/desktopApp/src/main/kotlin/fun/abbas/session_replay_player/ui/VisualReplayPane.kt) · [RFC 5869](https://www.rfc-editor.org/rfc/rfc5869.html)

文件头、块头和块体分别使用域 `0`、`1`、`2`。块 nonce 由域和物理偏移构成。同一文件的串行 writer 只向前写入。写入或认证加密失败会将 writer 标记为失败，阻止继续追加或结束。容量检查发生在写入前，未使用的偏移仍可写 `END`。恢复只截断、同步和发布原文件。后续录制创建空文件并生成新盐。在内置提供器和单 writer 契约下，这些约束覆盖了正常写入、容量终止和崩溃恢复的 nonce 唯一性。 [VisualEncryption.kt](../AndroidSessionReplay/replay-format/src/main/kotlin/fun/abbas/replay/format/VisualEncryption.kt) · [VisualRecordingWriter.kt](../AndroidSessionReplay/replay-format/src/main/kotlin/fun/abbas/replay/format/VisualRecordingWriter.kt) · [NIST SP 800-38D](https://csrc.nist.gov/pubs/sp/800/38/d/final)

## 认证、读取和恢复

| 审查项 | 核对结果 |
| --- | --- |
| 文件头、位置和块顺序 | 文件头标签绑定魔数和盐。块头和块体的认证数据同时包含文件头、块偏移和原始块头。错密钥、跨文件移植和改变块位置会触发认证失败。 |
| 长度和解压 | 读取器先验证块头标签，再用已认证的长度分配缓冲区。存储长度和解压长度均受 1 MiB 块上限约束。块体认证通过后才解压和解析。 |
| 索引与结束 | `END` 的标签覆盖结束原因、最终提交和索引定位。普通打开验证尾部和已访问的索引路径。历史块随读取验证。待发布文件恢复扫描全部事务，并校验场景和资源依赖。 |
| 认证失败与截断 | 完整认证区域校验失败时拒绝发布。真实截断且已有认证提交时，只发布通过验证的前缀，状态为 `RecoveredPartial`。缺少认证提交时报告 `VisualEncryptedTruncated`。缺少密钥时保留待发布文件。 |
| 明文降级 | SDK 在创建录制前检查 API 24 和提供器能力。请求加密且能力不可用时返回 `Unsupported`。加密待发布文件按文件名或魔数选择加密读取。带密钥打开明文会失败。 |

代码见 [VisualBlocks.kt](../AndroidSessionReplay/replay-format/src/main/kotlin/fun/abbas/replay/format/VisualBlocks.kt)、[VisualRecordingReader.kt](../AndroidSessionReplay/replay-format/src/main/kotlin/fun/abbas/replay/format/VisualRecordingReader.kt)、[PendingVisualFiles.kt](../AndroidSessionReplay/replay-sdk/src/main/java/fun/abbas/replay/sdk/PendingVisualFiles.kt) 和 [VisualReplay.kt](../AndroidSessionReplay/replay-sdk/src/main/java/fun/abbas/replay/sdk/VisualReplay.kt)。

文件会暴露块类型、位置和长度。持有访问密钥的人具备解密和生成同格式文件的能力。独立文件也无法证明它仍是原始完整文件。需要证明完整会话时，调用方必须检查认证后的 `Finished` 状态。接受 `RecoveredPartial` 的调用方只接收已验证的前缀。

## 11 月 15 日试点

- 内置提供器将错误的密钥长度报告为 `IOException`。混合批次回归先复现了整批中止，修复后密文原件保留，其他录制正常发布。SDK 14 项和加密 11 项测试通过。 [回归测试](../AndroidSessionReplay/replay-sdk/src/test/java/fun/abbas/replay/sdk/PendingVisualFilesTest.kt)
- Glide 页在录制前生成并显示本次的 32 字节随机访问密钥，用户单独保存。录制和恢复使用独立密钥副本，导出只写回放文件。强停重启后，在「恢复加密录制」中输入原密钥。 [GlideReplayActivity.kt](../AndroidSessionReplay/app/src/main/java/fun/abbas/replay/GlideReplayActivity.kt)
- Android 9 真机加载图片时复现了 `Bitmap.copyPixelsToBuffer` 的原生崩溃。将宽高先送入摘要，再从缓冲区起始位置复制并计算像素摘要。修复后同一设备生成 31,816 字节密文。 [SceneWriter.kt](../AndroidSessionReplay/replay-sdk/src/main/java/fun/abbas/replay/sdk/SceneWriter.kt)
- Android 16 真机通过正常停止和强停重启。缺少密钥或使用另一轮的有效密钥时，待恢复文件的字节保持一致。使用原密钥后发布认证前缀。系统文件选择器导出的两份文件分别为 37,226 和 47,864 字节，与应用发布的文件逐字节一致。桌面测试用各自的密钥打开，确认正常结束或 `RecoveredPartial`，渲染 A、B 两张图片并完成随机跳转。 [桌面结果](../build/vsc3-glide-encryption-api36/desktop-results.xml)
- Android 7.0（API 24，x86_64 AVD）用同一 APK 通过上述流程，导出的两份文件分别为 29,046 和 28,506 字节。另用 smoke APK 请求加密但省略提供器，SDK 返回 `Unsupported`，录制目录为空。 [桌面结果](../build/vsc3-glide-encryption-api24/desktop-results.xml) · [缺失提供器结果](../build/vsc3-glide-encryption-api24/unsupported.txt)

试点使用 `-PglideReplayTestInstall=true` 构建的 debug APK，SHA-256 为 `c6c7b483f6c8e23185a26124ef3ee0855238e3e1ba15156f0b8e05fbef49cae3`。API 24 的 smoke debug APK 哈希为 `534c49d8d2e88f12423de3f73b9a7e486a7cf28c73c245c2ef8393f8ef4269dc`。桌面复验时各保留 2 项测试结果，0 失败、0 跳过。验收覆盖 Glide 试点和 debug 制品，其他录制入口与正式制品留待迁移验收。

复现时从主页面进入 Glide 页，选择「开始加密录制」并单独保存密钥。加载 A、B 两张图后停止录制，通过「导出回放」保存文件。另开一轮录制，加载两张图后执行 `adb shell am force-stop fun.abbas.replay.glidetest`。重开应用后，依次用空密钥、另一轮密钥和原密钥尝试恢复。导出恢复结果并在桌面播放。

## 11 月 13 日验证

11 份独立生成的黄金向量校验通过。JVM 测试通过 56 项，含格式 29 项、加密 11 项、SDK 13 项和桌面 3 项，0 失败、0 跳过。桌面复验使用 Android 16 密文录制归档和 Android 12 磁盘写满恢复归档，覆盖密文随机跳转、标签篡改和密钥输入重试。本轮使用归档文件，设备端录制和 API 24 兼容性仍待复测。

```powershell
python tools/generate_vsc3_vectors.py --check
$env:VSC3_LONG_RECORDING = (Resolve-Path build/vsc3-long-api36-720/long.vsc3).Path
.\AndroidSessionReplay\gradlew.bat -p AndroidSessionReplay :replay-format:test :replay-crypto:test :replay-sdk:testDebugUnitTest --rerun-tasks --console=plain
$env:VSC3_ENCRYPTED_SMOKE_DIR = (Resolve-Path build/vsc3-encrypted-api36).Path
$env:VSC3_ENCRYPTED_DISK_FULL_DIR = (Resolve-Path build/vsc3-enospc-encrypted-api31-repeat).Path
.\SessionReplayPlayer\gradlew.bat -p SessionReplayPlayer :desktopApp:test --tests '*VisualEncryptedOpenUiTest' --tests '*VisualDesktopSessionTest.*ncrypt*' --rerun-tasks --console=plain
```
