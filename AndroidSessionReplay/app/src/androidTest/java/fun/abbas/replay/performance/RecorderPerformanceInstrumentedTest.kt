package `fun`.abbas.replay.performance

import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import `fun`.abbas.replay.recorder.api.RecorderError
import `fun`.abbas.replay.recorder.api.RecorderState
import `fun`.abbas.replay.recorder.api.ReplayFile
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.api.ReplayStartResult
import `fun`.abbas.replay.recorder.api.ReplayStopResult
import `fun`.abbas.replay.recorder.api.SessionReplay
import `fun`.abbas.replay.recorder.api.SessionReplayConfig
import `fun`.abbas.replay.recorder.startSessionReplayBlocking
import `fun`.abbas.replay.recorder.writer.ReplayWriterValidator
import `fun`.abbas.replay.recorder.writer.ReplayJson
import `fun`.abbas.replay.recorder.writer.model.ReplayDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class RecorderPerformanceInstrumentedTest {

    @Test
    fun short_medium_normal_recordsSummaryAndValidReplay() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val intent = Intent(context, PerformanceActivity::class.java).apply {
            putExtra(PerformanceActivity.EXTRA_PROFILE, "medium")
            putExtra(PerformanceActivity.EXTRA_SEED, 42L)
            putExtra(PerformanceActivity.EXTRA_CHURN_INTERVAL_MS, 500L)
            putExtra(PerformanceActivity.EXTRA_SAMPLE_INTERVAL_MS, 100L)
            putExtra(PerformanceActivity.EXTRA_FULL_SNAPSHOT_INTERVAL_MS, 1_000L)
            putExtra(PerformanceActivity.EXTRA_QUEUE_CAPACITY, 32)
            putExtra(PerformanceActivity.EXTRA_MAX_DURATION_MS, 60_000L)
            putExtra(PerformanceActivity.EXTRA_REPLAY_FILE_NAME, "short-medium.replay")
            putExtra(PerformanceActivity.EXTRA_REPLAY_SUBDIR, "perf-short")
        }

        ActivityScenario.launch<PerformanceActivity>(intent).use { scenario ->
            val replayRef = AtomicReference<ReplayFile>()
            val latch = CountDownLatch(1)
            val errorRef = AtomicReference<Throwable>()
            val outputRef = AtomicReference<ReplayOutput>()
            val pageConfigRef = AtomicReference<PerformancePageConfig>()
            val recorderConfigRef = AtomicReference<SessionReplayConfig>()
            val pageRef = AtomicReference<PerformancePageController>()
            val dirRef = AtomicReference<File>()

            scenario.onActivity { activity ->
                pageConfigRef.set(activity.pageConfigOrNull()!!)
                recorderConfigRef.set(activity.recorderConfigOrNull()!!)
                pageRef.set(activity.pageControllerOrNull()!!)
                val dir = File(activity.cacheDir, "perf-short").also { it.mkdirs() }
                dirRef.set(dir)
                outputRef.set(ReplayOutput(dir, "short-medium.replay"))
            }

            assertTrue(startSessionReplayBlocking(outputRef.get()) is ReplayStartResult.Success)

            scenario.onActivity { activity ->
                val page = pageRef.get()
                val pageConfig = pageConfigRef.get()
                val recorderConfig = recorderConfigRef.get()
                val dir = dirRef.get()
                page.startChurn()
                assertEquals(RecorderState.Recording, SessionReplay.state())

                activity.window.decorView.postDelayed({
                    page.stopChurn()
                    SessionReplay.stop { result ->
                        when (result) {
                            is ReplayStopResult.Success -> {
                                replayRef.set(result.file)
                                try {
                                    val summaryDir = File(dir, "summaries").also { it.mkdirs() }
                                    PerformanceSummaryWriter.write(
                                        outputDir = summaryDir,
                                        suite = "recorder-performance",
                                        scenario = "medium-normal-short",
                                        pageConfig = pageConfig,
                                        recorderConfig = recorderConfig.toRecorderConfig(),
                                        replay = result.file,
                                        status = "pass",
                                    )
                                } catch (error: Throwable) {
                                    errorRef.set(error)
                                }
                            }
                            is ReplayStopResult.Failure -> errorRef.set(result.error.cause ?: Exception(result.error.message))
                        }
                        latch.countDown()
                    }
                }, SHORT_DURATION_MS)
            }

            assertTrue("short performance run timed out", latch.await(SHORT_TIMEOUT_SEC, TimeUnit.SECONDS))
            assertTrue(errorRef.get()?.message ?: "ok", errorRef.get() == null)

            val replay = replayRef.get()
            assertNotNull(replay)
            assertTrue(replay!!.file.exists() && replay.file.length() > 0L)
            assertTrue(replay.frameCount >= 1)
            assertTrue(replay.eventCount >= 1)
            assertNotNull(replay.performance)
            assertTrue(replay.performance!!.capture.count > 0)
            assertTrue(replay.performance!!.preDraw.count > 0)
            assertTrue(replay.performance!!.queuePeak <= 32)
            assertTrue(
                "finalize should complete within 10s baseline",
                replay.performance!!.finalizeTimeMs <= 10_000L,
            )
            assertTrue(
                "normal load should not drop samples",
                replay.droppedSampleCount == 0L,
            )

            val document = ReplayJson.format.decodeFromString(
                ReplayDocument.serializer(),
                replay.file.readText(Charsets.UTF_8),
            )
            assertEquals(null, ReplayWriterValidator.validate(document))

            val summaryFile = File(replay.file.parentFile, "summaries/performance-summary.json")
            assertTrue(summaryFile.exists())
            val summaryText = summaryFile.readText(Charsets.UTF_8)
            assertTrue(summaryText.contains("\"suite\":\"recorder-performance\""))
            assertTrue(summaryText.contains("\"scenario\":\"medium-normal-short\""))
            assertTrue(!summaryText.contains(replay.file.absolutePath))
        }
    }

    @Test
    fun normal_medium_oneMinute_recordsSummaryAndValidReplay() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val intent = Intent(context, PerformanceActivity::class.java).apply {
            putExtra(PerformanceActivity.EXTRA_PROFILE, "medium")
            putExtra(PerformanceActivity.EXTRA_SEED, 42L)
            putExtra(PerformanceActivity.EXTRA_CHURN_INTERVAL_MS, 500L)
            putExtra(PerformanceActivity.EXTRA_SAMPLE_INTERVAL_MS, 100L)
            putExtra(PerformanceActivity.EXTRA_FULL_SNAPSHOT_INTERVAL_MS, 1_000L)
            putExtra(PerformanceActivity.EXTRA_QUEUE_CAPACITY, 32)
            putExtra(PerformanceActivity.EXTRA_MAX_DURATION_MS, 90_000L)
            putExtra(PerformanceActivity.EXTRA_REPLAY_FILE_NAME, "medium-normal-1m.replay")
            putExtra(PerformanceActivity.EXTRA_REPLAY_SUBDIR, "perf-normal")
        }

        ActivityScenario.launch<PerformanceActivity>(intent).use { scenario ->
            val replayRef = AtomicReference<ReplayFile>()
            val latch = CountDownLatch(1)
            val errorRef = AtomicReference<Throwable>()
            val outputRef = AtomicReference<ReplayOutput>()
            val pageConfigRef = AtomicReference<PerformancePageConfig>()
            val recorderConfigRef = AtomicReference<SessionReplayConfig>()
            val pageRef = AtomicReference<PerformancePageController>()
            val dirRef = AtomicReference<File>()

            scenario.onActivity { activity ->
                pageConfigRef.set(activity.pageConfigOrNull()!!)
                recorderConfigRef.set(activity.recorderConfigOrNull()!!)
                pageRef.set(activity.pageControllerOrNull()!!)
                val dir = File(activity.cacheDir, "perf-normal").also { it.mkdirs() }
                dirRef.set(dir)
                outputRef.set(ReplayOutput(dir, "medium-normal-1m.replay"))
            }

            assertTrue(startSessionReplayBlocking(outputRef.get()) is ReplayStartResult.Success)

            scenario.onActivity { activity ->
                val page = pageRef.get()
                val pageConfig = pageConfigRef.get()
                val recorderConfig = recorderConfigRef.get()
                val dir = dirRef.get()
                page.startChurn()
                assertEquals(RecorderState.Recording, SessionReplay.state())

                activity.window.decorView.postDelayed({
                    page.stopChurn()
                    SessionReplay.stop { result ->
                        when (result) {
                            is ReplayStopResult.Success -> {
                                replayRef.set(result.file)
                                try {
                                    PerformanceSummaryWriter.write(
                                        outputDir = File(dir, "summaries").also { it.mkdirs() },
                                        suite = "recorder-performance",
                                        scenario = "medium-normal-1m",
                                        pageConfig = pageConfig,
                                        recorderConfig = recorderConfig.toRecorderConfig(),
                                        replay = result.file,
                                        status = "pass",
                                    )
                                } catch (error: Throwable) {
                                    errorRef.set(error)
                                }
                            }
                            is ReplayStopResult.Failure -> errorRef.set(result.error.cause ?: Exception(result.error.message))
                        }
                        latch.countDown()
                    }
                }, NORMAL_DURATION_MS)
            }

            assertTrue("1-minute performance run timed out", latch.await(NORMAL_TIMEOUT_SEC, TimeUnit.SECONDS))
            assertTrue(errorRef.get()?.message ?: "ok", errorRef.get() == null)

            val replay = replayRef.get()
            assertNotNull(replay)
            assertTrue(replay!!.file.exists() && replay.file.length() > 0L)
            assertTrue(replay.durationMs >= NORMAL_DURATION_MS - 2_000L)
            assertTrue(replay.frameCount >= 1)
            assertTrue(replay.eventCount >= 1)
            assertNotNull(replay.performance)
            assertTrue(replay.performance!!.capture.count > 0)
            assertTrue(replay.performance!!.preDraw.count > 0)
            assertTrue(replay.performance!!.queuePeak <= 32)
            assertTrue(
                "finalize should complete within 10s baseline",
                replay.performance!!.finalizeTimeMs <= 10_000L,
            )
            assertTrue(
                "normal load should not drop samples",
                replay.droppedSampleCount == 0L,
            )
            assertEquals(0L, replay.performance!!.rejectedCriticalCount)
            assertTrue(
                "recording heap grew too much: ${replay.performance!!.javaHeapRecordingDeltaBytes}",
                replay.performance!!.javaHeapRecordingDeltaBytes < 20L * 1024L * 1024L,
            )

            val document = ReplayJson.format.decodeFromString(
                ReplayDocument.serializer(),
                replay.file.readText(Charsets.UTF_8),
            )
            assertEquals(null, ReplayWriterValidator.validate(document))

            val summaryFile = File(replay.file.parentFile, "summaries/performance-summary.json")
            assertTrue(summaryFile.exists())
            val summaryText = summaryFile.readText(Charsets.UTF_8)
            assertTrue(summaryText.contains("\"suite\":\"recorder-performance\""))
            assertTrue(summaryText.contains("\"scenario\":\"medium-normal-1m\""))
            assertTrue(!summaryText.contains(replay.file.absolutePath))
        }
    }

    @Test
    fun long_medium_fiveMinutes_recordsSummaryAndValidReplay() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val intent = Intent(context, PerformanceActivity::class.java).apply {
            putExtra(PerformanceActivity.EXTRA_PROFILE, "medium")
            putExtra(PerformanceActivity.EXTRA_SEED, 42L)
            putExtra(PerformanceActivity.EXTRA_CHURN_INTERVAL_MS, 500L)
            putExtra(PerformanceActivity.EXTRA_SAMPLE_INTERVAL_MS, 100L)
            putExtra(PerformanceActivity.EXTRA_FULL_SNAPSHOT_INTERVAL_MS, 1_000L)
            putExtra(PerformanceActivity.EXTRA_QUEUE_CAPACITY, 32)
            putExtra(PerformanceActivity.EXTRA_MAX_DURATION_MS, 360_000L)
            putExtra(PerformanceActivity.EXTRA_REPLAY_FILE_NAME, "medium-normal-5m.replay")
            putExtra(PerformanceActivity.EXTRA_REPLAY_SUBDIR, "perf-long")
        }

        ActivityScenario.launch<PerformanceActivity>(intent).use { scenario ->
            val replayRef = AtomicReference<ReplayFile>()
            val latch = CountDownLatch(1)
            val errorRef = AtomicReference<Throwable>()
            val outputRef = AtomicReference<ReplayOutput>()
            val pageConfigRef = AtomicReference<PerformancePageConfig>()
            val recorderConfigRef = AtomicReference<SessionReplayConfig>()
            val pageRef = AtomicReference<PerformancePageController>()
            val dirRef = AtomicReference<File>()

            scenario.onActivity { activity ->
                pageConfigRef.set(activity.pageConfigOrNull()!!)
                recorderConfigRef.set(activity.recorderConfigOrNull()!!)
                pageRef.set(activity.pageControllerOrNull()!!)
                val dir = File(activity.cacheDir, "perf-long").also { it.mkdirs() }
                dirRef.set(dir)
                outputRef.set(ReplayOutput(dir, "medium-normal-5m.replay"))
            }

            assertTrue(startSessionReplayBlocking(outputRef.get()) is ReplayStartResult.Success)

            scenario.onActivity { activity ->
                val page = pageRef.get()
                val pageConfig = pageConfigRef.get()
                val recorderConfig = recorderConfigRef.get()
                val dir = dirRef.get()
                page.startChurn()
                assertEquals(RecorderState.Recording, SessionReplay.state())

                activity.window.decorView.postDelayed({
                    page.stopChurn()
                    SessionReplay.stop { result ->
                        when (result) {
                            is ReplayStopResult.Success -> {
                                replayRef.set(result.file)
                                try {
                                    PerformanceSummaryWriter.write(
                                        outputDir = File(dir, "summaries").also { it.mkdirs() },
                                        suite = "recorder-performance",
                                        scenario = "medium-normal-5m",
                                        pageConfig = pageConfig,
                                        recorderConfig = recorderConfig.toRecorderConfig(),
                                        replay = result.file,
                                        status = "pass",
                                    )
                                } catch (error: Throwable) {
                                    errorRef.set(error)
                                }
                            }
                            is ReplayStopResult.Failure -> errorRef.set(result.error.cause ?: Exception(result.error.message))
                        }
                        latch.countDown()
                    }
                }, LONG_DURATION_MS)
            }

            assertTrue("5-minute performance run timed out", latch.await(LONG_TIMEOUT_SEC, TimeUnit.SECONDS))
            assertTrue(errorRef.get()?.message ?: "ok", errorRef.get() == null)

            val replay = replayRef.get()
            assertNotNull(replay)
            assertTrue(replay!!.file.exists() && replay.file.length() > 0L)
            assertTrue(replay.durationMs >= LONG_DURATION_MS - 5_000L)
            assertTrue(replay.frameCount >= 1)
            assertTrue(replay.eventCount >= 1)
            assertNotNull(replay.performance)
            assertTrue(replay.performance!!.capture.count > 0)
            assertTrue(replay.performance!!.preDraw.count > 0)
            assertTrue(replay.performance!!.queuePeak <= 32)
            assertTrue(
                "finalize should complete within long-run baseline",
                replay.performance!!.finalizeTimeMs <= LONG_FINALIZE_BUDGET_MS,
            )
            assertTrue(
                "normal load should not drop samples",
                replay.droppedSampleCount == 0L,
            )
            assertEquals(0L, replay.performance!!.rejectedCriticalCount)
            assertTrue(
                "recording heap grew too much: ${replay.performance!!.javaHeapRecordingDeltaBytes}",
                replay.performance!!.javaHeapRecordingDeltaBytes < 20L * 1024L * 1024L,
            )

            val document = ReplayJson.format.decodeFromString(
                ReplayDocument.serializer(),
                replay.file.readText(Charsets.UTF_8),
            )
            assertEquals(null, ReplayWriterValidator.validate(document))

            val summaryFile = File(replay.file.parentFile, "summaries/performance-summary.json")
            assertTrue(summaryFile.exists())
            val summaryText = summaryFile.readText(Charsets.UTF_8)
            assertTrue(summaryText.contains("\"suite\":\"recorder-performance\""))
            assertTrue(summaryText.contains("\"scenario\":\"medium-normal-5m\""))
            assertTrue(!summaryText.contains(replay.file.absolutePath))
        }
    }

    @Test
    fun highChurn_smallQueue_allowsDropsButKeepsQueueBounded() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val intent = Intent(context, PerformanceActivity::class.java).apply {
            putExtra(PerformanceActivity.EXTRA_PROFILE, "churn")
            putExtra(PerformanceActivity.EXTRA_SEED, 7L)
            putExtra(PerformanceActivity.EXTRA_CHURN_INTERVAL_MS, 50L)
            putExtra(PerformanceActivity.EXTRA_SAMPLE_INTERVAL_MS, 50L)
            putExtra(PerformanceActivity.EXTRA_FULL_SNAPSHOT_INTERVAL_MS, 200L)
            putExtra(PerformanceActivity.EXTRA_QUEUE_CAPACITY, 4)
            putExtra(PerformanceActivity.EXTRA_MAX_DURATION_MS, 60_000L)
            putExtra(PerformanceActivity.EXTRA_REPLAY_FILE_NAME, "backpressure.replay")
            putExtra(PerformanceActivity.EXTRA_REPLAY_SUBDIR, "perf-backpressure")
        }

        ActivityScenario.launch<PerformanceActivity>(intent).use { scenario ->
            val replayRef = AtomicReference<ReplayFile>()
            val latch = CountDownLatch(1)
            val errorRef = AtomicReference<Throwable>()
            val outputRef = AtomicReference<ReplayOutput>()
            val pageConfigRef = AtomicReference<PerformancePageConfig>()
            val recorderConfigRef = AtomicReference<SessionReplayConfig>()
            val pageRef = AtomicReference<PerformancePageController>()
            val dirRef = AtomicReference<File>()

            scenario.onActivity { activity ->
                pageConfigRef.set(activity.pageConfigOrNull()!!)
                recorderConfigRef.set(activity.recorderConfigOrNull()!!)
                pageRef.set(activity.pageControllerOrNull()!!)
                val dir = File(activity.cacheDir, "perf-backpressure").also { it.mkdirs() }
                dirRef.set(dir)
                outputRef.set(ReplayOutput(dir, "backpressure.replay"))
            }

            assertTrue(startSessionReplayBlocking(outputRef.get()) is ReplayStartResult.Success)

            scenario.onActivity { activity ->
                val page = pageRef.get()
                val pageConfig = pageConfigRef.get()
                val recorderConfig = recorderConfigRef.get()
                val dir = dirRef.get()
                page.startChurn()

                activity.window.decorView.postDelayed({
                    page.stopChurn()
                    val stateBeforeStop = SessionReplay.state()
                    SessionReplay.stop { result ->
                        when (result) {
                            is ReplayStopResult.Success -> {
                                replayRef.set(result.file)
                                try {
                                    PerformanceSummaryWriter.write(
                                        outputDir = File(dir, "summaries").also { it.mkdirs() },
                                        suite = "recorder-performance",
                                        scenario = "churn-high-backpressure",
                                        pageConfig = pageConfig,
                                        recorderConfig = recorderConfig.toRecorderConfig(),
                                        replay = result.file,
                                        status = "pass",
                                    )
                                } catch (error: Throwable) {
                                    errorRef.set(error)
                                }
                            }
                            is ReplayStopResult.Failure -> {
                                val cause = result.error.cause
                                if (cause is RecorderError.QueueOverflow ||
                                    stateBeforeStop == RecorderState.Stopped
                                ) {
                                    errorRef.set(null)
                                } else {
                                    errorRef.set(cause ?: Exception(result.error.message))
                                }
                            }
                        }
                        latch.countDown()
                    }
                    if (stateBeforeStop == RecorderState.Stopped) {
                        latch.countDown()
                    }
                }, BACKPRESSURE_DURATION_MS)
            }

            assertTrue(latch.await(BACKPRESSURE_TIMEOUT_SEC, TimeUnit.SECONDS))
            assertTrue(errorRef.get()?.message ?: "ok", errorRef.get() == null)

            val replay = replayRef.get()
            if (replay != null) {
                assertNotNull(replay.performance)
                assertTrue(replay.performance!!.queuePeak <= 4)
                // A fast writer may keep up even when the queue reaches capacity.
                // Dropping is permitted under pressure, not required on every device.
                assertTrue(replay.performance!!.finalizeTimeMs <= 10_000L)
            }
        }
    }

    companion object {
        private val SHORT_DURATION_MS: Long =
            System.getProperty("perf.short.ms", "5000").toLong()
        private val SHORT_TIMEOUT_SEC: Long =
            ((SHORT_DURATION_MS / 1000L) + 25L).coerceAtLeast(30L)
        private val NORMAL_DURATION_MS: Long =
            System.getProperty("perf.normal.ms", "60000").toLong()
        private val NORMAL_TIMEOUT_SEC: Long =
            ((NORMAL_DURATION_MS / 1000L) + 30L).coerceAtLeast(90L)
        private val LONG_DURATION_MS: Long =
            System.getProperty("perf.long.ms", "300000").toLong()
        private val LONG_TIMEOUT_SEC: Long =
            ((LONG_DURATION_MS / 1000L) + 60L).coerceAtLeast(360L)
        // Low-end devices may need >10s to finalize multi-MiB replays.
        private val LONG_FINALIZE_BUDGET_MS: Long =
            System.getProperty("perf.long.finalize.ms", "30000").toLong()
        private const val BACKPRESSURE_DURATION_MS = 3_000L
        private const val BACKPRESSURE_TIMEOUT_SEC = 20L
    }
}
