package `fun`.abbas.replay.recorder

import android.os.Looper
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import `fun`.abbas.replay.recorder.api.RecorderError
import `fun`.abbas.replay.recorder.api.RecorderState
import `fun`.abbas.replay.recorder.api.RecordingStopReason
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.api.ReplayRecorderConfig
import `fun`.abbas.replay.recorder.api.ReplayRecorderListener
import `fun`.abbas.replay.recorder.crypto.EncryptedReplayOutput
import `fun`.abbas.replay.recorder.crypto.ReplayPortableKey
import `fun`.abbas.replay.recorder.internal.ReplayStorageProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Whitebox coverage that still needs [DefaultReplayRecorder] (sync start, storageProbe).
 * Public facade behavior lives in `:app` androidTest via [SessionReplay].
 */
@RunWith(AndroidJUnit4::class)
class DefaultReplayRecorderWhiteboxInstrumentedTest {

    @Test
    fun syncStartOnMainThread_isRejected() {
        ActivityScenario.launch(CoreTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                assertEquals(Looper.getMainLooper(), Looper.myLooper())
                val recorder = DefaultReplayRecorder(
                    activity = activity,
                    config = ReplayRecorderConfig(minFreeDiskBytes = 1L),
                )
                val dir = File(activity.cacheDir, "core-release-main-start").also { cleanDir(it) }
                val result = recorder.start(ReplayOutput(dir, "main.replay"))
                assertTrue(result.exceptionOrNull() is RecorderError.MainThreadForbidden)
                assertEquals(RecorderState.Idle, recorder.state)
                recorder.release()
            }
        }
    }

    @Test
    fun startEncrypted_rejectsMainThread() {
        ActivityScenario.launch(CoreTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val pak = ReplayPortableKey.generate()
                val recorder = DefaultReplayRecorder(activity)
                val output = EncryptedReplayOutput(
                    directory = File(activity.cacheDir, "core-enc-main").also { cleanDir(it) },
                    portableKeyProvider = { pak.copyForUse() },
                )
                assertEquals(Looper.getMainLooper(), Looper.myLooper())
                assertTrue(recorder.startEncrypted(output).isFailure)
                pak.destroy()
                recorder.release()
            }
        }
    }

    @Test
    fun releaseWhilePreparing_returnsToIdleAndRejectsLateStart() {
        val gate = CountDownLatch(1)
        val prepareEntered = CountDownLatch(1)
        val startResult = AtomicReference<Result<Unit>>()
        val startDone = CountDownLatch(1)
        val recorderRef = AtomicReference<DefaultReplayRecorder>()

        ActivityScenario.launch(CoreTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val probe = ReplayStorageProbe {
                    prepareEntered.countDown()
                    check(gate.await(10, TimeUnit.SECONDS))
                    Result.success(Long.MAX_VALUE)
                }
                val recorder = DefaultReplayRecorder(
                    activity = activity,
                    config = ReplayRecorderConfig(minFreeDiskBytes = 1L),
                    storageProbe = probe,
                )
                recorderRef.set(recorder)
                val dir = File(activity.cacheDir, "core-release-preparing").also { cleanDir(it) }
                recorder.start(ReplayOutput(dir, "prep.replay")) { result ->
                    startResult.set(result)
                    startDone.countDown()
                }
            }

            assertTrue("prepare never started", prepareEntered.await(5, TimeUnit.SECONDS))
            scenario.onActivity {
                assertEquals(RecorderState.Preparing, recorderRef.get().state)
                recorderRef.get().release()
                assertTrue(
                    recorderRef.get().state == RecorderState.Idle ||
                        recorderRef.get().state == RecorderState.Stopped,
                )
            }
            gate.countDown()
            assertTrue(startDone.await(10, TimeUnit.SECONDS))
            assertTrue(startResult.get()!!.isFailure)
            assertTrue(
                recorderRef.get().state == RecorderState.Idle ||
                    recorderRef.get().state == RecorderState.Stopped,
            )
            assertTrue(recorderRef.get().state != RecorderState.Recording)
        }
    }

    @Test
    fun startRejectedWhenProbeReportsInsufficientSpace_leavesNoSessionArtifacts() {
        val recorderRef = AtomicReference<DefaultReplayRecorder>()
        val outputRef = AtomicReference<ReplayOutput>()

        ActivityScenario.launch(CoreTestActivity::class.java).use { scenario ->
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
                val dir = File(activity.cacheDir, "core-limits-start-disk").also { cleanDir(it) }
                outputRef.set(ReplayOutput(dir, "should-not-create.replay"))
            }

            val result = startRecorderBlocking(recorderRef.get(), outputRef.get())
            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull() is RecorderError.InsufficientStorage)
            scenario.onActivity {
                assertEquals(RecorderState.Idle, recorderRef.get().state)
                assertTrue(!outputRef.get().tempFile.exists())
                assertTrue(!outputRef.get().finalFile.exists())
                recorderRef.get().release()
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

        ActivityScenario.launch(CoreTestActivity::class.java).use { scenario ->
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
                val dir = File(activity.cacheDir, "core-limits-runtime-disk").also { cleanDir(it) }
                outputRef.set(ReplayOutput(dir, "low-disk.replay"))
            }

            assertTrue(startRecorderBlocking(recorderRef.get(), outputRef.get()).isSuccess)
            usable.set(2L * 1024L * 1024L)

            assertTrue("timed out waiting for low-disk auto-stop", latch.await(15, TimeUnit.SECONDS))
            Thread.sleep(500L)
            assertEquals(1, count.get())
            scenario.onActivity {
                assertEquals(RecorderState.Stopped, recorderRef.get().state)
                recorderRef.get().release()
            }
        }
    }

    private fun startRecorderBlocking(
        recorder: DefaultReplayRecorder,
        output: ReplayOutput,
    ): Result<Unit> {
        check(Looper.myLooper() != Looper.getMainLooper())
        return recorder.start(output)
    }

    private fun cleanDir(dir: File) {
        dir.mkdirs()
        dir.listFiles()?.forEach { it.deleteRecursively() }
    }
}
