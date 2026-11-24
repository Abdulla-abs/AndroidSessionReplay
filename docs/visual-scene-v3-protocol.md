# VSC3 字节协议

## 版本与范围

VSC3 修订版 1 的字节格式于 2026-11-12 冻结。修订版 2 引入会话内已提交图片的复用。文件保存有序窗口、视觉项、PNG 资源和事件。采集频率、渲染字体和应用的文件容量配额属于实现配置。

| 文件开头的 8 字节 | 含义 |
| --- | --- |
| `41 53 52 56 53 43 33 01`，即 `ASRVSC3` 加 `01` | 修订版 1 明文 |
| `56 53 43 33 45 4e 43 31`，即 `VSC3ENC1` | 修订版 1 的 AES-256-GCM 加密套件 |
| `41 53 52 56 53 43 33 02`，即 `ASRVSC3` 加 `02` | 修订版 2 明文 |
| `56 53 43 33 45 4e 43 32`，即 `VSC3ENC2` | 修订版 2 的 AES-256-GCM 加密套件 |
| `41 53 52 56 53 43 33 0a`，即 `ASRVSC3` 加换行 | 预览版明文，保留读取 |

识别格式以文件开头为准。录制 SDK 在启用图片采集时写修订版 2。格式写入器默认写修订版 1。后续若改变字段布局、操作码语义、认证算法或必需记录，须分配新的格式标识。未知块类型、压缩编码和操作码均须报告不支持。

## 基础类型

`u8`、`u32`、`u64` 分别占 1、4、8 字节，多字节字段使用大端序。长度、计数、时间、序号和偏移受各字段的范围限制，`u64` 数值最大为 `2^63-1`。CRC32 和 ARGB 颜色按完整 32 位模式读写。文件偏移从首字节起算，指向块头的第一个字节。

`f32` 是大端 IEEE 754 binary32。坐标和透明度保留浮点位模式，禁止 NaN 和无穷大。`rect` 依次保存 `left:f32 top:f32 right:f32 bottom:f32`，满足 `left ≤ right` 和 `top ≤ bottom`。`bool` 只接受 `00` 或 `01`。

`str` 依次保存 `byteLength:u32` 和同长度的严格 UTF-8。长度按字节计算，可以为零。记录须消耗其声明的全部载荷字节。

## 块封装

明文魔数之后紧跟数据块。加密文件额外携带文件头盐和认证标签，见[加密](#加密)。两种文件共用以下 14 字节块头。

| 头内偏移 | 字段 | 类型 | 约束 |
| ---: | --- | --- | --- |
| 0 | `type` | `u8` | 块类型 |
| 1 | `codec` | `u8` | `0` 为原始，`1` 为 zlib 封装的 Deflate |
| 2 | `plainLength` | `u32` | 解压后长度，1 B～1 MiB |
| 6 | `storedLength` | `u32` | 压缩后长度，1 B～`plainLength`。`codec=0` 时等于 `plainLength` |
| 10 | `crc` | `u32` | 明文块校验值。密文此字段为零 |

明文载荷紧跟块头，占 `storedLength` 字节。`blockCrc` 为 `CRC32(header[0:10] || storedBody)`，使用标准 CRC-32/ISO-HDLC 参数。明文把 `blockCrc` 写入头部。密文使用解密后的压缩载荷计算同一个逻辑值，供提交校验使用。`||` 表示按顺序拼接字节，切片右端不含在内。

场景块以 Deflate level 6 尝试压缩。压缩结果更短时写 `codec=1`，其余情况写 `codec=0`。写入器以原始块保存 PNG、事件、提交、索引和结束记录。压缩表示可以因编码库而异。解压须恰好得到声明长度，且整个 zlib 流完整结束，无尾随字节。 [zlib 格式 RFC 1950](https://www.rfc-editor.org/rfc/rfc1950.html)

| `type` | 名称 | 解压后的载荷 |
| ---: | --- | --- |
| 1 | `RESOURCE` | 完整 PNG |
| 2 | `SCENE_PART` | 检查点的非末片 |
| 3 | `SCENE_LAST` | 检查点的末片，也可单独出现 |
| 4 | `EVENT` | `name:str [payload:str]` |
| 5 | `COMMIT` | 事务序号、时间、起始位置和校验值 |
| 6 | `END` | 会话结束信息 |
| 7 | `DELTA_PART` | 场景增量的非末片 |
| 8 | `DELTA_LAST` | 场景增量的末片，也可单独出现 |
| 9 | `INDEX` | 一个索引页 |

非末片解压后恰为 1 MiB。片段须连续，类型匹配，按顺序拼接后解析一次。单个检查点或增量的解压总量最多 4 MiB。资源块保存完整 PNG，宽、高均为 1～256 px。容器读取器检查 PNG 签名、首块 IHDR、尺寸、块 CRC、非空 IDAT 和末块 IEND，像素解码由播放器完成。

## 提交与时间

文件体按写入顺序排列事务和索引页。一次事务采用以下三种结构之一。

```text
[RESOURCE] SCENE_PART* SCENE_LAST COMMIT
[RESOURCE] DELTA_PART* DELTA_LAST COMMIT
EVENT COMMIT
```

`COMMIT` 载荷固定为 28 字节，依次保存以下字段。

| 字段 | 类型 | 含义 |
| --- | --- | --- |
| `sequence` | `u64` | 从 1 开始，逐笔加 1 |
| `timeMs` | `u64` | 从会话开始计算的非递减毫秒数 |
| `startOffset` | `u64` | 事务第一块的位置，有资源时指向该资源块 |
| `transactionCrc` | `u32` | `CRC32(be32(blockCrc₁) || … || be32(blockCrcₙ))`，按事务数据块顺序计算，排除提交块自身 |

同一时间的事务按序号执行。事件独立于场景，可以先于首个检查点，也可以在最后一个场景之后。事件名最多 4 KiB，载荷最多 256 KiB。载荷为可选的 JSON 文本，容器只校验 UTF-8。没有剩余字节表示载荷缺省，长度为零的字符串是显式空值。

资源定位符为 `RESOURCE` 的绝对块头偏移。`0` 表示等待图片的占位状态。修订版 1 的非零引用须来自同一事务的新资源，或前一场景仍持有的资源。新资源须在本事务结果中被引用。随机跳转可从检查点加载较早的资源，读取器须校验资源所在事务及其位置和序号。资源写入完成之前，旧时间点保持原有占位状态。

修订版 2 的检查点和增量可以再次引用当前文件内较早提交的 PNG。资源事务须结束于引用事务开始之前，序号更小，时间不晚于引用事务。读取器通过资源定位符校验原事务和提交标记，保留有上限的验证缓存。写入器只接受同一录制器在原资源提交后返回的句柄。

## 检查点

检查点依次保存 `width:u32 height:u32 windowCount:u32` 和 `windowCount` 个 `Window`。画布宽高以像素计，为 1～`2^31-1`。边界和裁剪使用同一画布坐标系，原点在左上角，向右和向下为正。窗口列表按从后到前的绘制顺序保存，最多 32 项。

```text
Window  = id:u64 generation:u64 bounds:rect elementCount:u32 Element[elementCount]
Element = id:u64 bounds:rect alpha:f32 clipCount:u8 rect[clipCount] paint:u8 PaintData
```

窗口 ID、窗口代次和视觉项 ID 为正。窗口 ID 在场景内唯一，视觉项 ID 跨窗口唯一。窗口代次改变时，增量须重建该窗口。视觉项按绘制顺序保存，整个场景最多 16,384 项。透明度范围为 `[0, 1]`，乘到绘制内容的源透明度上。裁剪列表按绘制时的应用顺序保存，每项最多 64 个矩形。窗口边界只描述几何范围，裁剪由元素的裁剪列表表达。

| `paint` | `PaintData` |
| ---: | --- |
| 1 | `argb:u32`，纯色矩形 |
| 2 | `text:str argb:u32 size:f32 baseline:f32 x:f32 bold:bool italic:bool`。文本最多 64 KiB，`size` 为正，`baseline` 和 `x` 相对元素边界左上角。文字裁剪到元素边界 |
| 3 | `resourceOffset:u64`，将图片映射到元素边界，或在该边界内绘制占位 |
| 4 | 无载荷，在元素边界内绘制隐私遮挡 |

## 场景增量

增量应用到紧邻的上一场景，结果同样受检查点的场景大小和元素数量限制。首字节为场景操作码。

| 操作码 | 后续载荷 |
| ---: | --- |
| 0 | 无，沿用上一场景 |
| 1 | `width:u32 height:u32 windowCount:u32 WindowEntry[windowCount]` |

每个 `WindowEntry` 以 `id:u64 generation:u64 op:u8` 开始。窗口列表为新的完整绘制顺序，省略的窗口被移除。`op=0` 沿用上一场景中 ID 和代次匹配的窗口。`op=1` 按以下顺序应用补丁。

```text
bounds:rect orderOp:u8 [orderCount:u32 id:u64[orderCount]]
moveCount:u32 [dx:f32 dy:f32 Move[moveCount]]
absoluteCount:u32 Element[absoluteCount]
Move = id:u64 clipMask:u64
```

`orderOp=0` 沿用同代次窗口的旧元素顺序。`orderOp=1` 携带新顺序中的全部 ID。新窗口或新代次使用 `orderOp=1`，并提供各元素的绝对记录。新顺序省略的元素被移除，保留的 ID 可以沿用旧内容。新顺序内的 ID 须唯一且都可解析。

`moveCount=0` 时省略位移和目标。公共位移至少包含两个目标，`dx` 和 `dy` 有限且至少一个非零。对旧元素边界的四个坐标分别做 binary32 加法。裁剪掩码从最低位起对应原裁剪列表，位为 1 时对该裁剪矩形应用同一位移，超出列表的位须为零。掩码使用完整 64 位模式。

绝对记录新增元素或替换完整旧元素。位移目标须存在于同代次的旧窗口。每个被更新的 ID 须在新顺序中，且只能更新一次。编码器仅在位移后的浮点坐标、裁剪和绘制属性与目标完全等价时使用公共位移。

## 分段与索引

每个视觉段从检查点开始。当前写入器在段内已达 32 个场景事务、距检查点达到 3,000 ms，或继续写增量会超过 256 KiB 时改写检查点。事务的存储字节包含提交和加密开销。单个检查点可以超过分段触发值，仍受块和场景的硬上限约束。事件可独立延续。

索引页位于事务之间，也可在最后一笔事务之后写入。载荷为 `level:u8 count:u8 Entry[count]`，`level` 为 0～20，`count` 为 1～8。每个 `Entry` 为 `timeMs:u64 sequence:u64 offset:u64`。页内时间非递减，序号与偏移严格递增，偏移须早于所在页。

0 层是叶页，条目定位检查点事务起始位置，时间和序号须与提交相同。上层条目定位低一层的页，时间和序号须等于子页首项。根页由 `END` 定位。跳转从不晚于目标时间的最后一个检查点开始，同时间优先选序号较大的检查点。

## 结束与恢复

修订版 1 和 2 的 `END` 为最后一个块，使用 `codec=0`。载荷固定为 41 字节，总块长在明文中为 55 字节，在加密文件中为 87 字节。

```text
lastSequence:u64 lastTimeMs:u64 lastCommitOffset:u64
lastCheckpointOffset:u64 rootIndexOffset:u64 reason:u8
```

`lastCommitOffset` 指向提交标记。`lastCheckpointOffset` 指向最后一个检查点事务起始位置。没有视觉场景时，检查点和根页偏移均为零。空会话只包含文件头和 `END`，其五个整数均为零。终止原因 `1` 为 `Stopped`，`2` 为 `LimitReached`，`3` 为 `QueueOverflow`，`4` 为 `SceneLimit`。

普通索引读取验证结束块、最终提交和使用到的索引路径及场景。历史块随跳转或读取而校验。发布待恢复文件前使用完整提交扫描，校验所有事务、场景更新和资源依赖。

| 情况 | 恢复结果 |
| --- | --- |
| 有效 `END`、提交和索引满足完成条件 | `Finished(reason)` |
| 明文尾部截断、尾索引不可用或内容损坏，且存在有效提交 | `RecoveredPartial`，截止最后一个通过校验的提交。可从检查点重建跳转定位 |
| 加密文件在块头、标签或块体中途结束，或缺少结束块，且已有认证提交 | `RecoveredPartial`，截止最后一个通过认证和内容校验的提交 |
| 加密截断且尚无认证提交 | `VisualEncryptedTruncated` |
| 密钥错误，或读取到的完整认证区域校验失败 | `VisualAuthenticationFailed` |
| 认证成功的记录载荷字段残缺 | 损坏，拒绝加密文件恢复 |
| 校验通过的记录使用未知必需类型、编码或操作 | `UnsupportedVisualReplay` |

恢复只暴露已提交数据。截断到最后提交时排除其后的索引页或结束块，并保留之前已写入的中间索引页。恢复部分文件时不生成正常停止事件。加密恢复不得追加旧文件，后续录制使用新文件和新盐。

## 加密

`VSC3ENC1` 和 `VSC3ENC2` 使用 AES-256-GCM，nonce 为 12 字节，标签为 16 字节。访问密钥为独立随机生成的 32 字节。文件开头依次保存 8 字节魔数、32 字节随机盐和 16 字节文件头标签。密钥派生和认证采用以下规则。 [HKDF RFC 5869](https://www.rfc-editor.org/rfc/rfc5869.html) · [GCM NIST SP 800-38D](https://csrc.nist.gov/pubs/sp/800/38/d/final)

```text
info = ASCII("ASR VSC3 AES-256-GCM file key")
fileKey = HKDF-SHA256(ikm=accessKey, salt=fileSalt, info=info, length=32)
header = ASCII(encryptedMagic) || fileSalt
nonce(domain, offset) = be32(domain) || be64(offset)
headerTag = GCM(fileKey, nonce(0, 0), aad=header, plaintext=empty)

aad = header || be64(blockOffset) || blockHeader
framingTag = GCM(fileKey, nonce(1, blockOffset), aad, plaintext=empty)
sealedBody = GCM(fileKey, nonce(2, blockOffset), aad, plaintext=storedBody)
wireBlock = blockHeader || framingTag || sealedBody
```

`GCM` 输出密文和末尾标签。空明文时只有标签。每个加密块额外占 32 字节。块头保持可见，CRC 槽固定为零。压缩数据、提交、索引和结束载荷均加密。文件会暴露块类型、长度和位置。

读取时先认证文件头。每个块先验证 `framingTag`，再信任类型和长度。块体认证通过后才能解压和解释载荷。文件盐区分同一访问密钥下的会话，域编号区分文件头、块头和块体，块偏移区分同一会话中的块。写入器按偏移递增追加，每个新文件使用新随机盐。移动块或从其他文件移植块会改变认证输入。

`END` 的认证保护结束状态和定位字段。较早块在读取时单独认证。可认证的前缀与完整会话是不同状态，缺少结束块的文件不得报告完整。请求加密读取时须提供正确密钥，密钥缺省报告 `VisualKeyRequired`。

## 历史文件

VSC3 预览版使用 `ASRVSC3` 加换行作为开头。它使用同一明文事务布局，采用顺序扫描定位检查点，不含索引页。结束载荷为 `lastSequence:u64 lastTimeMs:u64 lastCommitOffset:u64 reason:u8`，共 25 字节。新录制输出使用修订版 1 或 2。

桌面播放器可直接读取 VSC2、历史 JSON v1/v2、ASRP Protobuf v1、ASRENC01 和 ASRENC02。`replay-import` 可将 JSON、ASRP 和旧加密封装转换为独立的 VSC3 文件，保留旧文件原件。历史截图按原始时间分块绑定，缺少的原始图片仍使用占位。 [历史兼容说明](../SessionReplayPlayer/docs/FORMAT_COMPATIBILITY.md) · [VSC2 协议](visual-scene-v2-protocol.md)

## 黄金向量

向量由独立 Python 程序通过 `struct`、`zlib` 和 `cryptography` 生成。清单列出每个文件的 SHA-256、块偏移和提交范围。向量中的访问密钥与盐只供测试使用。 [向量清单](vsc3-golden-vectors.json) · [生成程序](../tools/generate_vsc3_vectors.py)

| 向量 | 覆盖范围 |
| --- | --- |
| `minimal-indexed.vsc3` | 未压缩的检查点、提交、索引和 `LimitReached` 结束块，逐字节比对写入结果 |
| `indexed.vsc3` | 4 种绘制项、PNG 首次绑定、UTF-8、公共平移和裁剪掩码、窗口代次、绘制顺序、同时间事件、两层索引 |
| `preview.vsc3` | 同一视觉用例的预览版，验证 25 字节结束载荷和顺序读取 |
| `fragmented.vsc3` | 跨越 1 MiB 的检查点和增量，验证分片及提交原子性 |
| `oversized-scene.vsc3` | 比 4 MiB 场景上限多 1 字节，验证恢复停在前一提交 |
| `missing-resource.vsc3` | 提交校验正确，但图像定位符无法解析。明文恢复保留首个提交 |
| `unknown-operation.vsc3` | 校验正确的未知操作，拒绝读取 |
| `indexed.vsc3.enc` | 与明文主向量等价的视觉数据，含独立派生密钥、块认证、多层索引和结束认证 |
| `malformed-authenticated.vsc3.enc` | 标签正确但事件字段残缺，拒绝恢复 |
| `dormant-image.vsc3`、`dormant-image.vsc3.enc` | 修订版 2 图片离开场景后，经增量和检查点复用原偏移。验证明文恢复和密文认证 |

```powershell
python tools/generate_vsc3_vectors.py --check
.\AndroidSessionReplay\gradlew.bat -p AndroidSessionReplay :replay-format:test :replay-crypto:test
.\SessionReplayPlayer\gradlew.bat -p SessionReplayPlayer :shared:jvmTest :desktopApp:test
```

冻结前通过了黄金向量、4 MiB 场景边界、损坏恢复和密文认证测试。桌面历史回归覆盖 VSC2、JSON v1/v2、ASRP 和两种旧加密封装。此前生成的 Android 16 录制文件仍可回放。Android 4.4 实机验收暂缓。
