package `fun`.abbas.replay.recorder

import android.os.Looper
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import `fun`.abbas.replay.MainActivity
import `fun`.abbas.replay.recorder.api.RecorderError
import `fun`.abbas.replay.recorder.api.RecorderState
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.api.ReplayRecorderConfig
import `fun`.abbas.replay.recorder.internal.ReplayStorageProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class ReplayRecorderReleaseInstrumentedTest {

    @Test
    fun syncStartOnMainThread_isRejected() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                assertEquals(Looper.getMainLooper(), Looper.myLooper())
                val recorder = DefaultReplayRecorder(
                    activity = activity,
                    config = ReplayRecorderConfig(minFreeDiskBytes = 1L),
                )
                val dir = File(activity.cacheDir, "release-main-start").also { cleanDir(it) }
                val result = recorder.start(ReplayOutput(dir, "main.replay"))
                assertTrue(result.exceptionOrNull() is RecorderError.MainThreadForbidden)
                assertEquals(RecorderState.Idle, recorder.state)
                recorder.release()
            }
        }
    }

    @Test
    fun releaseWhileRecording_stopsSessionAndWriterExits() {
        val stoppedLatch = CountDownLatch(1)
        val recorderRef = AtomicReference<DefaultReplayRecorder>()
        val outputRef = AtomicReference<ReplayOutput>()

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val recorder = DefaultReplayRecorder(
                    activity = activity,
                    config = ReplayRecorderConfig(
                        sampleIntervalMs = 50L,
                        fullSnapshotIntervalMs = 200L,
                        minFreeDiskBytes = 1L,
                        diskCheckIntervalMs = 30_000L,
                        maxDurationMs = 60_000L,
                    ),
                )
                recorderRef.set(recorder)
                val dir = File(activity.cacheDir, "release-recording").also { cleanDir(it) }
                outputRef.set(ReplayOutput(dir, "rec.replay"))
            }

            assertTrue(startRecorderBlocking(recorderRef.get(), outputRef.get()).isSuccess)

            scenario.onActivity {
                assertEquals(RecorderState.Recording, recorderRef.get().state)
                recorderRef.get().release()
            }

            val deadline = System.currentTimeMillis() + 15_000L
            while (System.currentTimeMillis() < deadline) {
                val state = recorderRef.get().state
                if (state == RecorderState.Stopped || state == RecorderState.Idle) {
                    stoppedLatch.countDown()
                    break
                }
                Thread.sleep(50L)
            }
            assertTrue("expected Stopped after release", stoppedLatch.await(1, TimeUnit.SECONDS))
            assertEquals(RecorderState.Stopped, recorderRef.get().state)
        }
    }

    @Test
    fun releaseWhilePreparing_returnsToIdleAndRejectsLateStart() {
        val gate = CountDownLatch(1)
        val prepareEntered = CountDownLatch(1)
        val startResult = AtomicReference<Result<Unit>>()
        val startDone = CountDownLatch(1)
        val recorderRef = AtomicReference<DefaultReplayRecorder>()

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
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
                val dir = File(activity.cacheDir, "release-preparing").also { cleanDir(it) }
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
    fun releaseWhileFinalizing_leavesWriterCleanupToReachStopped() {
        val finalizeLatch = CountDownLatch(1)
        val recorderRef = AtomicReference<DefaultReplayRecorder>()
        val outputRef = AtomicReference<ReplayOutput>()

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val recorder = DefaultReplayRecorder(
                    activity = activity,
                    config = ReplayRecorderConfig(
                        sampleIntervalMs = 50L,
                        fullSnapshotIntervalMs = 200L,
                        minFreeDiskBytes = 1L,
                        diskCheckIntervalMs = 30_000L,
                    ),
                )
                recorderRef.set(recorder)
                val dir = File(activity.cacheDir, "release-finalizing").also { cleanDir(it) }
                outputRef.set(ReplayOutput(dir, "fin.replay"))
            }

            assertTrue(startRecorderBlocking(recorderRef.get(), outputRef.get()).isSuccess)

            scenario.onActivity {
                val accepted = recorderRef.get().stop {
                    finalizeLatch.countDown()
                }
                assertTrue(accepted.isSuccess)
                assertEquals(RecorderState.Finalizing, recorderRef.get().state)
                recorderRef.get().release()
            }

            assertTrue(finalizeLatch.await(15, TimeUnit.SECONDS))
            val deadline = System.currentTimeMillis() + 5_000L
            while (System.currentTimeMillis() < deadline &&
                recorderRef.get().state == RecorderState.Finalizing
            ) {
                Thread.sleep(20L)
            }
            assertEquals(RecorderState.Stopped, recorderRef.get().state)
        }
    }

    private fun cleanDir(dir: File) {
        dir.mkdirs()
        dir.listFiles()?.forEach { it.deleteRecursively() }
    }
}
