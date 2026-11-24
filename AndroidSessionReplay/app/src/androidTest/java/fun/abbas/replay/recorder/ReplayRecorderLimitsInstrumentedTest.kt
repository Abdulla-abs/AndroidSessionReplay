package `fun`.abbas.replay.recorder

import android.os.Looper
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import `fun`.abbas.replay.LegacyMainActivity as MainActivity
import `fun`.abbas.replay.recorder.api.RecorderError
import `fun`.abbas.replay.recorder.api.RecorderState
import `fun`.abbas.replay.recorder.api.RecordingStopReason
import `fun`.abbas.replay.recorder.api.ReplayFile
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.api.ReplayRecorderListener
import `fun`.abbas.replay.recorder.api.ReplayStartResult
import `fun`.abbas.replay.recorder.api.ReplayStopResult
import `fun`.abbas.replay.recorder.api.SessionReplay
import `fun`.abbas.replay.recorder.api.SessionReplayConfig
import `fun`.abbas.replay.recorder.writer.ReplayFileIntegrityChecker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class ReplayRecorderLimitsInstrumentedTest {

    @Test
    fun shortDurationAutoStopsOnIdleActivity_andCallbackOffMainThread() {
        val autoReason = AtomicReference<RecordingStopReason?>()
        val autoResult = AtomicReference<Result<ReplayFile>>()
        val callbackThread = AtomicReference<Thread>()
        val latch = CountDownLatch(1)
        val outputRef = AtomicReference<ReplayOutput>()
        val secondOutputRef = AtomicReference<ReplayOutput>()

        SessionReplayTestSupport.install(
            SessionReplayConfig(
                sampleIntervalMs = 100L,
                fullSnapshotIntervalMs = 500L,
                maxDurationMs = 800L,
                maxFileBytes = 4L * 1024L * 1024L,
                minFreeDiskBytes = 1L,
                diskCheckIntervalMs = 10_000L,
                queueCapacity = 16,
            ),
        )
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    SessionReplay.setAutoStopListener(
                        ReplayRecorderListener { reason, result ->
                            autoReason.set(reason)
                            autoResult.set(result)
                            callbackThread.set(Thread.currentThread())
                            latch.countDown()
                        },
                    )
                    val dir = File(activity.cacheDir, "limits-duration").also {
                        SessionReplayTestSupport.cleanDir(it)
                    }
                    outputRef.set(ReplayOutput(dir, "duration-auto.replay"))
                    secondOutputRef.set(ReplayOutput(dir, "duration-second.replay"))
                }

                assertTrue(startSessionReplayBlocking(outputRef.get()) is ReplayStartResult.Success)
                assertTrue("timed out waiting for auto-stop", latch.await(15, TimeUnit.SECONDS))

                assertEquals(RecordingStopReason.DurationLimit, autoReason.get())
                assertNotEquals(Looper.getMainLooper().thread, callbackThread.get())
                val file = autoResult.get()!!.getOrThrow()
                assertEquals(RecordingStopReason.DurationLimit, file.stopReason)
                assertTrue(file.durationMs <= 800L)
                assertTrue(file.file.exists())
                assertTrue(file.file.length() <= 4L * 1024L * 1024L)
                assertTrue(
                    ReplayFileIntegrityChecker(4L * 1024L * 1024L).check(file.file).isSuccess,
                )
                assertEquals(RecorderState.Stopped, SessionReplay.state())

                assertTrue(
                    startSessionReplayBlocking(secondOutputRef.get()) is ReplayStartResult.Success,
                )
                assertEquals(RecorderState.Recording, SessionReplay.state())
                val stop = SessionReplayTestSupport.stopBlocking()
                assertTrue(stop is ReplayStopResult.Success)
            }
        } finally {
            SessionReplayTestSupport.restoreDemo()
        }
    }

    @Test
    fun userStopAndDurationRace_onlyOneCompletion() {
        val completions = AtomicInteger(0)
        val latch = CountDownLatch(1)
        val outputRef = AtomicReference<ReplayOutput>()

        SessionReplayTestSupport.install(
            SessionReplayConfig(
                sampleIntervalMs = 50L,
                fullSnapshotIntervalMs = 200L,
                maxDurationMs = 400L,
                minFreeDiskBytes = 1L,
                diskCheckIntervalMs = 10_000L,
            ),
        )
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    SessionReplay.setAutoStopListener(
                        ReplayRecorderListener { _, _ ->
                            completions.incrementAndGet()
                            latch.countDown()
                        },
                    )
                    val dir = File(activity.cacheDir, "limits-race").also {
                        SessionReplayTestSupport.cleanDir(it)
                    }
                    outputRef.set(ReplayOutput(dir, "race.replay"))
                }

                assertTrue(startSessionReplayBlocking(outputRef.get()) is ReplayStartResult.Success)
                scenario.onActivity {
                    SessionReplay.stop {
                        completions.incrementAndGet()
                        latch.countDown()
                    }
                }

                assertTrue(latch.await(15, TimeUnit.SECONDS))
                Thread.sleep(300L)
                assertEquals(1, completions.get())
            }
        } finally {
            SessionReplayTestSupport.restoreDemo()
        }
    }

    @Test
    fun tightQueueImmediateStop_stillWritesRecordingStopped() {
        val resultRef = AtomicReference<ReplayStopResult>()
        val latch = CountDownLatch(1)
        val outputRef = AtomicReference<ReplayOutput>()

        SessionReplayTestSupport.install(
            SessionReplayConfig(
                sampleIntervalMs = 50L,
                fullSnapshotIntervalMs = 100L,
                queueCapacity = 4,
                minFreeDiskBytes = 1L,
                diskCheckIntervalMs = 30_000L,
                maxDurationMs = 60_000L,
            ),
        )
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val dir = File(activity.cacheDir, "limits-queue-tight").also {
                        SessionReplayTestSupport.cleanDir(it)
                    }
                    outputRef.set(ReplayOutput(dir, "queue-tight-stop.replay"))
                }

                assertTrue(
                    "start failed",
                    startSessionReplayBlocking(outputRef.get()) is ReplayStartResult.Success,
                )

                scenario.onActivity { activity ->
                    repeat(8) {
                        activity.window.decorView.invalidate()
                    }
                    SessionReplay.stop { result ->
                        resultRef.set(result)
                        latch.countDown()
                    }
                }

                assertTrue(latch.await(15, TimeUnit.SECONDS))
                val outcome = resultRef.get()!!
                assertTrue(outcome is ReplayStopResult.Success)
                val file = (outcome as ReplayStopResult.Success).file
                assertTrue(file.frameCount >= 1)
                assertTrue(file.file.exists())
                val json = file.file.readText(Charsets.UTF_8)
                assertTrue(json.contains("recordingStopped"))
                assertTrue(json.contains("userRequested"))
                assertTrue(
                    ReplayFileIntegrityChecker(32L * 1024L * 1024L).check(file.file).isSuccess,
                )
            }
        } finally {
            SessionReplayTestSupport.restoreDemo()
        }
    }

    @Test
    fun fileSizeLimit_firstSnapshotTooLarge_failsWithoutPublishing() {
        val autoReason = AtomicReference<RecordingStopReason?>()
        val autoResult = AtomicReference<Result<ReplayFile>>()
        val latch = CountDownLatch(1)
        val maxFileBytes = 500L
        val outputRef = AtomicReference<ReplayOutput>()

        SessionReplayTestSupport.install(
            SessionReplayConfig(
                sampleIntervalMs = 50L,
                fullSnapshotIntervalMs = 80L,
                maxDurationMs = 60_000L,
                maxFileBytes = maxFileBytes,
                finalizationHeadroomBytes = 64L,
                minFreeDiskBytes = 1L,
                diskCheckIntervalMs = 60_000L,
                queueCapacity = 32,
            ),
        )
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    SessionReplay.setAutoStopListener(
                        ReplayRecorderListener { reason, result ->
                            autoReason.set(reason)
                            autoResult.set(result)
                            latch.countDown()
                        },
                    )
                    val dir = File(activity.cacheDir, "limits-filesize-hard").also {
                        SessionReplayTestSupport.cleanDir(it)
                    }
                    outputRef.set(ReplayOutput(dir, "size-hard.replay"))
                }

                assertTrue(
                    "start failed",
                    startSessionReplayBlocking(outputRef.get()) is ReplayStartResult.Success,
                )
                scenario.onActivity { activity ->
                    activity.window.decorView.invalidate()
                }

                androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
                    .waitForIdleSync()
                assertTrue(
                    "timed out waiting for file-size auto-stop",
                    latch.await(20, TimeUnit.SECONDS),
                )
                assertEquals(RecordingStopReason.FileSizeLimit, autoReason.get())
                val result = autoResult.get()!!
                assertTrue(result.isFailure)
                assertTrue(
                    "expected FileSizeLimitReached, got ${result.exceptionOrNull()}",
                    result.exceptionOrNull() is RecorderError.FileSizeLimitReached,
                )
                scenario.onActivity { activity ->
                    val dir = File(activity.cacheDir, "limits-filesize-hard")
                    val finals = dir.listFiles()
                        ?.filter { it.name.endsWith(".replay") && !it.name.endsWith(".replay.tmp") }
                        .orEmpty()
                    assertTrue(
                        "must not publish playable empty-frames replay",
                        finals.none { it.isFile && it.length() > 0L },
                    )
                }
            }
        } finally {
            SessionReplayTestSupport.restoreDemo()
        }
    }

    @Test
    fun fileSizeLimit_secondSnapshotExceeds_finalizesSuccessfully() {
        val baselineLatch = CountDownLatch(1)
        val baselineFile = AtomicReference<ReplayFile>()
        val dirRef = AtomicReference<File>()
        val baselineOutputRef = AtomicReference<ReplayOutput>()

        SessionReplayTestSupport.install(
            SessionReplayConfig(
                sampleIntervalMs = 50L,
                fullSnapshotIntervalMs = 200L,
                maxDurationMs = 60_000L,
                maxFileBytes = 8L * 1024L * 1024L,
                minFreeDiskBytes = 1L,
                diskCheckIntervalMs = 60_000L,
                queueCapacity = 32,
            ),
        )
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val dir = File(activity.cacheDir, "limits-filesize-success").also {
                        SessionReplayTestSupport.cleanDir(it)
                    }
                    dirRef.set(dir)
                    baselineOutputRef.set(ReplayOutput(dir, "baseline.replay"))
                }

                assertTrue(
                    startSessionReplayBlocking(baselineOutputRef.get()) is ReplayStartResult.Success,
                )
                scenario.onActivity { activity ->
                    activity.window.decorView.invalidate()
                    activity.window.decorView.postDelayed({
                        SessionReplay.stop { result ->
                            if (result is ReplayStopResult.Success) {
                                baselineFile.set(result.file)
                            }
                            baselineLatch.countDown()
                        }
                    }, 400L)
                }

                assertTrue(baselineLatch.await(20, TimeUnit.SECONDS))
                val baseline = baselineFile.get()
                assertTrue(baseline.frameCount >= 1)
                val baselineBytes = baseline.file.length()
                assertTrue(baselineBytes > 0L)
                val maxFileBytes = baselineBytes + (baselineBytes / 2).coerceAtLeast(4_096L)
                val headroom = 1_024L
                require(headroom < maxFileBytes)

                val autoReason = AtomicReference<RecordingStopReason?>()
                val autoResult = AtomicReference<Result<ReplayFile>>()
                val autoLatch = CountDownLatch(1)
                val sizedOutputRef = AtomicReference<ReplayOutput>()

                SessionReplayTestSupport.install(
                    SessionReplayConfig(
                        sampleIntervalMs = 40L,
                        fullSnapshotIntervalMs = 80L,
                        maxDurationMs = 60_000L,
                        maxFileBytes = maxFileBytes,
                        finalizationHeadroomBytes = headroom,
                        minFreeDiskBytes = 1L,
                        diskCheckIntervalMs = 60_000L,
                        queueCapacity = 32,
                    ),
                )
                // Re-launch so lifecycle attaches after re-init.
                scenario.recreate()
                scenario.onActivity { activity ->
                    SessionReplay.setAutoStopListener(
                        ReplayRecorderListener { reason, result ->
                            autoReason.set(reason)
                            autoResult.set(result)
                            autoLatch.countDown()
                        },
                    )
                    sizedOutputRef.set(ReplayOutput(dirRef.get(), "size-success.replay"))
                }

                assertTrue(
                    startSessionReplayBlocking(sizedOutputRef.get()) is ReplayStartResult.Success,
                )
                scenario.onActivity { activity ->
                    val bump = object : Runnable {
                        var n = 0
                        override fun run() {
                            if (autoLatch.count == 0L) return
                            n += 1
                            activity.findViewById<android.widget.TextView>(
                                `fun`.abbas.replay.R.id.dynamicText,
                            )?.text = "Dynamic text: $n"
                            activity.window.decorView.invalidate()
                            activity.window.decorView.postDelayed(this, 60L)
                        }
                    }
                    activity.window.decorView.post(bump)
                }

                assertTrue(
                    "timed out waiting for file-size success auto-stop",
                    autoLatch.await(30, TimeUnit.SECONDS),
                )
                assertEquals(RecordingStopReason.FileSizeLimit, autoReason.get())
                val file = autoResult.get()!!.getOrThrow()
                assertEquals(RecordingStopReason.FileSizeLimit, file.stopReason)
                assertTrue("expected at least one Full Snapshot", file.frameCount >= 1)
                assertTrue(file.file.length() <= maxFileBytes)
                assertTrue(file.file.readText(Charsets.UTF_8).contains("fileSizeLimit"))
                assertTrue(ReplayFileIntegrityChecker(maxFileBytes).check(file.file).isSuccess)
            }
        } finally {
            SessionReplayTestSupport.restoreDemo()
        }
    }
}
