# Changelog

## [0.1.2] — 2026-09-09

### Added

- SDK 三个公开 artifact 已发布到 Maven Central：`io.github.abdulla-abs:session-replay-{api,file,core}:0.1.2`。
- 发布产物包含 AAR、sources、Dokka javadoc、POM 和 GPG 签名。
- POM 已补齐 Apache-2.0 许可证、项目 URL、SCM 和开发者元数据。

### Next

- 稳定性观察后开展真实设备性能、内存、队列深度和丢帧专项。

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
