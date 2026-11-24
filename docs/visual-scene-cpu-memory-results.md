# 原生录制的 CPU 与内存优化

2026-11-12，本轮优化沿用 VSC2 协议、Deflate 6、无损 WebP，以及原生图片密集页、48 个不同图片裁剪页、长列表和动画。正常场景采样仍为 100 ms，全量检查点仍为 1000 ms，图片最长边仍为 256 px。没有降低图片质量、刷新频率或在途位图预算。

## 实现变化

图片补采现在只检查最近一次场景发现的 ImageView。没有实际变化时，不再重走整个 View 树，而是向写入线程提交共享场景的图片更新任务。Drawable 替换、清空、可见性变化和隐私变化会触发新的场景采集。这条回退路径保留了原有更新语义，不能为了减少遍历而删除。

采集器同时跟踪没有 Drawable 的 ImageView，否则清空图片后再绑定新图可能无法被发现。后台写入仍重新验证候选有效性、隐私版本和采集期限，资源提交后才发布引用。旧场景的补采任务不能覆盖已替换或分离的窗口。

写入线程缓存不可变窗口快照和图片节点索引。只有资源引用改变时才复制节点列表，其他节点对象继续共享。场景合并器不再为每次输出复制整个窗口 Map，VSC2 路径也不再保存旧格式差分需要的额外场景引用。分段大小估算直接计算 JSON 字符长度，避免每帧为了估算大小再序列化一次完整记录。

移除补采的附带整树采集后，正常采样必须自行发现纯位移。因此场景签名补充了 translationX、translationY、scrollX 和 scrollY。专门的实机测试关闭图片采集、将周期全量间隔设为 30 秒，验证短时间内的五个位移位置都能被记录。

## 比较方法

优化前 APK 加入同样的 Perfetto 标记和 ART 分配统计后保存，再构建优化后 APK。两组各四个原生场景，每场景三次、每次 12 秒。普通性能测试不启用系统追踪，也不双写；Perfetto 使用额外的诊断录制，不混入普通测试中位数。

Perfetto 记录调度、唤醒、CPU 频率、应用 Trace 切片、ART GC 和每 100 ms 的进程内存。CPU 时间通过调度区间计算，不把切片等待时间当作 CPU 执行时间。`Replay.tree`、`Replay.writerTask`、`Replay.visualScene` 等切片存在嵌套，不能直接相加。

PSS（Proportional Set Size，按共享比例分摊的驻留内存）取每次录制的一秒采样峰值，再取三次中位数。Java 分配量取 ART 累计分配字节在录制区间的差值，包含测试应用自身分配，不是 SDK 独占分配量。Perfetto 的 RSS 与 PSS 口径不同，不混为同一指标。

正常场景的 100 ms 采样保持不变。输出帧数可能减少，因为补图不再生成额外的完整几何场景；不能用输出总帧数直接推算正常采样率。除逐帧图片引用覆盖率外，本轮同时报告按“可见图片数 × 持续时间”加权的覆盖率，避免补采帧数量不同造成比较偏差。

## 普通录制结果

以下均为三次中位数，箭头表示优化前 → 优化后。两组都是独立 VSC2 写入，比较的是本轮优化，不是再次比较 Protobuf 和 VSC2。

| 场景 | Java 累计分配 MiB | 分配减少 | 峰值 PSS MiB | preDraw P95 ms | 文件 KiB |
| --- | ---: | ---: | ---: | ---: | ---: |
| 图片密集 | 102.5 → 75.3 | 26.5% | 245.6 → 232.2 | 11.07 → 11.81 | 540.5 → 515.1 |
| 48 个图片裁剪 | 132.7 → 104.8 | 21.0% | 309.1 → 297.9 | 11.42 → 12.52 | 2735.0 → 2709.2 |
| 长列表 | 46.3 → 32.6 | 29.6% | 197.4 → 185.5 | 7.02 → 7.84 | 57.9 → 49.6 |
| 动画 | 14.7 → 11.6 | 21.1% | 184.3 → 183.1 | 4.49 → 4.24 | 91.9 → 89.1 |

整树采集次数分别从 213、212、167、170 次下降到 122、121、125、125 次。ART 累计 GC 时间分别从 93、98、47、36 ms 下降到 80、83、46、35 ms。ART 的 GC 时间不是主线程暂停时间，不能据此直接推算卡顿。所有有效普通录制的队列丢弃数均为 0。

分配量和峰值内存确实下降，但图片页和列表的单次 preDraw P95 没有改善。这轮主要减少重复执行次数和临时对象，并没有消除单次遍历的成本。三次重复、单台设备、顺序运行也不足以证明小幅差异具有统计显著性，不能把这些结果概括成“各项性能都提升”。

## Perfetto CPU 结果

下表来自额外的诊断录制，每场景、每版本各一次。单位是每录制秒消耗的 CPU 毫秒，按首个至最后一个 SDK 切片的区间归一化。它不是三次普通测试的中位数，也不是百分比。

| 场景 | 采集 CPU ms/s | 视觉场景构建 CPU ms/s | 应用主线程 CPU ms/s | 写入线程 CPU ms/s |
| --- | ---: | ---: | ---: | ---: |
| 图片密集 | 170.9 → 125.3 | 130.7 → 74.5 | 340.7 → 291.7 | 245.5 → 183.5 |
| 48 个图片裁剪 | 173.4 → 136.0 | 161.4 → 81.3 | 370.2 → 336.9 | 327.5 → 241.7 |
| 长列表 | 71.5 → 48.3 | 175.6 → 123.2 | 359.4 → 309.7 | 281.8 → 228.2 |
| 动画 | 70.2 → 46.5 | 103.9 → 57.4 | 246.5 → 211.0 | 126.0 → 72.5 |

采集列是互不嵌套的 `Replay.tree` 与 `Replay.imagePoll` CPU 时间之和。它们包含栅格化，不能再加一次 `Replay.imageRaster`。应用主线程列还包含页面本身的 UI 工作，写入线程列包含事件等其他工作，均不能与前两列相加。

诊断录制中，采集 CPU 减少约 22%～34%，视觉场景构建 CPU 减少约 30%～50%。图片栅格化次数分别为 186 → 186、188 → 187、0 → 0、13 → 13，独立运行存在轻微时序差异，没有通过降低图片刷新频率获取收益。

图片密集页的基线中，`Replay.tree` 使用 2149 ms CPU，`Replay.visualScene` 使用 1644 ms CPU，`Replay.chunk` 只使用约 36 ms CPU。主要问题确实是采集与场景构建，而非压缩。`Replay.imageValidateWait` 的基线墙钟时间约 139 ms，其中实际 CPU 约 45 ms；调度记录中的唤醒线程是主线程，和后台等待主线程验证图片的实现一致，不能把全部等待时间算成编码 CPU。

已检查目标线程状态、GC、全局最长切片和 D 状态。最终四组追踪的主线程没有 D 状态阻塞，写入线程的 D 状态累计最多约 0.28 ms，未见主要耗时来自 I/O 阻塞的证据。当前追踪不含对象分配调用栈或堆引用图，无法把减少的每个字节准确归属到某个对象类型。

核心 CPU 查询如下，完整查询与结果保存在追踪目录。调度与切片通过唯一标识连接，不使用可复用的系统 tid 作为主键。

```sql
INCLUDE PERFETTO MODULE slices.cpu_time;
INCLUDE PERFETTO MODULE slices.with_context;
SELECT s.upid, s.utid, s.name, count(*) AS calls,
       sum(s.dur) / 1e6 AS wall_ms,
       sum(c.cpu_time) / 1e6 AS cpu_ms
FROM thread_slice s
JOIN thread_slice_cpu_time c ON c.id = s.id
WHERE s.name GLOB 'Replay.*' AND s.dur >= 0
GROUP BY s.upid, s.utid, s.name;
```

## 图片完整性

两秒后的时间加权覆盖率，图片密集页从约 99.43% 到 99.47%；48 个图片裁剪页从约 99.42% 到 99.47%。末帧均为 30/30，资源数分别保持为 8 和 48。图片仍然存在短暂补采占位，没有声称全程 100% 完整。

原先逐帧计数的覆盖率分别从约 98.72%、98.71% 变为 98.48%、98.48%。此指标也保留在原始数据中：减少已补齐时的冗余全场景帧，会改变不同状态的计数权重。因此同时给出按持续时间加权的结果，不隐藏逐帧指标的下降，也不把它直接解释为显示占位时间增加。

10 项原生仪器测试通过，覆盖 tint、Drawable 替换、位图原地修改、清空后重绑定、隐私、纯位移和静态周期检查点。core 79 项、file 164 项单元测试及 Python 13 项测试通过。队列回归验证了图片更新任务被拒绝、淘汰、清空或关闭时，会释放位图预算。

最终回放验证共 8 组、5849 个时间点，差异像素均为 0。其中，同次采集的 JSON/VSC2 对照为 2902 个时间点，实际独立文件的 Kotlin/Python 双解码器对照为 2947 个时间点。覆盖帧时间、事件时间和结束时间。桌面正常入口读取独立文件、截断拒绝和损坏校验也通过。

这些像素结果证明优化后的采集内容在两条回放路径中一致，不是优化前后在相同手机时刻的截图对照，也不代表与手机原屏逐像素相同。正常采样率、图片参数、图片变更回归和时间加权覆盖率用于补充验证采集完整性。

## 持续录制补测

不同图片裁剪页和长列表各补充一次请求 45 秒的录制，包含内存统计开销后实际约 47 秒。结果保存在 `build/visual-cpu-verified-long`，不混入三次短测中位数。

| 场景 | 文件 KiB | 峰值 PSS MiB | Java 累计分配 MiB | preDraw P95 ms |
| --- | ---: | ---: | ---: | ---: |
| 48 个图片裁剪 | 2904.5 | 297.2 | 294.5 | 12.35 |
| 长列表 | 181.9 | 191.5 | 122.3 | 7.72 |

两组队列丢弃均为 0。图片页末帧 30/30，时间加权覆盖率 99.42%，逐帧覆盖率 98.45%。这组补测没有同长度的本轮基线，不能据此计算优化百分比，也不足以证明长期不存在内存泄漏。

## 证据与复现

优化前普通测试在 `build/visual-cpu-before`，优化后最终普通测试在 `build/visual-cpu-verified`。`visual-cpu-after` 和 `visual-cpu-final` 是中间版本，不能作为最终结论。中间版本一次列表测试耗时 104 秒，停止时录制已处于 Stopped 状态，测试失败，没有计入统计；最终版本的三次列表测试均通过。

对应 Perfetto 目录为 `build/visual-cpu-before-traces` 和 `build/visual-cpu-verified-traces`，包含原始 `.pftrace`、配置、查询 SQL 的 JSON 存档、CSV 和分析 JSON。使用官方 `trace_processor`，可在 Perfetto UI 中打开原始文件。

```powershell
python tools/run_visual_live.py --serial <设备> --root build/visual-cpu-verified --apk-dir build/visual-cpu-verified/apks --scenes images images-unique list animation --modes visual --repeats 3
python tools/run_visual_live.py --serial <设备> --root build/visual-cpu-verified-traces --apk-dir build/visual-cpu-verified/apks --scenes images images-unique list animation --modes visual --repeats 1 --perfetto
python tools/analyze_visual_perfetto.py --root build/visual-cpu-verified-traces
python tools/summarize_visual_independent.py --root build/visual-cpu-verified
```

APK 哈希和命令参数记录在各目录的 `run-manifest-visual.json`。回放正确性另做同次 JSON/VSC2 对照及独立文件的 Kotlin/Python 双解码器对照，不纳入 CPU、内存数据。

交互报告为 `build/visual-cpu-verified/index.html`，可切换场景、拖动时间和播放截图对照。普通性能汇总在 `comparison.json`，归一化 CPU 对比在 `trace-comparison.json`。本轮没有修改 VSC2 线格式、压缩参数或 SDK 默认编码。
