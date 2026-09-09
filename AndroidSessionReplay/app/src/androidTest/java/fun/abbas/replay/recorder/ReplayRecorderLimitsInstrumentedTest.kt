package `fun`.abbas.replay.recorder

import android.os.Looper
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import `fun`.abbas.replay.MainActivity
import `fun`.abbas.replay.recorder.api.RecorderError
import `fun`.abbas.replay.recorder.api.RecorderState
import `fun`.abbas.replay.recorder.api.RecordingStopReason
import `fun`.abbas.replay.recorder.api.ReplayFile
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.api.ReplayRecorderConfig
import `fun`.abbas.replay.recorder.api.ReplayRecorderListener
import `fun`.abbas.replay.recorder.internal.ReplayStorageProbe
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
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class ReplayRecorderLimitsInstrumentedTest {

    @Test
    fun shortDurationAutoStopsOnIdleActivity_andCallbackOffMainThread() {
        val autoReason = AtomicReference<RecordingStopReason?>()
        val autoResult = AtomicReference<Result<ReplayFile>>()
        val callbackThread = AtomicReference<Thread>()
        val latch = CountDownLatch(1)
        val recorderRef = AtomicReference<DefaultReplayRecorder>()
        val outputRef = AtomicReference<ReplayOutput>()

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val listener = ReplayRecorderListener { reason, result ->
                    autoReason.set(reason)
                    autoResult.set(result)
                    callbackThread.set(Thread.currentThread())
                    latch.countDown()
                }
                recorderRef.set(
                    DefaultReplayRecorder(
                        activity = activity,
                        config = ReplayRecorderConfig(
                            sampleIntervalMs = 100L,
                            fullSnapshotIntervalMs = 500L,
                            maxDurationMs = 800L,
                            maxFileBytes = 4L * 1024L * 1024L,
                            minFreeDiskBytes = 1L,
                            diskCheckIntervalMs = 10_000L,
                            queueCapacity = 16,
                        ),
                        listener = listener,
                    ),
                )
                val dir = File(activity.cacheDir, "limits-duration").also { cleanDir(it) }
                outputRef.set(ReplayOutput(dir, "duration-auto.replay"))
            }

            assertTrue(startRecorderBlocking(recorderRef.get(), outputRef.get()).isSuccess)
            assertTrue("timed out waiting for auto-stop", latch.await(15, TimeUnit.SECONDS))

            val secondOutputRef = AtomicReference<ReplayOutput>()
            scenario.onActivity {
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
                assertEquals(RecorderState.Stopped, recorderRef.get().state)
                secondOutputRef.set(ReplayOutput(outputRef.get().directory, "duration-second.replay"))
            }

            assertTrue(startRecorderBlocking(recorderRef.get(), secondOutputRef.get()).isSuccess)
            val stopLatch = CountDownLatch(1)
            scenario.onActivity {
                assertEquals(RecorderState.Recording, recorderRef.get().state)
                assertTrue(recorderRef.get().stop { stopLatch.countDown() }.isSuccess)
            }
            assertTrue(stopLatch.await(15, TimeUnit.SECONDS))
        }
    }

    @Test
    fun startRejectedWhenProbeReportsInsufficientSpace_leavesNoSessionArtifacts() {
        val recorderRef = AtomicReference<DefaultReplayRecorder>()
        val outputRef = AtomicReference<ReplayOutput>()

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val probe = ReplayStorageProbe { Result.success(1_024L) }
                recorderRef.set(
                    DefaultReplayRecorder(
                        activity = activity,
                        config = ReplayRecorderConfig(
                            maxFileBytes = 32L * 1024L * 1024L,
                            minFreeDiskBytes = 64L * 1024L * 1024L,
                        ),
                        storageProbe = probe,
                    ),
                )
                val dir = File(activity.cacheDir, "limits-start-disk").also { cleanDir(it) }
                outputRef.set(ReplayOutput(dir, "should-not-create.replay"))
            }

            val result = startRecorderBlocking(recorderRef.get(), outputRef.get())
            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull() is RecorderError.InsufficientStorage)
            scenario.onActivity {
                assertEquals(RecorderState.Idle, recorderRef.get().state)
                assertTrue(!outputRef.get().tempFile.exists())
                assertTrue(!outputRef.get().finalFile.exists())
            }
        }
    }

    @Test
    fun lowDiskProbeTriggersSingleAutoStop() {
        val usable = AtomicLong(512L * 1024L * 1024L)
        val count = AtomicInteger(0)
        val latch = CountDownLatch(1)
        val recorderRef = AtomicReference<DefaultReplayRecorder>()
        val outputRef = AtomicReference<ReplayOutput>()

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val probe = ReplayStorageProbe { Result.success(usable.get()) }
                val listener = ReplayRecorderListener { reason, result ->
                    count.incrementAndGet()
                    assertEquals(RecordingStopReason.LowDiskSpace, reason)
                    assertTrue(result.isSuccess)
                    latch.countDown()
                }
                recorderRef.set(
                    DefaultReplayRecorder(
                        activity = activity,
                        config = ReplayRecorderConfig(
                            sampleIntervalMs = 100L,
                            fullSnapshotIntervalMs = 500L,
                            maxDurationMs = 60_000L,
                            maxFileBytes = 4L * 1024L * 1024L,
                            minFreeDiskBytes = 64L * 1024L * 1024L,
                            diskCheckIntervalMs = 200L,
                        ),
                        listener = listener,
                        storageProbe = probe,
                    ),
                )
                val dir = File(activity.cacheDir, "limits-runtime-disk").also { cleanDir(it) }
                outputRef.set(ReplayOutput(dir, "low-disk.replay"))
            }

            assertTrue(startRecorderBlocking(recorderRef.get(), outputRef.get()).isSuccess)
            usable.set(2L * 1024L * 1024L)

            assertTrue("timed out waiting for low-disk auto-stop", latch.await(15, TimeUnit.SECONDS))
            Thread.sleep(500L)
            assertEquals(1, count.get())
            scenario.onActivity {
                assertEquals(RecorderState.Stopped, recorderRef.get().state)
            }
        }
    }

    @Test
    fun userStopAndDurationRace_onlyOneCompletion() {
        val completions = AtomicInteger(0)
        val latch = CountDownLatch(1)
        val userAccepted = AtomicReference<Boolean>()
        val recorderRef = AtomicReference<DefaultReplayRecorder>()
        val outputRef = AtomicReference<ReplayOutput>()

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val listener = ReplayRecorderListener { _, _ ->
                    completions.incrementAndGet()
                    latch.countDown()
                }
                recorderRef.set(
                    DefaultReplayRecorder(
                        activity = activity,
                        config = ReplayRecorderConfig(
                            sampleIntervalMs = 50L,
                            fullSnapshotIntervalMs = 200L,
                            maxDurationMs = 400L,
                            minFreeDiskBytes = 1L,
                            diskCheckIntervalMs = 10_000L,
                        ),
                        listener = listener,
                    ),
                )
                val dir = File(activity.cacheDir, "limits-race").also { cleanDir(it) }
                outputRef.set(ReplayOutput(dir, "race.replay"))
            }

            assertTrue(startRecorderBlocking(recorderRef.get(), outputRef.get()).isSuccess)
            scenario.onActivity {
                userAccepted.set(
                    recorderRef.get().stop {
                        completions.incrementAndGet()
                        latch.countDown()
                    }.isSuccess,
                )
            }

            assertTrue(latch.await(15, TimeUnit.SECONDS))
            Thread.sleep(300L)
            assertEquals(1, completions.get())
            assertTrue(userAccepted.get() != null)
        }
    }

    @Test
    fun tightQueueImmediateStop_stillWritesRecordingStopped() {
        val resultRef = AtomicReference<Result<ReplayFile>>()
        val latch = CountDownLatch(1)
        val recorderRef = AtomicReference<DefaultReplayRecorder>()
        val outputRef = AtomicReference<ReplayOutput>()

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                recorderRef.set(
                    DefaultReplayRecorder(
                        activity = activity,
                        config = ReplayRecorderConfig(
                            sampleIntervalMs = 50L,
                            fullSnapshotIntervalMs = 100L,
                            queueCapacity = 4,
                            minFreeDiskBytes = 1L,
                            diskCheckIntervalMs = 30_000L,
                            maxDurationMs = 60_000L,
                        ),
                    ),
                )
                val dir = File(activity.cacheDir, "limits-queue-tight").also { cleanDir(it) }
                outputRef.set(ReplayOutput(dir, "queue-tight-stop.replay"))
            }

            val started = startRecorderBlocking(recorderRef.get(), outputRef.get())
            assertTrue("start failed: ${started.exceptionOrNull()?.message}", started.isSuccess)

            scenario.onActivity { activity ->
                repeat(8) {
                    activity.window.decorView.invalidate()
                }
                assertTrue(
                    recorderRef.get().stop { result ->
                        resultRef.set(result)
                        latch.countDown()
                    }.isSuccess,
                )
            }

            assertTrue(latch.await(15, TimeUnit.SECONDS))
            val outcome = resultRef.get()!!
            assertTrue("stop failed: ${outcome.exceptionOrNull()?.message}", outcome.isSuccess)
            val file = outcome.getOrThrow()
            assertTrue(file.frameCount >= 1)
            assertTrue(file.file.exists())
            val json = file.file.readText(Charsets.UTF_8)
            assertTrue(json.contains("recordingStopped"))
            assertTrue(json.contains("userRequested"))
            assertTrue(
                ReplayFileIntegrityChecker(32L * 1024L * 1024L).check(file.file).isSuccess,
            )
        }
    }

    @Test
    fun fileSizeLimit_firstSnapshotTooLarge_failsWithoutPublishing() {
        val autoReason = AtomicReference<RecordingStopReason?>()
        val autoResult = AtomicReference<Result<ReplayFile>>()
        val latch = CountDownLatch(1)
        val maxFileBytes = 500L
        val recorderRef = AtomicReference<DefaultReplayRecorder>()
        val outputRef = AtomicReference<ReplayOutput>()

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val listener = ReplayRecorderListener { reason, result ->
                    autoReason.set(reason)
                    autoResult.set(result)
                    latch.countDown()
                }
                recorderRef.set(
                    DefaultReplayRecorder(
                        activity = activity,
                        config = ReplayRecorderConfig(
                            sampleIntervalMs = 50L,
                            fullSnapshotIntervalMs = 80L,
                            maxDurationMs = 60_000L,
                            maxFileBytes = maxFileBytes,
                            finalizationHeadroomBytes = 64L,
                            minFreeDiskBytes = 1L,
                            diskCheckIntervalMs = 60_000L,
                            queueCapacity = 32,
                        ),
                        listener = listener,
                    ),
                )
                val dir = File(activity.cacheDir, "limits-filesize-hard").also { cleanDir(it) }
                outputRef.set(ReplayOutput(dir, "size-hard.replay"))
            }

            val started = startRecorderBlocking(recorderRef.get(), outputRef.get())
            assertTrue("start failed: ${started.exceptionOrNull()?.message}", started.isSuccess)
            scenario.onActivity { activity ->
                activity.window.decorView.invalidate()
            }

            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            assertTrue("timed out waiting for file-size auto-stop", latch.await(20, TimeUnit.SECONDS))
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
    }

    @Test
    fun fileSizeLimit_secondSnapshotExceeds_finalizesSuccessfully() {
        val baselineLatch = CountDownLatch(1)
        val baselineFile = AtomicReference<ReplayFile>()
        val dirRef = AtomicReference<File>()
        val baselineRecorderRef = AtomicReference<DefaultReplayRecorder>()
        val baselineOutputRef = AtomicReference<ReplayOutput>()

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val dir = File(activity.cacheDir, "limits-filesize-success").also { cleanDir(it) }
                dirRef.set(dir)
                baselineRecorderRef.set(
                    DefaultReplayRecorder(
                        activity = activity,
                        config = ReplayRecorderConfig(
                            sampleIntervalMs = 50L,
                            fullSnapshotIntervalMs = 200L,
                            maxDurationMs = 60_000L,
                            maxFileBytes = 8L * 1024L * 1024L,
                            minFreeDiskBytes = 1L,
                            diskCheckIntervalMs = 60_000L,
                            queueCapacity = 32,
                        ),
                    ),
                )
                baselineOutputRef.set(ReplayOutput(dir, "baseline.replay"))
            }

            assertTrue(
                startRecorderBlocking(baselineRecorderRef.get(), baselineOutputRef.get()).isSuccess,
            )
            scenario.onActivity { activity ->
                activity.window.decorView.invalidate()
                activity.window.decorView.postDelayed({
                    baselineRecorderRef.get().stop { result ->
                        baselineFile.set(result.getOrThrow())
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
            val sizedRecorderRef = AtomicReference<DefaultReplayRecorder>()
            val sizedOutputRef = AtomicReference<ReplayOutput>()

            scenario.onActivity { activity ->
                val listener = ReplayRecorderListener { reason, result ->
                    autoReason.set(reason)
                    autoResult.set(result)
                    autoLatch.countDown()
                }
                sizedRecorderRef.set(
                    DefaultReplayRecorder(
                        activity = activity,
                        config = ReplayRecorderConfig(
                            sampleIntervalMs = 40L,
                            fullSnapshotIntervalMs = 80L,
                            maxDurationMs = 60_000L,
                            maxFileBytes = maxFileBytes,
                            finalizationHeadroomBytes = headroom,
                            minFreeDiskBytes = 1L,
                            diskCheckIntervalMs = 60_000L,
                            queueCapacity = 32,
                        ),
                        listener = listener,
                    ),
                )
                sizedOutputRef.set(ReplayOutput(dirRef.get(), "size-success.replay"))
            }

            assertTrue(
                startRecorderBlocking(sizedRecorderRef.get(), sizedOutputRef.get()).isSuccess,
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
    }

    private fun cleanDir(dir: File) {
        dir.mkdirs()
        dir.listFiles()?.forEach { it.deleteRecursively() }
    }
}
