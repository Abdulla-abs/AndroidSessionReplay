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

                val firstOutput = ReplayOutput(dir, "stop-once.replay")
                assertTrue(recorder.start(firstOutput).isSuccess)
                assertEquals(RecorderState.Recording, recorder.state)

                val callerThread = Thread.currentThread()
                val callbackCount = AtomicInteger(0)
                val callbackThread = AtomicReference<Thread>()
                val stopResult = AtomicReference<Result<ReplayFile>>()
                val latch = CountDownLatch(1)

                val accepted = recorder.stop { result ->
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
                assertEquals(RecorderState.Stopped, recorder.state)

                assertTrue(
                    "timed out waiting for stop callback",
                    latch.await(15, TimeUnit.SECONDS),
                )
                assertEquals(1, callbackCount.get())
                assertNotEquals(
                    "stop callback must not run on the caller thread",
                    callerThread,
                    callbackThread.get(),
                )
                assertTrue(stopResult.get()!!.isSuccess)
                val replay = stopResult.get()!!.getOrThrow()
                assertTrue(replay.file.exists())
                assertTrue(replay.frameCount >= 1)

                val secondOutput = ReplayOutput(dir, "stop-restart.replay")
                assertTrue(recorder.start(secondOutput).isSuccess)
                assertEquals(RecorderState.Recording, recorder.state)

                val restartLatch = CountDownLatch(1)
                val restartCount = AtomicInteger(0)
                assertTrue(
                    recorder.stop {
                        restartCount.incrementAndGet()
                        restartLatch.countDown()
                    }.isSuccess,
                )
                assertTrue(restartLatch.await(15, TimeUnit.SECONDS))
                assertEquals(1, restartCount.get())
                assertTrue(secondOutput.finalFile.exists())
            }
        }
    }
}
