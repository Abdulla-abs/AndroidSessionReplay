# R8 / Release 发布硬化实施方案

状态：**release 开启 R8 已通过；真机人工闭环已完成；随 `v1.0.0-rc.1` 冻结进入稳定性观察**

优先级：**已完成（发布硬化）；稳定性观察中，不扩展新功能**

前置能力：Replay Format v1、隐私（View/Compose）、跨设备加密、CrossProjectFixtureRunner 解密、Demo 默认加密均已完成。本阶段**不再扩展录制格式**；**加密链路冻结**。

## 0. 进度（2026-09-09）

已完成：

- `isMinifyEnabled=true` + `isShrinkResources=true`（release 暂用 debug signing）
- `proguard-rules.pro`：serialization model、Recorder API、envelope/crypto、DemoApp PAK session + replay export artifacts
- Demo **Export replay file**（Save as… / Share… via FileProvider）便于 release APK 取出 `.replay.enc`
- AGP `HasUnitTestBuilder` 启用 `:app:testReleaseUnitTest`
- 验收命令：`assembleRelease` + `testReleaseUnitTest` → BUILD SUCCESSFUL
- 真机 release 人工闭环：默认加密录制 / PAK 导出 / Export replay file → Desktop Player 用 PAK 打开 `.replay.enc`

非阻塞待办：

- API 24–25 `Os.link` / `Os.remove` 的 `moveIfAbsent` 路径补测（当前加密 recovery 真机为 API 28）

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
| `recorder.api.SessionReplay`、`SessionReplayConfig`、`ReplayComposeModifiersKt`、`EncryptedReplayOutput`、`ReplayPortableKey*` | 对外接入面 |
| `EnvelopeError` / `RecorderError` / `PendingReplayResult` | 稳定错误分支（含 `NeedsPortableKey`） |
| `DemoApp` / `DemoPortableKeySession` / `DemoReplayArtifacts` | Manifest Application + 进程级 PAK / 最后完成文件 |
| `AtomicFileMoves` / pending recovery / Keystore wrap | 加密 finalize 与恢复 |

Player Desktop 为 JVM 桌面产物，不走 Android R8；跨项目解密由 `:shared:jvmTest` 覆盖。

## 4. 真机 release 清单（ak30a5 / 目标设备）

- [x] 默认 Start → 生成 `*.replay.enc`，状态含 `Encrypted`
- [x] Stop 后 Export PAK；旋转/深色模式后仍可导出
- [x] Stop 后 Export replay file → Save as… / Share…（不附带 PAK）
- [x] 缺 PAK 的 pending → `NeedsPortableKey`，不回退明文
- [x] `EXTRA_PLAINTEXT_RECORDING` / `*.replay` 仍可走明文（fixture）
- [x] Desktop Player 用导出的 PAK 打开 `.replay.enc`

人工闭环：

```text
Android release APK → 录制 → Export replay file + Export PAK → Desktop Player 打开
```

## 5. 已知未验证项（非阻塞）

- API 24–25 真机 / 模拟器上 `AtomicFileMoves.moveIfAbsent` 的 `Os.link` + `Os.remove` 路径（当前加密 recovery 真机仅 API 28）。
- 生产上传密钥库 / Play App Signing（当前 release 仍绑 debug signing）。

## 6. 下一阶段（稳定性观察结束后）

观察期内：仅修阻塞缺陷与文档；不修改加密链路。

优先候选：

1. 真实设备性能 / 内存 / 丢帧专项（阶段 D）。
2. 上传 / 删除与数据保留策略（产品需要时；不得早于本地加密与密钥分渠道边界）。
3. 正式签名与分发渠道。
4. API 24–25 Os.link 补测（非阻塞兼容性）。
