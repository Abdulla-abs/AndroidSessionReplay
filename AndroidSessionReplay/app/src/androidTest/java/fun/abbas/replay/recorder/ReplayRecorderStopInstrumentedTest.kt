package `fun`.abbas.replay.recorder

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import `fun`.abbas.replay.MainActivity
import `fun`.abbas.replay.recorder.api.RecorderState
import `fun`.abbas.replay.recorder.api.ReplayFile
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.api.ReplayRecorderConfig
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
class ReplayRecorderStopInstrumentedTest {

    @Test
    fun stop_callbackRunsOnceOffCallerThread_finalFileExists_andRestartWorks() {
        val recorderRef = AtomicReference<DefaultReplayRecorder>()
        val firstOutputRef = AtomicReference<ReplayOutput>()
        val secondOutputRef = AtomicReference<ReplayOutput>()

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val recorder = DefaultReplayRecorder(
                    activity = activity,
                    config = ReplayRecorderConfig(
                        sampleIntervalMs = 100L,
                        fullSnapshotIntervalMs = 500L,
                        queueCapacity = 16,
                    ),
                )
                val dir = File(activity.cacheDir, "instrumented-replays").also {
                    it.mkdirs()
                    it.listFiles()?.forEach { file -> file.delete() }
                }
                recorderRef.set(recorder)
                firstOutputRef.set(ReplayOutput(dir, "stop-once.replay"))
                secondOutputRef.set(ReplayOutput(dir, "stop-restart.replay"))
            }

            assertTrue(startRecorderBlocking(recorderRef.get(), firstOutputRef.get()).isSuccess)

            val callbackCount = AtomicInteger(0)
            val callbackThread = AtomicReference<Thread>()
            val stopResult = AtomicReference<Result<ReplayFile>>()
            val latch = CountDownLatch(1)
            val callerThread = AtomicReference<Thread>()

            scenario.onActivity {
                callerThread.set(Thread.currentThread())
                assertEquals(RecorderState.Recording, recorderRef.get().state)
                val firstOutput = firstOutputRef.get()
                val accepted = recorderRef.get().stop { result ->
                    callbackCount.incrementAndGet()
                    callbackThread.set(Thread.currentThread())
                    result.onSuccess { file ->
                        assertTrue(
                            "final .replay must exist before callback returns",
                            file.file.exists() && file.file.length() > 0L,
                        )
                        assertTrue(!firstOutput.tempFile.exists())
                    }
                    stopResult.set(result)
                    latch.countDown()
                }
                assertTrue(accepted.isSuccess)
                assertEquals(RecorderState.Finalizing, recorderRef.get().state)
            }

            assertTrue("timed out waiting for stop callback", latch.await(15, TimeUnit.SECONDS))
            assertEquals(RecorderState.Stopped, recorderRef.get().state)
            assertEquals(1, callbackCount.get())
            assertNotEquals(
                "stop callback must not run on the caller thread",
                callerThread.get(),
                callbackThread.get(),
            )
            assertTrue(stopResult.get()!!.isSuccess)
            val replay = stopResult.get()!!.getOrThrow()
            assertTrue(replay.file.exists())
            assertTrue(replay.frameCount >= 1)

            assertTrue(startRecorderBlocking(recorderRef.get(), secondOutputRef.get()).isSuccess)

            val restartLatch = CountDownLatch(1)
            val restartCount = AtomicInteger(0)
            scenario.onActivity {
                assertEquals(RecorderState.Recording, recorderRef.get().state)
                assertTrue(
                    recorderRef.get().stop {
                        restartCount.incrementAndGet()
                        restartLatch.countDown()
                    }.isSuccess,
                )
            }
            assertTrue(restartLatch.await(15, TimeUnit.SECONDS))
            assertEquals(1, restartCount.get())
            assertTrue(secondOutputRef.get().finalFile.exists())
        }
    }
}
