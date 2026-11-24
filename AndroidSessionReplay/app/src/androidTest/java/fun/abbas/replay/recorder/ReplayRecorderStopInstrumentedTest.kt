package `fun`.abbas.replay.recorder

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import `fun`.abbas.replay.LegacyMainActivity as MainActivity
import `fun`.abbas.replay.recorder.api.RecorderState
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.api.ReplayStartResult
import `fun`.abbas.replay.recorder.api.ReplayStopResult
import `fun`.abbas.replay.recorder.api.SessionReplay
import `fun`.abbas.replay.recorder.api.SessionReplayConfig
import org.junit.Assert.assertEquals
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
    fun stop_callbackRunsOnce_finalFileExists_andRestartWorks() {
        val firstOutputRef = AtomicReference<ReplayOutput>()
        val secondOutputRef = AtomicReference<ReplayOutput>()

        SessionReplayTestSupport.install(
            SessionReplayConfig(
                sampleIntervalMs = 100L,
                fullSnapshotIntervalMs = 500L,
                queueCapacity = 16,
                minFreeDiskBytes = 1L,
            ),
        )
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val dir = File(activity.cacheDir, "instrumented-replays").also {
                        SessionReplayTestSupport.cleanDir(it)
                    }
                    firstOutputRef.set(ReplayOutput(dir, "stop-once.replay"))
                    secondOutputRef.set(ReplayOutput(dir, "stop-restart.replay"))
                }

                assertTrue(
                    startSessionReplayBlocking(firstOutputRef.get()) is ReplayStartResult.Success,
                )

                val callbackCount = AtomicInteger(0)
                val stopResult = AtomicReference<ReplayStopResult>()
                val latch = CountDownLatch(1)

                scenario.onActivity {
                    assertEquals(RecorderState.Recording, SessionReplay.state())
                    val firstOutput = firstOutputRef.get()
                    SessionReplay.stop { result ->
                        callbackCount.incrementAndGet()
                        if (result is ReplayStopResult.Success) {
                            assertTrue(
                                "final .replay must exist before callback returns",
                                result.file.file.exists() && result.file.file.length() > 0L,
                            )
                            assertTrue(!firstOutput.tempFile.exists())
                        }
                        stopResult.set(result)
                        latch.countDown()
                    }
                    assertEquals(RecorderState.Finalizing, SessionReplay.state())
                }

                assertTrue("timed out waiting for stop callback", latch.await(15, TimeUnit.SECONDS))
                assertEquals(1, callbackCount.get())
                assertTrue(stopResult.get() is ReplayStopResult.Success)
                val replay = (stopResult.get() as ReplayStopResult.Success).file
                assertTrue(replay.file.exists())
                assertTrue(replay.frameCount >= 1)

                assertTrue(
                    startSessionReplayBlocking(secondOutputRef.get()) is ReplayStartResult.Success,
                )

                val restartLatch = CountDownLatch(1)
                val restartCount = AtomicInteger(0)
                scenario.onActivity {
                    assertEquals(RecorderState.Recording, SessionReplay.state())
                    SessionReplay.stop {
                        restartCount.incrementAndGet()
                        restartLatch.countDown()
                    }
                }
                assertTrue(restartLatch.await(15, TimeUnit.SECONDS))
                assertEquals(1, restartCount.get())
                assertTrue(secondOutputRef.get().finalFile.exists())
            }
        } finally {
            SessionReplayTestSupport.restoreDemo()
        }
    }
}
