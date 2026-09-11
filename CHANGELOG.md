# Changelog

## 0.1.2 — API 19 legacy artifacts

- Added `session-replay-api-legacy`, `session-replay-file-legacy`, and
  `session-replay-core-legacy` for API 19.
- Added the View-only `session-replay-legacy-smoke` app and device automation.
- Legacy recording is plaintext-only. `startEncrypted` returns `Unsupported`
  and never falls back to plaintext.
- Added API 19-safe file publication and recovery with `.bak` and
  `.bak.previous` handling.
- Validated on Android 4.4.2 / Hi3798MV300H, including force-stop recovery,
  corrupt temp retention, backup recovery, and idempotent recovery.
- Modern `session-replay-*` artifacts remain minSdk 24 and unchanged.

## [0.2.0] — 2026-09-11

这是一项功能版本：modern Recorder 默认写入多窗口 JSON Format v2；Player 保持读取 v1 与 v2 的兼容性。SDK 公共 ABI 已按 API 19 / API 24+ 运行时线拆分，接入方升级前请阅读模块架构说明。

### Changed

- Recorder SDK 的公共 ABI 重组为 `session-replay-api-base`（API 19+ 共享契约）、
  `session-replay-api`（现代 API 24+）与 `session-replay-api-legacy`（API 19）。
  `SessionReplay` 门面从两个 core 模块迁至对应 API 模块；core 仅负责 backend
  实现和 Bootstrap 注册。
- 现代加密入口改为 API 契约 `ReplayEncryptedOutput`，由 file 模块的
  `EncryptedReplayOutput` 实现，避免公共门面暴露 file 实现类型。
- `ReplayEncryptedOutput` 提升为完整加密 port：包含 `portableKeyProvider` 与
  `enableLocalRecoverySlot`；API 新增 `ReplayPortableKeyMaterial` /
  `ReplayPortableKeyProvider`。core 只依赖该契约，不再对
  `EncryptedReplayOutput` 做运行时类型判断。
- `session-replay-fragment` 仅重导出 `session-replay-api`；core 是实现依赖，
  不再泄露到 Fragment 集成模块的 ABI。

### Documentation

- 新增 `AndroidSessionReplay/docs/MODULE_ARCHITECTURE.md`，定义双运行时线、
  依赖方向、ABI、加密与 Bootstrap 边界。

## [0.1.3] — 2026-09-10

当前开发基线：`0.1.3`。RC 冻结与稳定性观察均已结束；性能、soak、低端设备和丢帧专项按既定决策跳过，不作为当前待办。

### Added

- **ASRENC02 分块 AEAD envelope**：新录制默认写入 `ASRENC02`（64 KiB chunk、独立 AES-256-GCM tag）；每块认证通过后才交给 JSON / Protobuf 流式校验，完整性检查峰值明文为 `O(chunk)`。
- 保持 **ASRENC01** 只读兼容；其单一 GCM tag 在部分 JCA Provider 下仍可能于 `doFinal()` 缓冲完整明文，因此不再宣称它具备固定内存的完整性校验。
- 跨项目 ASRENC02 固定 fixture：Android Writer 产出的 JSON / Protobuf 内层 `.replay.enc` 由 Desktop Player 解密、`decodeDocument` 打开并作语义等价回归。
- **ASRENC01 内层 Protobuf**：`startEncrypted()` 支持 `PROTOBUF_V1`；envelope header `payload.format=protobuf` + protobuf `contentType`。旧版无 `payload` 字段的 envelope 仍默认按 JSON 解析。
- 跨项目 fixture `android-wire-protobuf.replay.enc`（Android Writer 产出，Desktop `decodeDocument` 打开）。
- Instrumented / Host：Protobuf 加密录制闭环、`.payload.tmp` 忽略、加密 temp + PAK recovery。

### Changed

- **流式 Replay 完整性校验**：明文 finalize / recovery 的 `ReplayFileIntegrityChecker` 改为委托 `StreamingReplayIntegrityChecker`（顺序扫描 JSON，不构造完整 `ReplayDocument`）；原整文件 decode 路径保留为内部 `FullReplayIntegrityChecker`（测试对照 / 调试）。
- `IntegrityReport` 增加可选 `fullSnapshotCount`、`durationMs`（默认兼容旧调用方）。
- 加密 finalize：流式读取 staged plaintext；`PlaintextStagedCleanup` 删除失败在成功路径 fail-closed；`ReplayEnvelopeWriter` / `PendingReplayRecovery` 无需调用点改动即可按 envelope magic 分流校验。

### Performance baseline (ak30a5 / API 28)

- `medium-normal-5m`：End heap Δ **+4.30 MiB**；Recording heap Δ **+0.66 MiB**；finalize **14.225s**（30s 设备预算内）；recovery **3/3**。
- Host JVM finalize 分阶段 profiling（~5 MiB）：写出 ~141ms、单次 streaming integrity ~100ms、双次 promote-like ~197ms；设备 ~14s 主要由低端 I/O/CPU 主导。
- **关闭 finalize 优化专项**；15m soak、真实设备性能/内存/丢帧专项按决策跳过。ASRENC02 已完成加密内层的分块认证与流式校验；ASRENC01 保持兼容读取。

### Tests

- **P1 抗打断覆盖**：Activity background 后录制不崩且 pending 可恢复；`start → stop → release` 时 stop callback 仅一次；Host JVM 明文 recovery 竞态与 atomic promote；API 24–25 `ReplayApi24AtomicPromoteInstrumentedTest`（`@SdkSuppress(maxSdkVersion = 25)`，待低版本设备）。
- Host `StreamingIntegrityMemoryTest`：相对 heap 对照改为 `fullΔ >= streamingΔ`，避免 GC 回收后双 Δ=0 的误报。

### Fixed

- Instrumented `ReplayPendingRecoveryInstrumentedTest`：避免在 `onActivity` 主线程 `await` 与主线程 recovery 回调死锁。

### Not changed

- Replay Format v1 字段语义不变；加密封装新增版本化的 **ASRENC02**，并保留 ASRENC01 文件的 JSON / Protobuf 内层读取兼容（缺省 `payload` 仍兼容旧 JSON）。
- Recorder 核心状态机未改；本轮补 Protobuf 加密与跨端 fixture。

## [0.1.2] — 2026-09-09

### Added

- SDK 三个公开 artifact 已发布到 Maven Central：`io.github.abdulla-abs:session-replay-{api,file,core}:0.1.2`。
- 发布产物包含 AAR、sources、Dokka javadoc、POM 和 GPG 签名。
- POM 已补齐 Apache-2.0 许可证、项目 URL、SCM 和开发者元数据。

### Next

- 下一开发重点：M3 **第二阶段**（gzip / 资源去重 / 随机定位）；corruption / recovery / size 测试已补齐。默认仍 `JSON_V1`。方案见 `SessionReplayPlayer/docs/IMPLEMENTATION_BINARY_PROTOBUF.md`。

本仓库的版本变更记录。格式遵循 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)，版本号遵循语义化版本。

## [1.0.0-rc.1] — 2026-09-09

发布候选（Release Candidate）。当前进入**稳定性观察**；暂停新功能开发，加密链路冻结，不再扩展录制格式。

### Added

- **ASRENC01 可移植加密封装**：Android Writer 产出 `.replay.enc`（AES-256-GCM + portable key wrap）；Keystore 本机恢复路径保留。
- **跨设备 Player 解密**：Desktop Player / `CrossProjectFixtureRunner` 可通过独立 PAK 打开加密包；缺密钥归类为 `NeedsPortableKey`，不回退明文。
- **Demo 默认加密**：Demo 默认 `startEncrypted` + 进程级 PAK；明文录制仅保留给 fixture / instrumentation 入口。
- **Release APK 人工闭环**：release 开启 R8/资源收缩；真机录制 → Export `.replay.enc` + PAK → Desktop Player 打开已验证。

### Deferred

- **服务器上传暂不实施**：上传、远程播放、分片重试、服务端保留/删除策略列为后续独立专项；当前交付范围为本地加密、文件导出与跨设备离线打开。
- **真实设备性能 / 内存 / 丢帧专项**：阶段 D 暂缓，不作为本 RC 验收条件；稳定性观察结束后优先评估。
- **PixelCopy / Screenshot Frame 与像素级 Mask/Block**：仍暂缓。

### Known non-blocking

- API 24–25 `AtomicFileMoves.moveIfAbsent` 的 `Os.link` / `Os.remove` 路径尚未在目标 ART 上补测（当前加密 recovery 真机为 API 28）。不阻塞本 RC。

### Not changed

- Replay Format v1 字段语义与主版本未提升；加密封装单独版本化（ASRENC01）。

[1.0.0-rc.1]: https://github.com/Abdulla-abs/AndroidSessionReplay/releases/tag/v1.0.0-rc.1
