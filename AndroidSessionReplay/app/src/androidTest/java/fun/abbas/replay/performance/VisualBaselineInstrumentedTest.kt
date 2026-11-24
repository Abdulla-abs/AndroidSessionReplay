package `fun`.abbas.replay.performance

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.os.Trace
import android.view.FrameMetrics
import android.view.Window
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import `fun`.abbas.replay.format.VisualCompletion
import `fun`.abbas.replay.format.VisualEndReason
import `fun`.abbas.replay.format.VisualRecordingReader
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.api.ReplayStartResult
import `fun`.abbas.replay.recorder.api.ReplayStopResult
import `fun`.abbas.replay.recorder.api.RecordingStopReason
import `fun`.abbas.replay.recorder.api.SessionReplay
import `fun`.abbas.replay.recorder.core.BuildConfig
import `fun`.abbas.replay.recorder.sink.VisualStreamIntegrity
import `fun`.abbas.replay.recorder.startSessionReplayBlocking
import `fun`.abbas.replay.sdk.VisualRecording
import `fun`.abbas.replay.sdk.VisualRecordingResult
import `fun`.abbas.replay.sdk.VisualReplay
import `fun`.abbas.replay.sdk.VisualReplayConfig
import `fun`.abbas.replay.sdk.VisualStartResult
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VisualBaselineInstrumentedTest {
    @Test
    fun record() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("Run through tools/run_vsc3_baseline.py", args.getString("run") != null)
        require(Build.VERSION.SDK_INT >= 26)
        check(BuildConfig.VSC3_BASELINE_PNG) { "Build the benchmark APK with -Pvsc3BaselinePng=true" }
        val scene = requireNotNull(args.getString("scene"))
        val mode = requireNotNull(args.getString("mode"))
        val run = requireNotNull(args.getString("run"))
        val seconds = args.getString("seconds")?.toInt() ?: 12
        require(mode in listOf("none", "protobuf", "vsc2", "vsc3"))
        require(scene in listOf("images", "images-unique", "list", "animation"))
        require(run.matches(Regex("[a-zA-Z0-9_-]+")) && seconds in 3..30)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val output = File(context.filesDir, "visual-baseline/$run").apply { check(mkdirs()) }
        val request = Intent(context, VisualBenchmarkActivity::class.java)
            .putExtra("scene", scene)
            .putExtra("visual", mode == "vsc2")
            .putExtra("skipLegacyRecorder", mode == "vsc3" || mode == "none")
        val oldFileName = if (mode == "vsc2") "recording.replay.vsc" else "recording.replay.pb"
        val report = JSONObject().put("scene", scene).put("mode", mode).put("run", run).put("seconds", seconds)
        val result = CountDownLatch(1)
        var modern: VisualRecording? = null
        var modernResult: VisualRecordingResult? = null
        var legacyResult: ReplayStopResult? = null
        var finalizedAt = 0L
        val frames = FrameSamples(args.getString("alignedFrames") == "true")
        try {
            ActivityScenario.launch<VisualBenchmarkActivity>(request).use { scenario ->
                SystemClock.sleep(1_500)
                scenario.onActivity { activity ->
                    check(activity.host.isShown && activity.host.hasWindowFocus()) { "Benchmark window is not focused" }
                    frames.attach(activity.window)
                    if (mode == "vsc3") {
                        val start = VisualReplay.start(activity, VisualReplayConfig(outputDirectory = output, collectDiagnostics = true)) {
                            modernResult = it
                            finalizedAt = SystemClock.elapsedRealtime()
                            result.countDown()
                        }
                        modern = (start as VisualStartResult.Started).recording.also { it.attach(activity.window) }
                    }
                }
                if (mode == "protobuf" || mode == "vsc2") {
                    val started = startSessionReplayBlocking(ReplayOutput(output, oldFileName))
                    assertTrue(started.toString(), started is ReplayStartResult.Success)
                }
                val before = Debug.getRuntimeStats()
                var processCpuStart = 0L
                var mainCpuStart = 0L
                var startNs = 0L
                scenario.onActivity { activity ->
                    processCpuStart = Process.getElapsedCpuTime()
                    mainCpuStart = Debug.threadCpuTimeNanos()
                    startNs = System.nanoTime()
                    if (Build.VERSION.SDK_INT >= 29) Trace.beginAsyncSection("ReplayBenchmark.workload", 0)
                    activity.begin()
                }
                val memories = JSONArray()
                repeat(seconds) { second ->
                    val dueNs = startNs + (second + 1) * 1_000_000_000L
                    SystemClock.sleep(((dueNs - System.nanoTime()) / 1_000_000).coerceAtLeast(0))
                    val memory = Debug.MemoryInfo().also(Debug::getMemoryInfo)
                    val runtime = Runtime.getRuntime()
                    memories.put(JSONObject().put("elapsedMs", (System.nanoTime() - startNs) / 1e6)
                        .put("pssKb", memory.totalPss).put("javaBytes", runtime.totalMemory() - runtime.freeMemory())
                        .put("nativeBytes", Debug.getNativeHeapAllocatedSize()))
                }

                var stopRequestedAt = 0L
                var stopNs = 0L
                scenario.onActivity { activity ->
                    stopNs = System.nanoTime()
                    if (Build.VERSION.SDK_INT >= 29) Trace.endAsyncSection("ReplayBenchmark.workload", 0)
                    stopRequestedAt = SystemClock.elapsedRealtime()
                    val mainCpu = (Debug.threadCpuTimeNanos() - mainCpuStart) / 1e6
                    val processCpu = Process.getElapsedCpuTime() - processCpuStart
                    activity.finishWorkload()
                    check(!activity.lostFocusDuringWorkload && activity.host.hasWindowFocus()) { "Benchmark lost focus during recording" }
                    frames.detach(activity.window)
                    report.put("processCpuMs", processCpu).put("mainCpuMs", mainCpu)
                        .put("workloadMs", (stopNs - startNs) / 1e6).put("memory", memories)
                        .put("frameIntervalsMs", JSONArray(activity.frameIntervals))
                        .put("runtimeBefore", JSONObject(before)).put("runtimeAfter", JSONObject(Debug.getRuntimeStats()))
                    when (mode) {
                        "vsc3" -> checkNotNull(modern).stop()
                        "protobuf", "vsc2" -> SessionReplay.stop {
                            legacyResult = it
                            finalizedAt = SystemClock.elapsedRealtime()
                            result.countDown()
                        }
                    }
                }
                frames.report(startNs, stopNs, report)
                if (mode != "none") {
                    assertTrue("Recording did not publish", result.await(45, TimeUnit.SECONDS))
                    assertTrue("Recording ended before stop", finalizedAt >= stopRequestedAt)
                    report.put("finalizeMs", finalizedAt - stopRequestedAt)
                }

                if (mode == "vsc3") {
                    val published = checkNotNull(modernResult)
                    assertTrue(published.toString(), published is VisualRecordingResult.Published)
                    published as VisualRecordingResult.Published
                    assertEquals(VisualEndReason.Stopped, published.reason)
                    val path = published.file
                    VisualRecordingReader.openForRecovery(path).use { reader ->
                        assertEquals(VisualCompletion.Finished(VisualEndReason.Stopped), reader.completion)
                        assertTrue(reader.commitCount > 10)
                        report.put("bytes", path.length()).put("durationMs", reader.durationMs).put("frames", reader.commitCount)
                    }
                    check(path.renameTo(File(output, "recording.vsc3")))
                    scenario.onActivity {
                        val stats = checkNotNull(checkNotNull(modern).diagnostics())
                        report.put("queuePeak", stats.peakQueueItems).put("queueCapacity", 32)
                            .put("queuePeakBytes", stats.peakQueueBytes).put("queueCapacityBytes", 8 * 1024 * 1024)
                            .put("samples", stats.samples).put("maxSampleGapMs", stats.maxSampleGapMs)
                            .put("peakImagesInFlight", stats.peakImagesInFlight).put("dropped", 0)
                        // The same measurement APK can run against the archived recorder.
                        for ((key, getter) in listOf("peakImageCacheBytes" to "getPeakImageCacheBytes",
                            "reusedImageBindings" to "getReusedImageBindings")) {
                            stats.javaClass.methods.firstOrNull { it.name == getter }?.let {
                                report.put(key, it.invoke(stats))
                            }
                        }
                    }
                } else if (mode != "none") {
                    val stopped = checkNotNull(legacyResult)
                    assertTrue(stopped.toString(), stopped is ReplayStopResult.Success)
                    val file = (stopped as ReplayStopResult.Success).file
                    val perf = checkNotNull(file.performance)
                    assertEquals(RecordingStopReason.UserRequested, file.stopReason)
                    assertTrue(file.frameCount > 10)
                    if (mode == "vsc2") assertTrue(VisualStreamIntegrity.check(file.file, 64L * 1024 * 1024).isSuccess)
                    report.put("bytes", file.file.length()).put("frames", file.frameCount).put("durationMs", file.durationMs)
                        .put("queuePeak", perf.queuePeak).put("queueCapacity", perf.queueCapacity)
                        .put("dropped", file.droppedSampleCount).put("rejectedCritical", perf.rejectedCriticalCount)
                }
                File(output, "metrics.json").writeText(report.toString(2))
            }
        } finally {
            frames.close()
        }
    }
}

private class FrameSamples(private val aligned: Boolean) {
    private data class Sample(val vsyncNs: Long, val uiNs: Long, val dropped: Int, val detail: LongArray?)

    private val thread = HandlerThread("baseline-frame-metrics").apply { start() }
    private val handler = Handler(thread.looper)
    private val samples = ArrayList<Sample>()
    private val listener = Window.OnFrameMetricsAvailableListener { _, metrics, dropped ->
        val input = metrics.getMetric(FrameMetrics.INPUT_HANDLING_DURATION)
        val animation = metrics.getMetric(FrameMetrics.ANIMATION_DURATION)
        val layout = metrics.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION)
        val draw = metrics.getMetric(FrameMetrics.DRAW_DURATION)
        val intended = metrics.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP)
        val detail = if (aligned) longArrayOf(intended, metrics.getMetric(FrameMetrics.VSYNC_TIMESTAMP),
            input, animation, layout, draw) else null
        synchronized(samples) { samples += Sample(intended, input + animation + layout + draw, dropped, detail) }
    }

    fun attach(window: Window) = window.addOnFrameMetricsAvailableListener(listener, handler)
    fun detach(window: Window) = window.removeOnFrameMetricsAvailableListener(listener)

    fun report(startNs: Long, stopNs: Long, report: JSONObject) {
        val processed = CountDownLatch(1)
        handler.post { processed.countDown() }
        check(processed.await(2, TimeUnit.SECONDS))
        val captured = synchronized(samples) { samples.filter { it.vsyncNs in startNs until stopNs } }
        assertTrue("Too few Android frame metrics (${captured.size})", captured.size >= 60)
        report.put("uiFrameWorkMs", JSONArray(captured.map { it.uiNs / 1e6 }))
            .put("frameMetricDrops", captured.sumOf { it.dropped })
        if (aligned) {
            report.put("frameDetailsNs", JSONArray(captured.map { JSONArray(checkNotNull(it.detail).toList()) }))
                .put("frameDetailColumns", JSONArray(listOf("intended", "vsync", "input", "animation", "layout", "draw")))
        }
    }

    fun close() {
        thread.quitSafely()
    }
}
