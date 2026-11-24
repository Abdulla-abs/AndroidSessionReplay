# 重复图片页 P95 的逐帧诊断

## 复现与对齐

2026-11-13 在 RMX3823（Android 16，API 36）交替运行 4 组基线和最终版。第 1、3 组先跑基线，第 2、4 组先跑最终版。应用 APK 与上轮验收一致，两版共用本轮测量 APK。每次预热 1.5 s，滚动约 12 s。录制配置保持 100 ms、最长边 256 px 和无损 PNG。8 次录制均正常结束，各自包含同一组 8 张 PNG。

测量 APK 同时导出 FrameMetrics 的预期 VSync、实际 VSync、输入、动画、布局和绘制耗时。Perfetto 用 VSync ID 连接预期帧时间线与主线程 `doFrame`。分析脚本用 trace 的 MONOTONIC 时钟快照换算 FrameMetrics 时间戳，再按预期 VSync 做一对一匹配。5,734 帧全部匹配，最大时间差 833 ns，FrameMetrics 丢失为 0。

| 配对 | 基线 P95 / P99（ms） | 最终版 P95 / P99（ms） | P95 增量（ms） |
| --- | ---: | ---: | ---: |
| 1 | 2.80 / 3.86 | 3.36 / 5.96 | 0.55 |
| 2 | 2.05 / 4.46 | 3.29 / 5.69 | 1.23 |
| 3 | 2.07 / 4.81 | 3.29 / 5.77 | 1.22 |
| 4 | 2.19 / 4.21 | 3.63 / 6.94 | 1.44 |
| 中位数 | 2.13 / 4.34 | 3.32 / 5.86 | 1.22（配对差中位数） |

## 帧工作为何变长

按每轮 FrameMetrics 选出帧工作最慢的 5%。下表先在轮内取平均，再取 4 轮中位数。频率按该阶段的 CPU 时间加权，周期数由调度区间内的频率和运行时间估算。只使用频率完整的阶段切片计算频率和周期。

| 尾部帧指标 | 基线 | 最终版 |
| --- | ---: | ---: |
| FrameMetrics 帧工作（ms） | 3.43 | 4.64 |
| 动画阶段（ms） | 2.33 | 3.04 |
| 布局阶段（ms） | 0.17 | 0.27 |
| 绘制阶段（ms） | 0.90 | 1.32 |
| 整帧 CPU 实际运行（ms） | 3.76 | 5.29 |
| 整帧可运行等待（ms） | 0.15 | 0.24 |
| 整帧不可中断等待（ms） | 0.00 | 0.00 |
| 动画阶段 CPU 实际运行（ms） | 2.29 | 2.95 |
| 动画阶段估算周期（百万） | 3.76 | 2.59 |
| 动画阶段 CPU 加权频率（MHz） | 1,685 | 881 |
| `RV Scroll` CPU 实际运行（ms） | 1.93 | 2.36 |
| `RV Scroll` 估算周期（百万） | 3.24 | 2.09 |
| `RV Scroll` CPU 加权频率（MHz） | 1,664 | 891 |
| `Record View#draw()` CPU 加权频率（MHz） | 1,656 | 790 |

退步主要发生在页面的动画和滚动阶段。四组配对中，最终版动画阶段的执行频率都下降，CPU 实际运行时间都增加。估算周期在第一组持平，其余三组下降。调度等待约增加 0.09 ms，明显小于 CPU 实际运行的增量。最终版进程 CPU 在四组均下降，这与较低的 CPU 频率同时出现。现有数据能解释帧尾耗时增加的直接来源。系统为何把这些帧调度到较低频率，还需要单独验证。

## 固定性能模式对照

另做两组交替配对。设备启用固定性能模式后，CPU 0–2 的频率下限从约 557 MHz 提高到 1,459 MHz。CPU 3–7 仍可变频，实测动画阶段的加权频率仍不同。测试结束后关闭了固定性能模式。

| 配对 | P95 基线 → 最终版（ms） | 动画阶段 CPU 频率基线 → 最终版（MHz） |
| --- | ---: | ---: |
| 1 | 2.10 → 3.56 | 1,734 → 839 |
| 2 | 2.18 → 2.63 | 1,654 → 1,291 |

第二组的频率差和 P95 差同时缩小。设备模式未使两版在相同频率下执行，因此无法用这组对照确认系统选择低频的原因。直接来源仍是低频下更长的执行时间。见[固定性能模式分轮汇总](../build/vsc3-aligned-fixed-api36/aligned-summary.csv)。

## 复现命令

```powershell
.\AndroidSessionReplay\gradlew.bat -p AndroidSessionReplay :app:assembleDebugAndroidTest -PglideReplayTestInstall=true -Pvsc3BaselinePng=true
$apks = 'build/vsc3-aligned-retest-apks'
New-Item -ItemType Directory $apks
Copy-Item build/vsc3-acceptance-api36/final-apks/app-debug.apk $apks
Copy-Item AndroidSessionReplay/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk $apks
$output = 'build/vsc3-aligned-retest'
python tools/run_vsc3_baseline.py --serial $serial --root $output --baseline-apk-dir build/vsc3-performance-api36/apks --apk-dir $apks --modes vsc3 --scenes images --repeats 4 --seconds 12 --perfetto --aligned-frames
python tools/compare_vsc3_aligned_frames.py --root $output
```

原始录制、trace、逐帧对齐表和 APK 哈希见[运行目录](../build/vsc3-aligned-api36)和[分轮汇总](../build/vsc3-aligned-api36/aligned-summary.csv)。API 19 实机继续暂缓，旧 runtime 保留。
