# 原生 Android 独立视觉录制实测

2026-11-11，在 RMX3823（Android 16）上完成测试。VSC2 已接入实时录制和桌面播放器。图片持续漏采问题已修复，独立文件比 Protobuf 小 31%～75%。图片页、列表的主线程耗时和峰值内存没有改善，因此保留为显式选择的实验格式，不切换 SDK 默认编码。

## 本次改动

图片采集由单个样本改为每轮最多两个样本，沿用全局两个在途位图的预算。缺失图片优先补采，未补齐时每 50 ms 检查，失败重试间隔至少 100 ms。已采集图片每秒刷新，避免遗漏 Drawable 内部变化。丢弃任务时释放整批样本。

不按相同 Bitmap 跨 View 直接复用：同一 Bitmap 的不同 Drawable 可以使用不同 tint。资源写入端按实际像素指纹去重。新增测试覆盖 tint、复用绑定、位图原地修改、布局变化与隐私状态失效。历史帧保留已经提交的资源引用，避免 RecyclerView 重绑定或停止录制后末帧变成占位图。

`ReplayEncoding.VISUAL_V2` 直接写入 `.replay.vsc`。该路径不创建旧 JSON/Protobuf sink，也不调用旧编码器估算体积。图片直接编码无损 WebP，不先编码 PNG 再转换。旧双写探针只用于单独的正确性对照。

桌面播放器通过文件魔数识别 VSC2，直接解码视觉场景和 WebP。写入端和读取端校验块长度、CRC、资源 SHA、结束标记及截断。文件完整关闭后原子替换目标文件。

## 测试口径

- 全部使用原生 `RecyclerView`、`ImageView`、`TextView`、`Choreographer`，不是 Compose 测试页。
- 图片密集页：三列图片持续滚动；另一组使用四张真实照片生成的 48 个不同裁剪位图，不是 48 张独立照片。
- 长列表：10,000 条数据，虚拟化复用；12 秒实际滚动约 50 行，不宣称遍历全部数据。
- 动画：文本和图片的位移、透明度变化。
- 每场景分别运行无录制、Protobuf、独立 VSC2，各 3 次，共 36 次；轮换模式顺序。性能测试没有双写。
- 请求时长 12 秒，实际约 12.4～12.6 秒；主线程采集配置、页面和图片源一致。文件大小是各组中位数，独立运行并非完全相同的帧序列。
- `preDraw P95` 是单次主线程回调耗时；完整 capture P95 另列，二者有重叠，不能相加。PSS 是每秒采样所得的进程峰值，再取三次中位数，不等于 SDK 独占内存，也可能漏掉更短的峰值。

## 体积、主线程和内存

表中箭头均为 Protobuf → VSC2，KiB 为 1024 字节。

| 场景 | 文件 KiB | 减少 | preDraw P95 ms | 峰值 PSS MiB | 无录制 PSS MiB |
| --- | ---: | ---: | ---: | ---: | ---: |
| 图片密集 | 973.1 → 538.1 | 44.7% | 6.77 → 7.24 | 240.7 → 245.3 | 176.0 |
| 48 个不同图片裁剪 | 3955.3 → 2734.3 | 30.9% | 6.67 → 7.14 | 305.5 → 311.4 | 214.5 |
| 长列表 | 226.8 → 57.1 | 74.8% | 7.54 → 7.91 | 186.5 → 194.1 | 172.9 |
| 动画 | 168.2 → 92.2 | 45.2% | 4.37 → 4.28 | 184.8 → 184.3 | 175.8 |

| 场景 | capture P95 ms | Java 堆峰值 MiB | Native 堆峰值 MiB | 结束写入 ms |
| --- | ---: | ---: | ---: | ---: |
| 图片密集 | 14.79 → 15.82 | 56.1 → 62.8 | 33.2 → 34.4 | 639 → 377 |
| 48 个不同图片裁剪 | 14.34 → 13.60 | 94.7 → 93.5 | 63.7 → 69.9 | 985 → 414 |
| 长列表 | 8.19 → 9.76 | 23.3 → 31.4 | 13.6 → 13.9 | 495 → 347 |
| 动画 | 6.69 → 6.97 | 15.9 → 16.3 | 18.0 → 18.7 | 260 → 174 |

录制队列丢弃数均为 0。Choreographer 帧间隔 P95 在图片页约 8.32 ms，列表和动画约 16.65 ms，不能据此宣称消除了卡顿；它没有覆盖尾部停顿的全部情况。三次重复也不足以证明小幅差异具有统计显著性。

体积和结束写入时间改善明确。图片和列表的主线程 P95、PSS 未下降。当前仍在主线程遍历 View 和栅格化图片，VSC2 还需要保留完整场景输入和分段状态。后续应优先减少这部分采集和对象分配，而不是仅继续提高压缩等级。

## 图片覆盖与回放

图片引用覆盖率以裁剪后可见的图片项为分母；统计两秒后的所有录制帧，按图片项数量加权。引用存在不等同于已与手机截图逐像素校验。

| 场景 | 首次全部补齐，Protobuf → VSC2 | 两秒后覆盖率，Protobuf → VSC2 | VSC2 末帧 |
| --- | ---: | ---: | ---: |
| 图片密集 | 1165 → 735 ms | 99.34% → 99.34% | 30/30 |
| 48 个不同图片裁剪 | 1948 → 732 ms | 99.21% → 99.56% | 30/30 |
| 动画 | 8 → 9 ms | 100% → 100% | 完整 |

原先只记录少量图片的持续漏采已消除。冷启动和滚动中新出现的图片仍会短暂占位，没有宣称每一帧都达到 100%。两种格式都使用修复后的采集器，避免拿不完整的旧文件作为体积基准。

另补充一次 45 秒的不同图片裁剪页独立录制：文件 3003.0 KiB，峰值 PSS 310.5 MiB，preDraw P95 10.14 ms，两秒后覆盖率 98.69%，末帧仍完整。内存经历回收，没有在这次短测中持续单调上涨；单次 45 秒不足以证明不存在泄漏。较长滚动的覆盖率有所下降，说明瞬时补采延迟仍需优化。这组保存在 `build/visual-independent-v2-long`，不混入三次短测中位数。

回放验证分两组：额外的同次 JSON/VSC2 双写用于验证编码是否保留采集内容；实际独立 VSC2 文件由 Kotlin 原生解码器和独立 Python 解码器分别还原，再用同一桌面渲染器比较。正确性双写不计入性能结果。图片缩放限制仍为最长边 256 px，零像素差异只证明采集结果在两条回放路径上一致，不代表与原生手机屏幕完全相同。

最终 8 组共比较 6837 个时间点，差异像素均为 0。其中，同次采集对照 2735 个时间点，独立文件双解码器对照 4102 个时间点。覆盖帧时间、事件时间和结束时间。图片 tint、变更及隐私回归的 7 项实机测试通过；core 77 项、file 164 项单元测试、播放器 shared 175 项 JVM 测试及 Python 13 项测试均通过。最终桌面验证还检查了独立文件正常打开，以及截断和校验破坏时拒绝读取。

## 协议决定

固定本轮协议为 [VSC2](visual-scene-v2-protocol.md)：精简视觉项、公共位移、独立资源、局部样式和裁剪表、分段检查点。实时默认参数为 Deflate 6；只有压缩更小时才保存压缩块。资源采用无损 WebP，API 30 以下使用 PNG。无需兼容旧文件布局。

这个选择基于当前设备的实测与已完成的图片编码实验，不代表已证明优于所有 Brotli/Zstd 实现。当前只有明文输出，尚无崩溃后前缀恢复、随机寻址索引、惰性回放；达到大小上限时失败，不保证生成可播放的截断文件。因此这是可继续验证的协议版本，不是生产默认格式定案。

## 复现与产物

最终数据目录是 `build/visual-independent-v2`。此前的 `visual-independent`、`visual-independent-final` 属于探索版本，不用于上述结论。

```powershell
python tools/run_visual_live.py --serial <设备序列号> --root build/visual-independent-v2 --scenes images images-unique list animation --modes none reference visual --repeats 3 --seconds 12
python tools/run_visual_live.py --serial <设备序列号> --root build/visual-independent-v2 --scenes images images-unique list animation --modes paired-json --repeats 1 --seconds 12
python tools/prepare_independent_validation.py --root build/visual-independent-v2
```

在 `SessionReplayPlayer` 下，设置 `VISUAL_PROTOTYPE_ROOT` 为上述目录的 `reference-export` 绝对路径，运行 `VisualScenePrototypeTest.exportSourceStates`。再将环境变量设为 `validation`，运行该导出测试及 `compareRenderedFrames`。外部录制文件改变时需要 `--rerun-tasks`。

```powershell
python tools/summarize_visual_independent.py --root build/visual-independent-v2
python tools/visual_independent_report.py --root build/visual-independent-v2
```

`summary.json` 保存统计值，`coverage.json` 保存逐次图片覆盖率，`validation/pixel-results.json` 保存像素验证结果，`index.html` 提供截图对照播放。每次仪器测试的 JSON、日志和原始录制文件均保留。
