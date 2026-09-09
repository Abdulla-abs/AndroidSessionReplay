package `fun`.abbas.replay.recorder

import android.os.Looper
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import `fun`.abbas.replay.MainActivity
import `fun`.abbas.replay.recorder.api.ReplayFile
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.api.ReplayRecorderConfig
import `fun`.abbas.replay.recorder.writer.PendingReplayResult
import `fun`.abbas.replay.recorder.writer.ReplayFileIntegrityChecker
import `fun`.abbas.replay.recorder.writer.ReplayJson
import `fun`.abbas.replay.recorder.writer.model.FullSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayDocument
import `fun`.abbas.replay.recorder.writer.model.ReplayEvent
import `fun`.abbas.replay.recorder.writer.model.ReplayHeader
import `fun`.abbas.replay.recorder.writer.model.ReplayNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class ReplayPendingRecoveryInstrumentedTest {

    @Test
    fun scheduleRecoverPending_runsOffMainThread_andRecoversValidTemp() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val dir = File(activity.cacheDir, "instrumented-recovery").also {
                    it.mkdirs()
                    it.listFiles()?.forEach { file -> file.delete() }
                }
                val output = ReplayOutput(dir, "crash-session.replay")
                val document = minimalDocument()
                output.tempFile.writeText(
                    ReplayJson.format.encodeToString(ReplayDocument.serializer(), document),
                )
                assertTrue(output.tempFile.exists())
                assertFalse(output.finalFile.exists())

                val recorder = DefaultReplayRecorder(
                    activity = activity,
                    config = ReplayRecorderConfig(maxFileBytes = 1024 * 1024),
                )
                val callerThread = Thread.currentThread()
                val callbackThread = AtomicReference<Thread>()
                val resultsRef = AtomicReference<List<PendingReplayResult>>()
                val latch = CountDownLatch(1)

                recorder.scheduleRecoverPending(dir) { results ->
                    callbackThread.set(Thread.currentThread())
                    resultsRef.set(results)
                    latch.countDown()
                }

                assertTrue(latch.await(15, TimeUnit.SECONDS))
                assertNotEquals(callerThread, callbackThread.get())
                assertNotEquals(Looper.getMainLooper().thread, callbackThread.get())
                assertEquals(1, resultsRef.get().size)
                assertTrue(resultsRef.get().single() is PendingReplayResult.Recovered)
                assertTrue(output.finalFile.exists())
                assertFalse(output.tempFile.exists())
                assertTrue(
                    ReplayFileIntegrityChecker(1024 * 1024).check(output.finalFile).isSuccess,
                )
            }
        }
    }

    @Test
    fun rejectedTemp_doesNotBlockNewRecording() {
        val recorderRef = AtomicReference<DefaultReplayRecorder>()
        val outputRef = AtomicReference<ReplayOutput>()
        val dirRef = AtomicReference<File>()

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val dir = File(activity.cacheDir, "instrumented-recovery-reject").also {
                    it.mkdirs()
                    it.listFiles()?.forEach { file -> file.delete() }
                }
                dirRef.set(dir)
                File(dir, "broken.replay.tmp").writeText("{truncated")

                recorderRef.set(
                    DefaultReplayRecorder(
                        activity = activity,
                        config = ReplayRecorderConfig(
                            sampleIntervalMs = 100L,
                            fullSnapshotIntervalMs = 500L,
                            maxFileBytes = 1024 * 1024,
                        ),
                    ),
                )
                outputRef.set(ReplayOutput(dir, "after-reject.replay"))
            }

            val recoverLatch = CountDownLatch(1)
            recorderRef.get().scheduleRecoverPending(dirRef.get()) { recoverLatch.countDown() }
            assertTrue(recoverLatch.await(15, TimeUnit.SECONDS))
            assertTrue(File(dirRef.get(), "broken.replay.tmp").exists())

            assertTrue(startRecorderBlocking(recorderRef.get(), outputRef.get()).isSuccess)

            val stopLatch = CountDownLatch(1)
            val stopResult = AtomicReference<Result<ReplayFile>>()
            scenario.onActivity {
                assertTrue(
                    recorderRef.get().stop { result ->
                        stopResult.set(result)
                        stopLatch.countDown()
                    }.isSuccess,
                )
            }
            assertTrue(stopLatch.await(15, TimeUnit.SECONDS))
            assertTrue(stopResult.get()!!.isSuccess)
            val file = stopResult.get()!!.getOrThrow().file
            assertTrue(file.exists())
            assertTrue(ReplayFileIntegrityChecker(1024 * 1024).check(file).isSuccess)
        }
    }

    @Test
    fun normalStop_filePassesIntegrityRecheck() {
        val recorderRef = AtomicReference<DefaultReplayRecorder>()
        val outputRef = AtomicReference<ReplayOutput>()

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val dir = File(activity.cacheDir, "instrumented-integrity-stop").also {
                    it.mkdirs()
                    it.listFiles()?.forEach { file -> file.delete() }
                }
                recorderRef.set(
                    DefaultReplayRecorder(
                        activity = activity,
                        config = ReplayRecorderConfig(
                            sampleIntervalMs = 100L,
                            fullSnapshotIntervalMs = 500L,
                        ),
                    ),
                )
                outputRef.set(ReplayOutput(dir, "stop-integrity.replay"))
            }

            assertTrue(startRecorderBlocking(recorderRef.get(), outputRef.get()).isSuccess)

            val latch = CountDownLatch(1)
            val stopResult = AtomicReference<Result<ReplayFile>>()
            scenario.onActivity {
                assertTrue(
                    recorderRef.get().stop { result ->
                        stopResult.set(result)
                        latch.countDown()
                    }.isSuccess,
                )
            }
            assertTrue(latch.await(15, TimeUnit.SECONDS))
            assertTrue(stopResult.get()!!.isSuccess)
            val file = stopResult.get()!!.getOrThrow().file
            assertTrue(ReplayFileIntegrityChecker(1024 * 1024).check(file).isSuccess)
        }
    }

    private fun minimalDocument(): ReplayDocument = ReplayDocument(
        format = "android-session-replay",
        version = 1,
        header = ReplayHeader(1, 1080, 2400, 3.0, "portrait", "0.1.0"),
        frames = listOf(
            FullSnapshotFrame(
                timestampMs = 0,
                nodes = listOf(
                    ReplayNode(
                        id = 1,
                        type = "container",
                        left = 0.0,
                        top = 0.0,
                        right = 10.0,
                        bottom = 10.0,
                        visibility = "visible",
                        alpha = 1.0,
                    ),
                ),
            ),
        ),
        events = listOf(ReplayEvent(type = "recordingStarted", timestampMs = 0)),
    )
}
