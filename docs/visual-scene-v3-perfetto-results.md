# VSC3 图片采集 Perfetto 诊断与复测

## 去重前后的 trace

2026-11-12 在同一台 RMX3823（Android 16，API 36）上录制重复图片页和 48 张裁剪图页。诊断使用归档的去重前 APK、去重后 APK、增加 VSC3 埋点的去重版 APK 和修复版 APK。每版每页采一条 trace，另用关闭 Perfetto 的测试统计性能。

归档版用主线程的 `RV Scroll` 切片确定滚动区间。带埋点的版本用 `ReplayBenchmark.workload` 标记区间。Perfetto 用调度事件计算实际在 CPU 上运行的时间，并用运行时的 CPU 频率估算工作量。帧工作 P95/P99 仍沿用基线的 Android FrameMetrics 口径。 [查询 SQL](../tools/vsc3_perfetto.sql) · [基线口径](visual-scene-v3-performance-baseline.md)

| 去重前 → 去重后，每页一条 trace | 重复图片页 | 48 张裁剪图页 |
| --- | ---: | ---: |
| 帧工作 P95（ms） | 2.56 → 2.20 | 2.16 → 3.00 |
| `Choreographer#doFrame` CPU P95（ms） | 3.32 → 2.52 | 2.75 → 3.72 |
| `Choreographer#doFrame` 可运行等待 P95（ms） | 0.29 → 0.35 | 0.24 → 0.58 |
| `Record View#draw()` CPU P95（ms） | 0.85 → 0.62 | 0.61 → 0.97 |
| `Record View#draw()` 按运行时间加权频率（MHz） | 1,273 → 887 | 1,756 → 1,102 |
| `Record View#draw()` 估算 CPU 周期 P95（百万） | 1.01 → 0.79 | 1.10 → 0.99 |
| 写线程 CPU 总时间（ms） | 7,143 → 1,163 | 7,568 → 2,389 |

48 张裁剪图页复现了 P95 上升。View 绘制的估算周期数下降，耗时随运行频率降低而上升。帧内可运行等待也增加。四条归档 trace 的帧内不可中断等待 P95 均为 0 ms。重复图片页的单次 trace 没有复现 P95 上升，两页的频率都随写线程 CPU 用量下降。此次采集未固定 CPU 频率，频率变化与去重的因果关系仍未单独验证。

## 主线程采集

去重版的采样回调每 100 ms 运行一次。两页的采样回调 P95 分别为 22.48 ms 和 25.08 ms，实际占用 CPU 的时间接近回调耗时。采样的主要开销是遍历 View 树和软件栅格化图片。该回调在帧工作统计区间之外执行，也会占用相邻帧可以使用的主线程时间。PNG 编码在写线程执行。

去重版的重复图片页有 100 帧预计在采样期间开始，其中 12 帧超出应用帧截止时间。其余 606 帧有 7 帧超时。48 张裁剪图页的两组分别为 32/103 帧和 11/576 帧。

| 带埋点的去重版 → 最终修复版，每页一条 trace | 重复图片页 | 48 张裁剪图页 |
| --- | ---: | ---: |
| 主线程采样 P95（ms） | 22.48 → 10.88 | 25.08 → 17.98 |
| 主线程采样 CPU 总时间（ms） | 1,900 → 808 | 2,049 → 1,545 |
| 场景遍历 CPU 总时间（ms） | 852 → 531 | 940 → 620 |
| 主线程图片采集 CPU P95（ms） | 6.73 → 0.44 | 7.59 → 5.09 |
| FrameTimeline 应用超时帧数 | 19 → 1 | 43 → 3 |

Android 9 及以上对符合条件的不可变软件位图，在主线程用 `Picture` 记录绘制命令，再在原写线程生成像素。最多有两个图片任务，每个任务最多保留一张不超过 2 MiB 的源图。可变位图、带自定义着色器或平铺的位图沿用同步栅格化。48 张裁剪图用的是可变位图。场景遍历直接比较现有图片的属性，只在修订变化时复制矩阵、边界和状态数组。 [Android Picture 文档](https://developer.android.com/reference/android/graphics/Picture)

两个页面的采集周期为 100 ms，每次最多采两张图，图片最长边为 256 px，输出无损 PNG。会话去重缓存为 4 MiB。图片提交前仍检查视图身份、修订、可见性和隐私。两个带埋点版本的 PNG SHA-256 集合逐页一致，分别有 8 张和 48 张 PNG。实机像素测试覆盖了裁剪、内边距、着色和透明度，后台和同步两条路径都与软件 Canvas 的参考像素一致。录制的着色、遮挡和解除遮挡序列通过桌面回放验证。

## 关闭 Perfetto 的复测

归档去重版和最终修复版各跑 3 轮，每轮每页录制 12 s，电池温度为 34.7 °C～35.8 °C。表中为逐轮指标的中位数，队列和采样间隔取峰值。图像时间轴每 20 ms 取样。最终版 6 轮的 PNG 哈希集合均与归档去重版一致。

| 指标，归档去重版 → 最终修复版 | 重复图片页 | 48 张裁剪图页 |
| --- | ---: | ---: |
| 主线程帧工作 P95 / P99（ms） | 3.71 / 5.15 → 3.38 / 7.34 | 3.59 / 6.14 → 3.19 / 5.06 |
| 帧回调间隔 P95 / P99（ms） | 33.26 / 33.27 → 16.64 / 16.64 | 33.25 / 33.26 → 16.67 / 33.27 |
| 主线程 CPU（ms/s） | 344 → 286 | 337 → 298 |
| 进程 CPU（ms/s） | 890 → 896 | 985 → 889 |
| 峰值进程 PSS（MiB） | 205.3 → 204.5 | 248.7 → 244.6 |
| 峰值 Java / 原生堆（MiB） | 23.9 / 40.3 → 23.4 / 40.2 | 32.7 / 75.8 → 32.1 / 72.8 |
| 文件大小（KiB） | 618.6 → 618.3 | 3,421.6 → 3,421.5 |
| 首张图片 / 首次全齐（ms） | 60 / 1,640 → 60 / 1,660 | 80 / 1,680 → 60 / 1,680 |
| 2 s 后图片加权覆盖率 | 99.36% → 99.34% | 99.14% → 99.17% |
| 队列条目峰值 / 预算峰值（KiB） | 3 / 293.9 → 3 / 358.2 | 4 / 364.5 → 4 / 370.8 |
| 采样最大间隔（ms） | 106 → 106 | 114 → 110 |

两个页面的主线程帧工作 P95 均下降，仍高于去重前的 2.48 ms～2.71 ms 和 2.62 ms～2.67 ms。重复图片页的主线程 CPU 下降 17%，帧回调间隔 P95 减半，帧工作 P99 上升 2.19 ms，首次全齐晚一个时间轴取样步长。两组共 12 轮，均正常发布，队列丢弃和 FrameMetrics 丢失均为 0。 [去重前两批对照](visual-scene-v3-image-dedup-results.md)

中间修复版与归档去重版还按两种安装顺序各跑了一轮。重复图片页的帧工作 P95 分别为 3.58 ms 对 3.09 ms 和 3.26 ms 对 3.45 ms，两轮都测到修复版的主线程 CPU 降低。单轮 P95 随批次波动。

Android 4.4 实机测试继续暂缓。

## 复现

按原性能基线的命令构建 APK 后，在仓库根目录执行。用 `--apk-dir` 可以指定已归档的 APK 对。 [构建参数](visual-scene-v3-performance-baseline.md)

```powershell
python tools/run_vsc3_baseline.py --serial $serial --root build/vsc3-trace --scenes images images-unique --modes vsc3 --repeats 1 --seconds 12 --perfetto
$trace = 'build/vsc3-trace/images-vsc3-1/recording-1.pftrace'
python trace_processor --query-string (Get-Content tools/vsc3_perfetto.sql -Raw) $trace

$root = 'build/vsc3-retest'
python tools/run_vsc3_baseline.py --serial $serial --root $root --scenes images images-unique --modes vsc3 --repeats 3 --seconds 12
$env:VSC3_BASELINE_DIR = (Resolve-Path $root).Path
.\SessionReplayPlayer\gradlew.bat -p SessionReplayPlayer :desktopApp:test --tests '*VisualBaselineExportTest' --rerun
python tools/summarize_vsc3_baseline.py --root $root
```

Perfetto 原始 trace 和逐条查询结果保存在 `build/vsc3-perfetto-legacy-api36`、`build/vsc3-perfetto-dedup-api36`、`build/vsc3-perfetto-marked-api36` 和 `build/vsc3-perfetto-final-api36`。关闭 Perfetto 的主对照数据保存在 `build/vsc3-perf-untraced-dedup-api36` 和 `build/vsc3-perf-untraced-final-api36`。交替安装的数据见 `build/vsc3-perf-countercheck-*`。每批保留 APK 哈希。
