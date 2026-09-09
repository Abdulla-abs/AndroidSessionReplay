# R8 / Release 发布硬化实施方案

状态：**release 开启 R8 已通过 `assembleRelease` + `testReleaseUnitTest`；真机人工闭环清单待勾选**

优先级：**P0 / 生产发布准备**

前置能力：Replay Format v1、隐私（View/Compose）、跨设备加密、CrossProjectFixtureRunner 解密、Demo 默认加密均已完成。本阶段**不再扩展录制格式**。

## 0. 进度（2026-09-09）

已完成：

- `isMinifyEnabled=true` + `isShrinkResources=true`（release 暂用 debug signing）
- `proguard-rules.pro`：serialization model、Recorder API、envelope/crypto、DemoApp PAK session + replay export artifacts
- Demo **Export replay file**（Save as… / Share… via FileProvider）便于 release APK 取出 `.replay.enc`
- AGP `HasUnitTestBuilder` 启用 `:app:testReleaseUnitTest`
- 验收命令：`assembleRelease` + `testReleaseUnitTest` → BUILD SUCCESSFUL

待勾选（真机 release APK）：

- 默认加密录制 / PAK 导出 / Activity 重建后仍可导出
- Stop 后 Export replay file → Save as Downloads（或 Share）拿到 `.replay.enc`
- NeedsPortableKey、明文 fixture 开关
- Desktop 用 PAK 打开 `.replay.enc`

## 1. 目标

- release 构建开启 R8 后，序列化、加密封装、错误类型与对外 API 仍可用。
- 用 release APK 完成「录制 → 导出 PAK → Desktop 打开」人工闭环。
- 明确 API 24–25 `Os.link/remove` 为未验证兼容项；上传能力排在本地加密与密钥边界之后。

## 2. 构建

```powershell
cd AndroidSessionReplay
.\gradlew.bat :app:assembleRelease :app:testReleaseUnitTest --no-daemon
```

产物：`app/build/outputs/apk/release/app-release.apk`（当前使用 debug signing，仅供内部验证）。

安装：

```powershell
adb install -r app\build\outputs\apk\release\app-release.apk
adb shell am start -n fun.abbas.replay/.MainActivity
```

## 3. Keep 规则范围（`app/proguard-rules.pro`）

| 区域 | 原因 |
|------|------|
| `kotlinx.serialization` + `writer.model.**` / `crypto.Envelope*` | Replay JSON 与 ASRENC01 header 编解码 |
| `recorder.api.**`、`DefaultReplayRecorder`、`EncryptedReplayOutput`、`ReplayPortableKey*` | 对外接入面 |
| `EnvelopeError` / `RecorderError` / `PendingReplayResult` | 稳定错误分支（含 `NeedsPortableKey`） |
| `DemoApp` / `DemoPortableKeySession` / `DemoReplayArtifacts` | Manifest Application + 进程级 PAK / 最后完成文件 |
| `AtomicFileMoves` / pending recovery / Keystore wrap | 加密 finalize 与恢复 |

Player Desktop 为 JVM 桌面产物，不走 Android R8；跨项目解密由 `:shared:jvmTest` 覆盖。

## 4. 真机 release 清单（ak30a5 / 目标设备）

- [ ] 默认 Start → 生成 `*.replay.enc`，状态含 `Encrypted`
- [ ] Stop 后 Export PAK；旋转/深色模式后仍可导出
- [ ] Stop 后 Export replay file → Save as… / Share…（不附带 PAK）
- [ ] 缺 PAK 的 pending → `NeedsPortableKey`，不回退明文
- [ ] `EXTRA_PLAINTEXT_RECORDING` / `*.replay` 仍可走明文（fixture）
- [ ] Desktop Player 用导出的 PAK 打开 `.replay.enc`

人工闭环：

```text
Android release APK → 录制 → Export replay file + Export PAK → Desktop Player 打开
```

## 5. 已知未验证项

- API 24–25 真机 / 模拟器上 `AtomicFileMoves.moveIfAbsent` 的 `Os.link` + `Os.remove` 路径（当前加密 recovery 真机仅 API 28）。
- 生产上传密钥库 / Play App Signing（当前 release 仍绑 debug signing）。

## 6. 下一阶段（完成 R8 闭环后）

1. 上传 / 删除与数据保留策略（不得早于本地加密与密钥分渠道边界）。
2. 正式签名与分发渠道。
3. API 24–25 Os.link 补测。
