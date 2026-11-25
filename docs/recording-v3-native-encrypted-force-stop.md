# 原生加密录制实际强停验收

## 范围与结果

2026-11-25。依据[新架构方案](recording-architecture-v3-proposal.md)和[原生迁移验收](recording-v3-native-migration.md)，补充新主页面的加密实际强停、恢复、系统导出与桌面回放证据。本轮使用已有 RMX3823 真机，系统为 Android 16（API 36），没有创建或启动模拟器。

**本轮通过。** 主机在录制进程存活时执行 `am force-stop`，随后验证进程已退出。重新启动后，通过主页面恢复对话框分别提交空密钥、错误密钥和正确密钥。前两次保留原密文，最后一次恢复为 `RecoveredPartial`。恢复结果经过真实系统文件选择器导出，再由桌面播放器读取。

本轮新增设备分阶段测试、主机编排脚本和桌面回归测试，未修改生产录制器、加密实现或容器格式。源码、APK、日志和文件哈希见[归档清单](../build/native-encrypted-force-stop-20261125-acceptance/manifest.json)。

## 过程与证据

设备测试从真实原生主页面启动默认加密录制，设置绿色位图和密码测试文本。页面先显示图片，再返回顶部点击 Bump text。点击经过界面事件分发，录制包含触摸坐标和按钮事件。测试保持会话运行，主机确认 PID 存活后执行强停，没有先调用 `stop()`，也没有通过截断正常完成文件代替强停。

| 检查 | 结果 |
| --- | --- |
| 实际强停 | 写入进程 PID 为 10211。强停命令成功，随后进程查询为空。写入阶段的仪器测试因此报告 Process crashed，这是此阶段的预期结束方式 |
| 无密钥恢复 | 主页面提示需要原密钥，待发布文件字节保持不变 |
| 错误密钥恢复 | 主页面提示认证失败，待发布文件字节保持不变 |
| 正确密钥恢复 | 状态为 `RecoveredPartial`，待发布文件发布成功 |
| Activity 重建 | 恢复状态与导出文件保留；旧密钥导出按钮禁用，录制导出按钮可用 |
| 系统导出 | 点击 Export replay file → Save as，经系统选择器保存到 Download；设备将后缀改为 `.vsc3.bin` |
| 设备恢复与导出阶段 | 1 项仪器测试通过 |
| 桌面复验 | 1 项通过，0 跳过、0 失败 |

待发布文件、应用内恢复文件和系统导出文件均为 8,230 字节，SHA-256 均为：

```text
e2fc255b0364fffe0ce8dc93da68f444f457a1cc95c4b3618568ae3161864471
```

三份文件相同，说明本轮强停落在完整认证提交之后。恢复没有补写正常结束记录，也没有丢弃已验证的提交。本轮文件有 36 笔提交，时间轴长 3,036 ms。它验证实际强停恢复，不代替提交中途截断、坏块或磁盘耗尽测试。

原始文件分别为[待发布密文](../build/native-encrypted-force-stop-20261125-acceptance/force-stop-pending.vsc3.enc)、[恢复密文](../build/native-encrypted-force-stop-20261125-acceptance/force-stop-recovered.vsc3.enc)和[系统导出文件](../build/native-encrypted-force-stop-20261125-acceptance/force-stop-exported.bin)。设备导出路径为 `Download/replay-928249954167498689.vsc3.bin`。

## 桌面验证与密钥处理

桌面读取器核对了强停前缀与恢复文件的提交数、时间轴和各时间点场景。缺失密钥返回 `VisualKeyRequired`，错误密钥返回认证失败。播放器验证了绿色 PNG、动态文本、触摸 payload 和按钮事件，确认密码、Mask 和 Block 测试文本没有进入视觉场景。顺序渲染与倒序跳转的像素一致。首个场景到达前允许返回空画面。

回放输出[图片阶段](../build/native-encrypted-force-stop-20261125-acceptance/encrypted-force-stop-image.png)和[按钮点击阶段](../build/native-encrypted-force-stop-20261125-acceptance/encrypted-force-stop-bump.png)。这些图验证受支持的绘制原语，不代表与设备屏幕逐像素一致。[回放摘要](../build/native-encrypted-force-stop-20261125-acceptance/playback-summary.json)记录提交数及检查结果。

随机测试密钥只通过应用的独立 `no_backup` 测试文件、主机内存和系统临时目录传递。测试文件在使用后删除，密钥不进入 Intent、日志、录制目录或验收归档。Windows stdin 传输采用 Base64URL 文本，避免随机二进制字节被管道截短；场景图片和录制资源仍使用原有二进制路径。

验收结束后测试密钥已销毁。归档密文无法在缺少原密钥时再次打开。需要完整复验时，应重跑脚本，生成新的随机密钥和录制，而不是把密钥附在归档中。

## 复现

使用 `adb devices` 中已有、已解锁的设备。测试期间保持测试应用在前台。APK 使用 `.glidetest` 后缀，与原应用并存。

```powershell
.\AndroidSessionReplay\gradlew.bat -p AndroidSessionReplay :app:assembleDebug :app:assembleDebugAndroidTest -PglideReplayTestInstall=true --console=plain
adb -s $serial install -r AndroidSessionReplay/app/build/outputs/apk/debug/app-debug.apk
adb -s $serial install -r AndroidSessionReplay/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
python tools/run_native_encrypted_force_stop.py $serial build/native-encrypted-force-stop-new-run
```

脚本负责录制、实际强停、三种密钥检查和桌面复验。它输出 `READY_FOR_SYSTEM_EXPORT` 后，使用打开的系统选择器进入 Download 并保存文件。根据选择器显示的实际文件名，在另一终端写入设备路径：

```powershell
Set-Content -Encoding ascii build/native-encrypted-force-stop-new-run/export-device-path.txt '/sdcard/Download/实际文件名.bin'
```

脚本等待应用写入完成，再比较完整字节。系统创建空目标文件不视为导出完成。两阶段测试只在传入专用参数时运行；普通测试发现会跳过这两项主机编排用例。

若桌面复验失败，脚本最多保留临时测试密钥 90 秒，供修正测试后创建输出目录中的 `desktop-retry` 文件，再重试一次。成功、重试失败或超时都会清理临时密钥。不得将临时密钥复制进归档。

## 后续边界

API 19 真机验收仍暂缓，旧 runtime 和历史恢复继续保留。正式制品发布、Compose 图片和复杂绘制能力不在本轮范围。本轮没有重新执行性能、长时内存或磁盘耗尽测试。
