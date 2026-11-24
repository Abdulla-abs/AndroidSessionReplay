# VSC3 长时录制验证

## 设备与负载

2026-11-12 在 RMX3823（Android 16，API 36）上录制。测试应用先在同一页面预热 20 s，再单独写入 720 s 的明文 VSC3。

页面使用原生 `ListView`，数据源有 10,000 行。每 1.6 s 向后滚动 3 行，复用行视图和位图。每行绘制不同图案，图片按原有配置以无损 PNG 编码，单边上限为 256 px。场景采样周期仍为 100 ms。

录制器的诊断开关默认关闭。此用例打开开关，记录队列条目、预算字节、在途图片、活跃图片绑定和写入器索引条目的峰值。`adb` 约每 15 s 采集一次 `dumpsys meminfo`，记录进程 PSS 和 Java、原生堆的驻留量。队列预算字节与进程实际内存属于不同测量口径。 [Android 内存测量说明](https://developer.android.com/topic/performance/memory/guide/tools-overview)

## 录制与容量结果

录制时长为 720.016 s，终止状态为 `Stopped`。共接受 7,117 次场景采样，最大采样间隔为 135 ms。文件大小为 11,708,584 字节，包含 8,486 次提交和 1,367 个 PNG 块。回放中实际看到的最大行号为 1,358。

| 检查项 | 观测结果 | 边界验证 |
| --- | --- | --- |
| 录制队列 | 峰值 3 项、331,498 字节 | 上限 32 项、8 MiB。单元测试分别压满两种预算，验证正在消费的任务也占预算，溢出后按序排空已接受的任务 |
| 图片采集与绑定 | 2 个在途任务，最多 16 个候选和 16 个活跃绑定 | 两个图片任务槽均被使用。录制侧的绑定数随活跃场景变化，历史 PNG 写入文件 |
| 写入器索引 | 266 个检查点，40 个索引页，其中 37 页在录制中写入。写入器最多保留 17 条待写索引引用 | 最终索引共 3 层。每层最多保留 7 条待写引用，满 8 条时写页 |
| 读取器缓存 | 峰值 8 个索引页、256 条资源验证记录 | 531 个随机时间点的场景与按时间顺序读取的结果一致。另用 1,025 个检查点验证中断恢复时最多保留 512 个稀疏索引项 |
| 桌面图片缓存 | 峰值 16,715,776 字节（15.94 MiB） | 上限 16 MiB，按解码尺寸计费。96 次随机跳转后重读早、中、晚三帧，像素哈希一致 |

## 进程内存

录制期间共采集 46 个内存样本。PSS 采样峰值为 111.5 MiB。末段 PSS 中位数比首段高 2.32 MiB，同期历史资源数和检查点数继续增加。

| 录制时间 | 样本数 | PSS 中位数 | Java 堆驻留中位数 | 原生堆驻留中位数 |
| --- | ---: | ---: | ---: | ---: |
| 0～3 min | 12 | 107.30 MiB | 15.04 MiB | 16.04 MiB |
| 3～6 min | 11 | 105.71 MiB | 14.40 MiB | 14.79 MiB |
| 6～9 min | 12 | 108.19 MiB | 14.78 MiB | 16.46 MiB |
| 9～12 min | 11 | 109.62 MiB | 15.15 MiB | 17.52 MiB |

约在第 220 s，测试 Activity 短暂进入后台，约 4 s 后恢复前台。文件保留了 36 次空场景采样。该时段的 PSS 为 45.5 MiB，这个样本保留在统计中。

本轮验证范围为 Android 16 的单次明文长录和桌面回放。Android 4.4 实机验收暂缓。

## 复现

在仓库根目录运行以下 PowerShell 命令。将 `$serial` 设为 `adb devices` 列出的设备序列号，并指定一个新输出目录。

```powershell
.\AndroidSessionReplay\gradlew.bat -p AndroidSessionReplay :replay-v3-smoke:assembleDebug
$output = 'build/vsc3-long-retest'
python tools/run_vsc3_long.py $serial $output --seconds 720
$env:VSC3_LONG_RECORDING = (Resolve-Path "$output/long.vsc3").Path
.\AndroidSessionReplay\gradlew.bat -p AndroidSessionReplay :replay-format:test --rerun :replay-sdk:testDebugUnitTest
.\SessionReplayPlayer\gradlew.bat -p SessionReplayPlayer :desktopApp:test --tests '*.VisualDesktopSessionTest.longDeviceRecordingEvictsImagesAndRendersAfterSeekingBack' --rerun
```

本次原始输出位于 `build/vsc3-long-api36-720`。目录包含录制文件 `long.vsc3`、内存采样 `memory.csv` 和 `meminfo.txt`、峰值日志 `diagnostics.log`、前后台切换日志 `activity-lifecycle.log` 和内存曲线 `memory.png`。
