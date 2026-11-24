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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class ReplayRecorderReleaseInstrumentedTest {

    @Test
    fun releaseWhileRecording_clearsFacadeAndStopsSession() {
        val outputRef = AtomicReference<ReplayOutput>()

        SessionReplayTestSupport.install(
            SessionReplayConfig(
                sampleIntervalMs = 50L,
                fullSnapshotIntervalMs = 200L,
                minFreeDiskBytes = 1L,
                diskCheckIntervalMs = 30_000L,
                maxDurationMs = 60_000L,
            ),
        )
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val dir = File(activity.cacheDir, "release-recording").also {
                        SessionReplayTestSupport.cleanDir(it)
                    }
                    outputRef.set(ReplayOutput(dir, "rec.replay"))
                }

                assertTrue(startSessionReplayBlocking(outputRef.get()) is ReplayStartResult.Success)

                scenario.onActivity {
                    assertEquals(RecorderState.Recording, SessionReplay.state())
                    SessionReplay.release()
                }

                val deadline = System.currentTimeMillis() + 15_000L
                while (System.currentTimeMillis() < deadline && SessionReplay.state() != null) {
                    Thread.sleep(50L)
                }
                assertNull("expected facade cleared after release", SessionReplay.state())
            }
        } finally {
            SessionReplayTestSupport.restoreDemo()
        }
    }

    @Test
    fun releaseWhileFinalizing_leavesWriterCleanupToComplete() {
        val finalizeLatch = CountDownLatch(1)
        val outputRef = AtomicReference<ReplayOutput>()

        SessionReplayTestSupport.install(
            SessionReplayConfig(
                sampleIntervalMs = 50L,
                fullSnapshotIntervalMs = 200L,
                minFreeDiskBytes = 1L,
                diskCheckIntervalMs = 30_000L,
            ),
        )
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val dir = File(activity.cacheDir, "release-finalizing").also {
                        SessionReplayTestSupport.cleanDir(it)
                    }
                    outputRef.set(ReplayOutput(dir, "fin.replay"))
                }

                assertTrue(startSessionReplayBlocking(outputRef.get()) is ReplayStartResult.Success)

                scenario.onActivity {
                    SessionReplay.stop {
                        finalizeLatch.countDown()
                    }
                    assertEquals(RecorderState.Finalizing, SessionReplay.state())
                    SessionReplay.release()
                }

                assertTrue(finalizeLatch.await(15, TimeUnit.SECONDS))
            }
        } finally {
            SessionReplayTestSupport.restoreDemo()
        }
    }

    @Test
    fun stopThenRelease_invokesStopCallbackExactlyOnce() {
        val outputRef = AtomicReference<ReplayOutput>()
        val callbackCount = AtomicInteger(0)
        val stopResult = AtomicReference<ReplayStopResult>()
        val latch = CountDownLatch(1)

        SessionReplayTestSupport.install(
            SessionReplayConfig(
                sampleIntervalMs = 50L,
                fullSnapshotIntervalMs = 200L,
                minFreeDiskBytes = 1L,
                diskCheckIntervalMs = 30_000L,
                maxDurationMs = 60_000L,
            ),
        )
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val dir = File(activity.cacheDir, "release-stop-once").also {
                        SessionReplayTestSupport.cleanDir(it)
                    }
                    outputRef.set(ReplayOutput(dir, "stop-release.replay"))
                }

                assertTrue(startSessionReplayBlocking(outputRef.get()) is ReplayStartResult.Success)

                scenario.onActivity {
                    assertEquals(RecorderState.Recording, SessionReplay.state())
                    SessionReplay.stop { result ->
                        callbackCount.incrementAndGet()
                        stopResult.set(result)
                        latch.countDown()
                    }
                    assertEquals(RecorderState.Finalizing, SessionReplay.state())
                    SessionReplay.release()
                }

                assertTrue("timed out waiting for stop callback", latch.await(15, TimeUnit.SECONDS))
                // Allow a late second delivery window; callback must stay exactly once.
                Thread.sleep(750L)
                assertEquals(1, callbackCount.get())
                assertTrue(stopResult.get() is ReplayStopResult.Success)
                assertNull("expected facade cleared after release", SessionReplay.state())
                assertTrue(outputRef.get().finalFile.exists())
            }
        } finally {
            SessionReplayTestSupport.restoreDemo()
        }
    }
}
