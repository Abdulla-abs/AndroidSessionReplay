# Replay 跨设备加密与本地访问控制实施方案

状态：**Demo 默认加密、接入文档与 release APK 人工跨设备闭环已完成，并随 `0.1.2` 发布；ASRENC02 分块 AEAD 与跨项目 fixture 回归已完成。服务器上传暂不实施；API 24–25 Os.link 为非阻塞兼容性历史待办**

优先级：**已完成（加密专项）；后续仅按独立 P2 立项修改**

前置能力：Replay Format v1、原子写入、文件完整性校验、`.replay.tmp` 恢复、文件大小限制、View/Compose 结构化隐私均已完成。

## 0. 实施进度（2026-09-09）

已完成：

- Envelope v1（`ASRENC01`）常量、AAD、portable AES-256-GCM wrap/unwrap
- Android `recorder/crypto/*`：`ReplayPortableKey`、`PreparedEncryptionSession`、`ReplayEnvelopeWriter`、Keystore LRK、完整性校验
- Recorder：`startEncrypted` / `EncryptedReplayOutput`、预算扣除 overhead、`.replay.enc.tmp` pending recovery（含 `NeedsPortableKey`）
- Player：`ReplayContainerDetector`、`EncryptedReplaySource`、Desktop 密钥输入与加密/明文状态
- JVM 单元测试：Android crypto + Player crypto
- `ReplayPortableEncryptionInstrumentedTest`：API 28 真机 **10/10 PASSED**（NIO no-replace、final 不覆盖、recovery 竞态、PAK 长期持有、正常/中断/缺 PAK 恢复）
- CrossProjectFixtureRunner 解密路径：`ReplayContainerDetector.open` / `decodeDocument` + `FixtureReplayInput` + `CrossProjectFixtureRunnerEncryptionTest`
- **ASRENC01 内层双格式**：JSON Format v1 与 ASRP Protobuf v1（`payload` / `contentType`）；旧 envelope 无 `payload` 时按 JSON
- 跨项目 fixture：`android-wire-protobuf.replay.enc`（Android Writer → Desktop 打开）
- Demo 默认 `startEncrypted` + Export PAK / Export replay file；fixture/instrumented 明文入口通过 `EXTRA_PLAINTEXT_RECORDING` / `*.replay` 保留
- 生产接入章节（本文 §17）
- Demo release：`FileProvider` + Save as… / Share… 导出私有目录中的 `.replay.enc`（无需 `run-as`）
- 人工端到端闭环：release APK 录制 → 导出 `.replay.enc` 与 PAK → Desktop Player 成功打开
- 当前仅支持本地文件导出和跨设备离线打开；服务器上传、远程播放、分片重试及服务端保留/删除策略不在本专项范围内

审查修复（真机前 / 真机中）：

- 加密 pending recovery：已有 final 且无法验证时不再覆盖；`moveIfAbsent` 在竞态下目标存在也失败
- `prepare()` 不销毁调用方长期 PAK；`withAcquiredPortableKey` 消费并销毁 provider 副本
- `android.util`/`java.util` Base64 改为 Kotlin stdlib URL-safe；`AtomicFileMoves` 兼容 minSdk 24
- envelope 读取先检查 `length` 再有界读入
- start 失败路径无条件 `destroySecrets()`
- Keystore LRK wrap：`randomizedEncryptionRequired=true` 时必须使用 Keystore 生成的 GCM IV，禁止调用方自备 nonce

待补齐：

- API 24–25 真机 / 模拟器补测 `Os.link` + `Os.remove` 的 `moveIfAbsent` 路径（当前仅连到 API 28）——**非阻塞兼容性待办，不阻塞 `v1.0.0-rc.1`，稳定性观察期内不改加密链路**

本步此前已完成（CrossProjectFixtureRunner）：

- `ReplayContainerDetector.open`：magic 检测 → 明文 / `EncryptedReplaySource`；缺 PAK → `PortableKeyRequired`（NeedsPortableKey）
- `FixtureReplayInput` + `--portable-key` / `--portable-key-file`（`FixturePortableKeyArgs`）
- `CrossProjectFixtureRunner` 经 open 读盘；解密明文仅内存
- `CrossProjectFixtureRunnerEncryptionTest`：正确/错误/缺 PAK、明文兼容、篡改、超限、非法 JSON

## 1. 决策与目标

Replay 的常规使用方式是从录制设备导出，在另一台设备甚至另一平台的 Player 中打开。因此本专项采用“可移植加密封装”，不采用仅由 Android Keystore 持有内容密钥的设备绑定方案。

目标：

- Android Recorder 默认生成加密文件，不把 Replay JSON 明文写入磁盘。
- Windows/JVM Player 可以使用独立传递的可移植访问密钥解密并播放。
- 每个文件使用独立随机数据加密密钥（DEK）和 nonce。
- Android Keystore 只增加一个本机恢复钥匙槽，用于异常 finalize 后自动恢复 `.tmp`；它不是跨设备解密的必要条件。
- 加密提供机密性、完整性和来源于密钥持有者的认证失败检测。
- 内部明文仍是冻结的 Replay Format v1 JSON；加密封装单独版本化，不把 Replay Format 提升为 v2。
- 旧的明文 `.replay` fixture 和 Player 兼容性测试继续工作，但 Player 明确标记其为“未加密”。

本专项不包含：

- 网络上传、分片、重试和服务端鉴权；
- 用户账号、组织成员或 RBAC；
- 密钥通过聊天、邮件、剪贴板或二维码传递的产品 UI；
- 云端 KMS、接收方公钥或密钥撤销服务；
- 截图关键帧和截图像素脱敏；
- 对已经泄漏的明文文件进行追溯保护。

## 2. 威胁模型

### 2.1 本阶段保护

- Replay 文件被复制、备份、上传到错误位置或被无授权人员获得。
- 文件内容或封装头被修改、截断、拼接或替换。
- Android 外部共享目录中的文件被其他有存储访问权的程序读取。
- 文件跨设备传输后，仅持有文件但没有访问密钥的人尝试打开。
- `.replay.enc.tmp` 在 finalize 中断后残留。

### 2.2 本阶段不保护

- 录制 App 进程、Player 进程或操作系统已经被攻击者完全控制。
- 攻击者同时获得加密文件和通过同一渠道明文发送的访问密钥。
- 用户在 Player 中打开文件后主动导出、截图或复制解密内容。
- 弱口令的离线穷举；P0 不以人类口令直接作为访问密钥。
- UI 文本在进入 Recorder 隐私策略之前已经被其他 SDK 或日志泄漏。

## 3. 密钥模型

### 3.1 三类密钥

```text
Portable Access Key（PAK，外部提供的 256-bit 随机密钥）
                         ↓ AES-256-GCM wrap
每文件随机 Data Encryption Key（DEK，256 bit）
                         ↓ AES-256-GCM
Replay Format v1 JSON 明文

Android Keystore Local Recovery Key（LRK，不可导出）
                         ↓ AES-256-GCM wrap
同一个 DEK（仅本机恢复用途）
```

- **PAK**：跨设备能力的根。由接入方在录制前通过 `SecureRandom` 生成，通过独立安全渠道交给目标 Player。可以按用户、工单或一次导出生成，但不得硬编码进 App。
- **DEK**：每个 Replay 新生成一次，不复用。只在录制会话和解密会话内存中短暂存在。
- **LRK**：由 Android Keystore 生成和保存，不可导出，只能在原 App 安装中用于包装/解包 DEK。

PAK 与 LRK 都不直接加密 Replay 内容；它们分别生成独立 key slot，包装同一个 DEK。这样未来可以增加接收方公钥或云 KMS slot，而不重新加密大文件内容。

### 3.2 为什么 P0 使用随机访问密钥而不是口令

P0 的 PAK 固定为 32 个随机字节，外部文本形式为无 padding 的 Base64URL（43 个字符）。这避免把文件安全性降到人类口令强度，也避免 Android 与不同 Player 在 Unicode 正规化和口令编码上的差异。

口令模式保留为后续兼容 key slot：

- 类型：`argon2id-passphrase-v1`
- KDF：Argon2id v1.3
- 推荐基线：64 MiB、3 次迭代、4 lanes、16-byte 随机 salt、32-byte 输出
- 实际参数必须经过最低支持 Android 设备和 Desktop 基准测试，并写入 slot；Reader 对参数设置上限后才运行 KDF，防止恶意文件触发内存/CPU 拒绝服务。

口令 slot 不作为本专项完成门槛。若以后实现，应使用同一套官方 test vectors 验证 Android/JVM 输出一致，不能自行改用 PBKDF2 后仍声称兼容。

### 3.3 密钥生命周期

- API 不接受 `String` 密钥，不把 PAK 放进 `ReplayRecorderConfig`、Bundle、Intent、日志或异常文本。
- `ReplayPortableKey` 使用私有 `ByteArray` 副本，实现 `AutoCloseable`/显式 `destroy()`；使用完成后覆盖数组。
- Recorder 在 start 时立即生成 DEK、构建 portable/local slots，然后销毁传入的 PAK 副本；录制期间只保留 DEK。
- finalize 或失败清理时覆盖 DEK、明文 UTF-8 buffer 和中间包装密钥的可变数组。JVM/ART 不能保证所有内部副本可擦除，文档不得宣称“内存取证绝对安全”。
- Player 解密结束或加载失败时同样销毁 PAK、DEK 和明文 byte buffer。
- 禁止生成 `.key` 邻接文件；文件和密钥放在一起等同于没有加密。

## 4. 加密封装版本与布局

| Envelope | 状态 | 内容布局 | 内存语义 |
| --- | --- | --- | --- |
| ASRENC01 / version 1 | 兼容读取、固定 fixture | 单一 `ciphertext || tag` | 部分 JCA Provider 可在 `doFinal()` 缓冲完整明文；不承诺固定内存 |
| ASRENC02 / version 2 | 新 Recorder 默认写入 | 重复的已认证 AES-GCM chunks | 每块最大 64 KiB；认证后才向 payload validator 暴露明文 |

两种 envelope 都使用 `.replay.enc`，并独立于冻结的 Replay Format v1 版本化。

### 4.1 ASRENC01（兼容）

#### 文件名与格式关系

- 加密文件扩展名：`.replay.enc`
- 明文兼容文件扩展名：`.replay`
- 加密封装标识：`android-session-replay-encrypted`
- 加密封装版本：`1`
- 内部内容类型：`application/vnd.android-session-replay+json;version=1`

加密封装不是 Replay Format v2。成功解密后得到的字节必须是一个完整、合法的 Replay Format v1 JSON 文档，并继续由现有 `JsonReplayDecoder` 和 `ReplayValidator` 校验。

#### 二进制布局

```text
offset  size       内容
0       8          ASCII magic: ASRENC01
8       4          headerLength，unsigned 32-bit big-endian
12      N          UTF-8 JSON header（N = headerLength）
12+N    remaining  AES-256-GCM ciphertext || 16-byte authentication tag
```

限制：

- `headerLength` 必须在 `1..16384`。
- 文件必须至少包含 prefix、header 和 16-byte GCM tag。
- Reader 先检查物理文件上限和 header 上限，再分配内存或调用密码学函数。
- 不允许 magic、header length 或 header 后出现未认证的尾随数据。

#### Header

示例：

```json
{
  "envelope": "android-session-replay-encrypted",
  "version": 1,
  "fileId": "Base64URL-16-random-bytes",
  "contentType": "application/vnd.android-session-replay+json;version=1",
  "payload": {
    "format": "json",
    "version": 1
  },
  "cipher": {
    "name": "AES-256-GCM",
    "nonce": "Base64URL-12-random-bytes",
    "tagBytes": 16
  },
  "keySlots": [
    {
      "id": "portable-1",
      "type": "portable-key-aes256gcm-v1",
      "nonce": "Base64URL-12-random-bytes",
      "wrappedDek": "Base64URL-48-bytes"
    },
    {
      "id": "android-local-1",
      "type": "android-keystore-aes256gcm-v1",
      "keyAlias": "session-replay-local-v1",
      "nonce": "Base64URL-12-random-bytes",
      "wrappedDek": "Base64URL-48-bytes"
    }
  ]
}
```

Protobuf 内层示例：`contentType` 为 `application/vnd.android-session-replay+protobuf;version=1`，且 `payload.format` 为 `protobuf`。旧文件可省略 `payload`，此时按 JSON 解密。

规则：

- `fileId` 是每文件 16-byte 随机值，不包含 recording ID、设备 ID、用户 ID、时间或路径。
- content、portable slot 和 local slot 各自使用独立 12-byte 随机 nonce。
- 同一 key 下禁止复用 nonce；所有随机值使用平台 `SecureRandom`。
- `wrappedDek` 是 32-byte DEK 经 AES-GCM 后的 32-byte ciphertext + 16-byte tag。
- P0 Writer 必须生成且只生成一个 `portable-key-aes256gcm-v1` slot；Android 可额外生成一个 local slot。
- Player 必须忽略未知 slot type，但如果没有可用 slot，应返回 `NoSupportedKeySlot`。
- Header 不包含 Activity、包名、设备型号、录制时间、文件原名或任何业务元数据。

#### AAD

Content encryption 的 AAD 必须是以下原始字节的精确拼接：

```text
magic[8] || headerLengthBE[4] || headerUtf8[N]
```

因此 header 的任何变化都会导致 content authentication 失败。

每个 DEK wrap 的 AAD 使用固定的、带长度前缀的二进制编码：

```text
magic
|| uint16BE(fileId.length) || fileIdRaw
|| uint16BE(slotIdUtf8.length) || slotIdUtf8
|| uint16BE(slotTypeUtf8.length) || slotTypeUtf8
|| ASCII("dek-wrap-v1")
```

禁止依赖 JSON 对象字段顺序或把“重新序列化后的 JSON”作为 slot AAD。Writer/Reader 共用同一个 `KeySlotAad` 纯函数及固定 test vectors。

### 4.2 ASRENC02（默认写入）

ASRENC02 的 prefix 和 header length 编码与 ASRENC01 相同，但 magic 为 `ASRENC02`、header `version` 为 `2`，且 `cipher.chunkBytes = 65536`。body 由一个或多个 chunk 组成：

```text
u32be plaintextBytes
u32be ciphertextBytes       // plaintextBytes + 16
ciphertext || 16-byte tag
```

每块的 nonce 为 12-byte base nonce 的最后 8 bytes 与 chunk sequence XOR；AAD 为 `headerUtf8 || uint64BE(sequence) || uint32BE(plaintextBytes)`。Reader 必须先对该 chunk `doFinal()` 完成认证，才可将其明文交给 JSON / Protobuf validator；必须 drain 到 EOF 以认证所有 chunks。chunk framing、长度、截断或 tag 错误均归类为 `InvalidKeyOrCorruptEnvelope`。

## 5. 密码学参数

### 5.1 内容加密

- 算法：`AES/GCM/NoPadding`
- DEK：256 bit
- nonce：96 bit，密码学随机，每文件唯一
- tag：128 bit
- AAD：完整 envelope prefix + 原始 header bytes

使用平台 JCA `Cipher` 实现。除 Android Keystore 操作外不固定 provider，避免不同 Android/JVM provider 的兼容性问题。

### 5.2 DEK 包装

- portable slot：PAK 作为 256-bit AES key，用独立 AES-GCM nonce 包装 DEK。
- local slot：Android Keystore 中的 256-bit AES key，用独立 AES-GCM nonce包装 DEK。
- wrap tag 固定 128 bit。
- 解包失败统一映射为 `InvalidKeyOrCorruptEnvelope`，不得通过错误文案区分“密码错误”和“tag 被篡改”。

### 5.3 Android Keystore

LRK 配置：

```text
algorithm: AES
keySize: 256
purposes: ENCRYPT | DECRYPT
blockMode: GCM
padding: NONE
randomizedEncryptionRequired: true
userAuthenticationRequired: false
```

不要求 StrongBox，确保 API 24 和无 StrongBox 设备可用。Keystore 初始化失败不得降级为硬编码密钥：仍可生成只有 portable slot 的文件，但本机自动 `.tmp` 恢复不可用，并通过内容无关的诊断状态报告。

## 6. Android 公共 API

新增概念接口：

```kotlin
fun interface ReplayPortableKeyProvider {
    fun acquire(): ReplayPortableKey
}

class ReplayPortableKey private constructor(...) : AutoCloseable {
    companion object {
        fun generate(): ReplayPortableKey
        fun decodeBase64Url(value: CharArray): Result<ReplayPortableKey>
    }

    fun encodeBase64Url(destination: Appendable)
    override fun close()
}

data class EncryptedReplayOutput(
    val directory: File,
    val fileName: String = "session.replay.enc",
    val portableKeyProvider: ReplayPortableKeyProvider,
    val enableLocalRecoverySlot: Boolean = true,
)
```

Recorder 增加加密 start 入口；旧 `start(ReplayOutput)` 保留给测试与显式兼容模式，但标记为 plaintext，并在文档中不再作为生产推荐路径。

API 规则：

- 文件名必须以 `.replay.enc` 结尾，并继续拒绝路径分隔符、`.`、`..` 和 canonical path 逃逸。
- 默认目录由 SDK helper 指向 `context.noBackupFilesDir/replays` 或 `context.filesDir/replays`，而不是公共外部目录。
- 自定义目录仍允许，但调用方必须显式选择；SDK 返回 `isAppPrivateStorage` 诊断值。
- `ReplayFile` 增加 `protection = EncryptedPortable`，但不包含 key、key fingerprint 或 header 内容。
- callback、listener、metrics 和日志不得包含 PAK、DEK、wrapped DEK、nonce、header JSON 或解密后的内容。
- SDK 不自动把访问密钥写入剪贴板、文件、SharedPreferences 或 Bundle。

## 7. Writer 集成

### 7.1 新组件

```text
recorder/crypto/
├── ReplayEnvelopeModels.kt
├── ReplayEnvelopeCodec.kt
├── ReplayEnvelopeWriter.kt
├── ReplayKeyWrapper.kt
├── AndroidLocalKeyStore.kt
├── ReplaySecret.kt
└── ReplayEnvelopeIntegrityChecker.kt
```

- `ReplayEnvelopeCodec`：严格解析/编码 prefix 与 header，不负责 Replay JSON。
- `ReplayEnvelopeWriter`：流式 AES-GCM 写入、fsync、验证和原子替换。
- `ReplayKeyWrapper`：portable slot 的平台无关 AES-GCM wrap/unwrap。
- `AndroidLocalKeyStore`：唯一允许显式指定 `AndroidKeyStore` provider 的组件。
- `ReplaySecret`：可清理的敏感 byte buffer。
- `ReplayEnvelopeIntegrityChecker`：验证 envelope 结构、GCM tag 和内部 Replay v1。

### 7.2 finalize 顺序

```text
RecordingSessionBuffer.buildDocument
  → ReplayWriterValidator.validate(document)
  → JSON serializer 产生 UTF-8 明文流/受限 buffer
  → AES-GCM 写入 .replay.enc.tmp
  → flush + fd.sync
  → 使用当前 DEK 解密认证并校验内部 Replay v1
  → atomic move 到 .replay.enc
  → 再次认证最终文件
  → 清理 DEK 与明文 buffer
```

禁止先写明文 `.replay.tmp` 再加密。加密 temp 从第一个落盘字节开始就必须是 envelope。

### 7.3 内存与流式边界

ASRENC02 在 envelope 写入与完整性校验期间以 64 KiB chunk 工作。ASRENC01 是兼容路径，不能因单一 GCM tag 宣称固定明文内存。当前 Recorder 在 finalize 时仍可能构造完整 JSON `String` 和 `ByteArray`；本专项至少做到：

- 磁盘上无明文；
- GCM 通过 `CipherOutputStream` 或显式 chunk update 流式写密文；
- 不额外构造 Base64 或第二份明文 String；
- 所有明文 byte buffer 在 finally 中覆盖。

将 kotlinx.serialization 改造成真正 streaming JSON Writer 可作为后续优化，不把“JVM String 可完全擦除”写入安全承诺。

### 7.4 文件大小预算

`maxFileBytes` 约束最终 `.replay.enc` 物理大小，包括：

- 12-byte prefix；
- header；
- ciphertext；
- 16-byte content tag。

Recorder start 时根据实际 header 计算固定 envelope overhead，并从现有 JSON budget 中扣除。不得等到 finalize 才发现加密封装导致文件超限。

## 8. 原子写入与恢复

### 8.1 成功路径

- temp 和 final 必须位于同一 canonical directory。
- 加密 temp 完整写入、fsync、认证和内部格式校验通过后，才允许 atomic replace。
- atomic move 不支持时保持现有“失败并保留 temp”的策略，不退化为非原子覆盖。
- final 再验证失败时返回完整性错误，不把文件报告为成功。

### 8.2 Pending recovery

`PendingReplayRecovery` 同时识别：

- `*.replay.tmp`：旧明文恢复路径；
- `*.replay.enc.tmp`：新加密恢复路径。

加密 temp 恢复：

1. 严格解析 ASRENC01 / ASRENC02 magic 与 envelope header。
2. 优先用 Android local slot 解包 DEK。
3. 认证 content 并校验内部 Replay v1。
4. 成功后原子重命名为 `.replay.enc`。
5. local slot 不存在或 Keystore key 丢失时返回 `NeedsPortableKey`，保留 temp，不删除、不改名。
6. 提供显式 `recoverPendingWithPortableKey(...)`，由调用方在用户提供 PAK 后执行。

损坏、错误密钥、未知版本和不支持 slot 必须分类，但对用户界面统一避免密钥 oracle；详细内部原因不得包含密钥或明文。

## 9. Player 集成

### 9.1 加载分层

现有 Player 直接从 `FileReplaySource.readText()` 读取 JSON。调整为：

```text
DesktopReplayFilePicker
  → ReplayContainerDetector（检查 magic，不只依赖扩展名）
  → EncryptedReplaySource / PlaintextReplaySource
  → 受限读取或解密
  → JsonReplayDecoder
  → ReplayValidator
  → ReplayPlayerViewModel
```

解密只属于 source/container 层；Replay Core、timeline、renderer 和 v1 models 不感知加密。

### 9.2 Player 交互

- 打开 `ASRENC01` 或 `ASRENC02` 文件时显示访问密钥输入 UI。
- 输入采用 masked field；不自动保存，不写历史，不显示在错误信息。
- 支持粘贴 43-character Base64URL PAK，但不由 SDK主动读取或清空系统剪贴板。
- 解锁成功后显示 `Encrypted / authenticated` 状态。
- 错误密钥、损坏 wrapped key、损坏 header 和 content tag 失败统一显示“密钥错误或文件已损坏”。
- 明文 `.replay` 仍可打开，但显示 `Unencrypted replay` 警告。
- 切换文件、关闭窗口或加载失败时清理 key/decrypted buffer，并取消旧解密任务。
- 不提供默认“另存为明文”；若以后增加，必须是明确危险操作并二次确认。

### 9.3 资源限制

- 在解密前检查 envelope 物理大小。
- header 最大 16 KiB、slot 最大 8 个、每个文本字段和 Base64 字段有独立长度上限。
- content ciphertext 最大值由现有 `JsonReplayDecoder.DEFAULT_MAX_FILE_BYTES` 加固定 envelope overhead 推导。
- 认证成功前不得把解密内容交给 JSON decoder 或 UI。若 JCA streaming API 在 tag 校验前产生明文字节，只能写入受限内存/临时隔离 buffer，不能渲染或落盘。

## 10. 错误模型

新增建议错误：

```text
UnsupportedEnvelopeVersion
MalformedEnvelope
NoSupportedKeySlot
PortableKeyRequired
InvalidKeyOrCorruptEnvelope
EnvelopeTooLarge
HeaderTooLarge
KeyStoreUnavailable
EncryptionFailed
EncryptedIntegrityFailed
PlaintextOutputForbidden
```

规则：

- 外部错误不暴露 GCM tag、nonce、wrapped key、内部 JSON 片段或文件绝对路径。
- `InvalidKeyOrCorruptEnvelope` 不进一步区分错误密钥与认证失败。
- 所有失败都必须让 Player 回到可重新选择文件/输入密钥的稳定状态。
- Recorder 加密失败不得自动回退写明文。

## 11. 兼容性与迁移

- Replay Format v1 保持 Frozen。
- Envelope v1 单独冻结；未来改变 cipher、AAD 或二进制布局必须提升 envelope version。
- 新增 key slot type 不需要提升 envelope version，Reader 按开放集合忽略未知 slot。
- Player 保持读取已有明文 fixture；生产 UI 对明文给出警告。
- Recorder 的 plaintext API 暂时保留，等加密链路真机验证并完成迁移说明后再评估弃用。
- 不就地加密已有文件。提供独立迁移工具时必须“读明文 → 写新加密 temp → 认证 → atomic move/新文件”，成功前不删除原文件。

## 12. 测试计划

### 12.1 共享加密 test vectors

在仓库加入不含真实秘密的固定 vectors：

```text
fixtures/encryption/v1/
├── valid-envelope.replay.enc
├── plaintext.replay
├── vector.json
├── tampered-header.replay.enc
├── tampered-ciphertext.replay.enc
├── truncated-tag.replay.enc
└── unsupported-version.replay.enc
```

另有 `fixtures/encryption/v2/`：包含 Android Writer 产出的 JSON-inner 与 Protobuf-inner ASRENC02 文件、固定测试 PAK/DEK vector 和刷新说明；它同步到 Player `commonTest` / `jvmTest` resources。Android 的 `writeCrossProjectAndroidWireAsrenc02EncFixtures` 生成 fixture；Player 必须用 `decodeDocument` 打开，并对两种内层做语义等价断言。

`vector.json` 可提交固定 PAK、DEK、nonce 和预期密文，仅用于测试，文件中必须醒目标记 `TEST ONLY`。生产代码永远使用 `SecureRandom`。

Android Writer 与 JVM Player 必须共享同一 vectors，证明：

- Android 加密 → JVM 解密一致；
- JVM test encoder 加密 → Android 解密一致；
- prefix、header、slot AAD 和 content AAD 字节完全一致；
- 大小端、Base64URL 和 GCM tag 布局无平台差异。

### 12.2 Android JVM 测试

- PAK 长度、Base64URL 无 padding 编解码和销毁语义。
- DEK、fileId、三个 nonce 不复用。
- portable wrap/unwrap 与错误 key。
- header 长度、字段、slot 数和 Base64 上限。
- header/ciphertext/tag 任一 bit 翻转均失败。
- 最终文件大小预算准确包含 envelope overhead。
- 加密失败绝不产生明文 final 或明文 temp。
- filename/path traversal 与 canonical directory 校验。
- 错误信息和 metrics 不包含 secret。

### 12.3 Android instrumentation

新增 `ReplayPortableEncryptionInstrumentedTest`：

- API 24+ 真机生成 `.replay.enc`，磁盘全文搜索不包含 fixture secret。
- 使用 PAK 解密后 Replay v1 校验通过，frame/event 与明文基线一致。
- Android Keystore local slot 可恢复完整 `.replay.enc.tmp`。
- 删除/替换 local key 后自动恢复返回 `NeedsPortableKey`，随后用 PAK 恢复成功。
- App 私有默认目录、显式自定义目录和文件权限行为。
- stop、file limit、atomic move 失败、release 与多次 recording 的 key 清理。
- 弱/无 Keystore 环境不会写明文，portable slot 仍可用。

### 12.4 Player JVM 与 UI 测试

- 文件检测使用 magic，不信任扩展名。
- 正确 PAK 解锁并播放。
- 错误 PAK、篡改 header/ciphertext、截断和未知版本。
- 密钥输入不进入状态导出、日志和错误文本。
- 解密任务在切换文件时取消，旧结果不会覆盖新文件。
- 明文文件仍可播放并显示未加密警告。
- 解密成功状态与 Replay 自身 recovery warning 分离。

### 12.5 跨项目验收

生成一个只含测试数据的 Android 真机加密 fixture；正式 fixture 仓库提交加密文件和专用测试 key，但明确该 key 不得复用于任何非测试 Replay。CrossProjectFixtureRunner 先解封装，再执行现有 manifest/expected 断言。

## 13. 实施顺序

1. 冻结 `ASRENC01` envelope v1、binary layout、header schema、slot AAD 和共享 vectors。
2. 实现 common/JVM 可复用的 envelope parser、严格 limits 和 portable key wrap/unwrap。
3. 在 Android 实现 DEK/nonce 生成、LRK 和双 key slots。
4. 用 `ReplayEnvelopeWriter` 替换生产路径的明文 `AtomicReplayFileWriter`，保持 fsync 与 atomic move。
5. 扩展预算、完整性检查与 pending recovery；证明失败不降级明文。
6. 调整 Recorder 公共 API、私有默认目录和 ReplayFile protection metadata。
7. 在 Player source 层增加 container detector、解密和统一错误模型。
8. 增加 Desktop 密钥输入、加密状态和明文警告 UI。
9. 完成 Android/JVM/UI tests 与真机跨项目加密 fixture。
10. 更新接入文档和迁移说明；验证通过后再进入上传/分片/服务端接收方 key slot 设计。

## 14. 验收命令

```powershell
cd AndroidSessionReplay
.\gradlew.bat :app:testDebugUnitTest --no-daemon
.\gradlew.bat :app:connectedDebugAndroidTest --no-daemon `
  -Pandroid.testInstrumentationRunnerArguments.class=fun.abbas.replay.recorder.ReplayPortableEncryptionInstrumentedTest

cd ..\SessionReplayPlayer
.\gradlew.bat :shared:jvmTest :desktopApp:test --no-daemon
```

## 15. 完成标准

- 生产推荐 Recorder 路径只生成 `.replay.enc`，磁盘上从未出现 Replay JSON 明文 temp/final。
- Android 生成的加密 Replay 能在另一台 Windows/JVM 设备上仅凭正确 PAK 解锁并播放。
- Android Keystore 丢失不影响持有 PAK 的跨设备解密；没有 PAK 时也不能伪装成可恢复。
- 每文件 DEK、fileId 和 nonce 均由 `SecureRandom` 独立生成且不复用。
- envelope header 和 ciphertext 均受 GCM authentication 保护，任何篡改或截断均失败。
- 错误密钥与文件损坏对外使用统一错误，不形成明显 oracle。
- 加密失败、Keystore 失败和 atomic move 失败都不会回退为明文。
- 文件大小限制包含完整封装开销，pending recovery 保持原有不丢有效文件原则。
- Player 继续兼容旧明文 v1，但清晰标记未加密状态。
- Android JVM、目标 instrumentation、Player shared/desktop UI 和跨项目 fixture 全部通过。
- 文档明确密钥必须与文件分渠道传递；不提交、不日志、不邻接存储生产密钥。

## 16. 规范依据

- [NIST SP 800-38D：GCM/GMAC](https://csrc.nist.gov/pubs/sp/800/38/d/final)
- [RFC 9106：Argon2 Memory-Hard Function](https://www.rfc-editor.org/rfc/rfc9106.html)
- [Android Developers：Cryptography](https://developer.android.com/privacy-and-security/cryptography)
- [Android Developers：Android Keystore system](https://developer.android.com/privacy-and-security/keystore)

## 17. 生产接入指南

### 17.1 推荐入口：`startEncrypted`

生产路径只写 `.replay.enc`，不要把 Replay JSON 明文落到磁盘。

```kotlin
val pak = ReplayPortableKey.generate()
try {
    recorder.startEncrypted(
        EncryptedReplayOutput(
            directory = EncryptedReplayOutput.defaultAppPrivateDirectory(context),
            fileName = "session.replay.enc",
            portableKeyProvider = { pak.copyForUse() },
            enableLocalRecoverySlot = true,
        ),
    ) { result ->
        result.onFailure { /* show stable error; never fall back to plaintext start */ }
    }
    // Keep `pak` for the recording lifetime (and export after stop).
} finally {
    // Destroy when the session ends and the user no longer needs export.
    // pak.destroy()
}
```

要点：

- `portableKeyProvider.acquire()` 应返回 **[ReplayPortableKey.copyForUse]** 副本。
- Recorder 在 `prepare` 后通过 `withAcquiredPortableKey` **自动 destroy 该副本**；长期持有的 `pak` 不会被 destroy。
- 失败路径不得调用 `start(ReplayOutput)` 作为降级。

### 17.2 PAK 生命周期

| 阶段 | 行为 |
|------|------|
| 录制前 | `ReplayPortableKey.generate()`（`SecureRandom`） |
| 录制中 | 进程内保留 `pak`；只通过 `copyForUse()` 交给 Recorder |
| 停止后 | 向用户提供显式“导出 PAK”入口（剪贴板 / 安全分享），**不要**写入日志 |
| Demo Activity 重建 | PAK 挂在 `DemoApp` 进程级 session，**不要**在 `Activity.onDestroy` 销毁 |
| 结束 | 新录制 `begin()` 替换旧密钥，或显式 `destroy()`；进程被杀后 PAK 丢失可接受（恢复显示 `NeedsPortableKey`） |

禁止：

- 把 PAK 写入 `.replay.enc`、普通日志、`Intent` / `Bundle`、SharedPreferences、或与文件同目录的 sidecar。
- 通过 CLI 参数、聊天/邮件明文、二维码邻接文件传递生产密钥（测试 runner 的 `--portable-key` 仅限自动化）。
- 硬编码 PAK。
- 将剪贴板当作生产密钥传递方案（Demo 导出仅用于本机粘贴到 Player；可能被键盘/剪贴板管理器读取，应尽快转移并依赖敏感标记与短时自动清除）。

跨设备传递：文件与 PAK **分渠道**；接收方在 Desktop Player 打开 `.replay.enc` 时粘贴 Base64URL（43 字符）。

### 17.3 Portable slot vs Local slot

- **Portable slot（PAK）**：跨设备打开的必要条件；Player / 另一台设备只认这个。
- **Local slot（Android Keystore LRK）**：仅本机恢复 `.replay.enc.tmp`；不可导出；丢失后自动恢复返回 `NeedsPortableKey`，需用户提供 PAK。

### 17.4 错误与恢复

| 情况 | 期望 |
|------|------|
| 缺 PAK 打开 / 恢复 | `PortableKeyRequired` / `NeedsPortableKey`；**不**当明文解析 |
| 错误 PAK / 篡改 | `InvalidKeyOrCorruptEnvelope`（与错误密钥统一文案） |
| 超限 / 畸形 header | `EnvelopeTooLarge` / `MalformedEnvelope` 等稳定类型 |
| Local Keystore 不可用 | 仍可只写 portable slot；不得改写明文 |

### 17.5 Player 打开流程

```text
选文件 → ReplayContainerDetector（magic ASRENC01）
      → 需要 PAK 输入
      → EncryptedReplaySource.readText()（内存解密）
      → JsonReplayDecoder / 播放
```

明文 `.replay` 仍可打开，但 UI 标记为 Unencrypted。

### 17.6 Demo App 行为

- 默认 Start → `startEncrypted`，状态显示 `Encrypted`，产出 `*.replay.enc`。
- `DemoPortableKeySession` 挂在 `DemoApp`（进程级）；配置变更重建 Activity 后仍可 Export PAK。
- Stop 后 **Export PAK to clipboard**（敏感标记 + 约 60s 后若仍为该 clip 则清除；Toast 提醒立即转移）。剪贴板仅 Demo，不是生产密钥通道。
- Stop 后 **Export replay file**：`Save as…`（SAF）或 `Share…`（`FileProvider`）。PAK **不得**随文件一并附带。release APK 非 debuggable，不能依赖 `adb run-as` 拉私有 cache。
- `DemoReplayArtifacts` 进程级记住最后一次完成的文件路径；新 Start 会清除。
- Fixture / instrumentation：`EXTRA_PLAINTEXT_RECORDING=true` 或显式 `*.replay` 文件名 → 保留 `start(ReplayOutput)`。
- Pending 加密恢复缺 PAK 时状态显示 `NeedsPortableKey`，不回退明文。
- 进程被系统杀死后 PAK 丢失可接受；恢复继续报告 `NeedsPortableKey`。
