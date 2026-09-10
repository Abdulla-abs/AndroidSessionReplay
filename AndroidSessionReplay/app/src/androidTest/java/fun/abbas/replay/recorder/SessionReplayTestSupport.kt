package `fun`.abbas.replay.recorder

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import `fun`.abbas.replay.recorder.api.RecorderState
import `fun`.abbas.replay.recorder.api.ReplayEncoding
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.api.ReplayRecorderListener
import `fun`.abbas.replay.recorder.api.ReplayStartResult
import `fun`.abbas.replay.recorder.api.ReplayStopResult
import `fun`.abbas.replay.recorder.api.SessionReplay
import `fun`.abbas.replay.recorder.api.SessionReplayConfig
import `fun`.abbas.replay.recorder.crypto.EncryptedReplayOutput
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Helpers for instrumented tests that exercise the public [SessionReplay] facade.
 *
 * Always [install] **before** launching an Activity so lifecycle callbacks observe `onResume`.
 * [MainActivity] overwrites the auto-stop listener in `onCreate` — re-apply via
 * [SessionReplay.setAutoStopListener] inside `scenario.onActivity` when needed.
 */
internal object SessionReplayTestSupport {
    fun demoConfig(outputDirectory: File? = null): SessionReplayConfig {
        val app = ApplicationProvider.getApplicationContext<Application>()
        return SessionReplayConfig(
            sampleIntervalMs = 100L,
            fullSnapshotIntervalMs = 1_000L,
            outputDirectory = outputDirectory
                ?: File(app.cacheDir, "replays").also { it.mkdirs() },
            encoding = ReplayEncoding.PROTOBUF_V1,
        )
    }

    /** JSON Format v1 — fixtures / privacy tests that decode `.replay` as UTF-8 JSON. */
    fun jsonDemoConfig(outputDirectory: File? = null): SessionReplayConfig =
        demoConfig(outputDirectory).copy(encoding = ReplayEncoding.JSON_V1)

    fun install(
        config: SessionReplayConfig,
        listener: ReplayRecorderListener? = null,
    ) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        SessionReplay.initialize(app, config)
        SessionReplay.setAutoStopListener(listener)
    }

    fun restoreDemo() {
        install(demoConfig(), listener = null)
    }

    fun startBlocking(
        output: ReplayOutput,
        timeoutSec: Long = 15L,
    ): ReplayStartResult {
        check(Looper.myLooper() != Looper.getMainLooper()) {
            "startBlocking must run on the test thread, outside scenario.onActivity"
        }
        val latch = CountDownLatch(1)
        val ref = AtomicReference<ReplayStartResult>()
        SessionReplay.start(output) { result ->
            ref.set(result)
            latch.countDown()
        }
        check(latch.await(timeoutSec, TimeUnit.SECONDS)) { "SessionReplay.start timed out" }
        return ref.get()
    }

    fun startEncryptedBlocking(
        output: EncryptedReplayOutput,
        timeoutSec: Long = 15L,
    ): ReplayStartResult {
        check(Looper.myLooper() != Looper.getMainLooper()) {
            "startEncryptedBlocking must run on the test thread, outside scenario.onActivity"
        }
        val latch = CountDownLatch(1)
        val ref = AtomicReference<ReplayStartResult>()
        SessionReplay.startEncrypted(output) { result ->
            ref.set(result)
            latch.countDown()
        }
        check(latch.await(timeoutSec, TimeUnit.SECONDS)) {
            "SessionReplay.startEncrypted timed out"
        }
        return ref.get()
    }

    fun stopBlocking(timeoutSec: Long = 15L): ReplayStopResult {
        check(Looper.myLooper() != Looper.getMainLooper()) {
            "stopBlocking must run on the test thread, outside scenario.onActivity " +
                "(SessionReplay.stop delivers on the main thread)"
        }
        val latch = CountDownLatch(1)
        val ref = AtomicReference<ReplayStopResult>()
        SessionReplay.stop { result ->
            ref.set(result)
            latch.countDown()
        }
        check(latch.await(timeoutSec, TimeUnit.SECONDS)) { "SessionReplay.stop timed out" }
        return ref.get()
    }

    fun cleanDir(dir: File) {
        dir.mkdirs()
        dir.listFiles()?.forEach { it.deleteRecursively() }
    }

    /**
     * Polls [condition] until true or [timeoutMs] elapses.
     * Uses instrumentation idle sync between polls — prefer this over fixed [Thread.sleep].
     */
    fun waitUntil(
        timeoutMs: Long,
        message: String = "condition",
        condition: () -> Boolean,
    ) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
            if (condition()) return
            runCatching {
                androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
                    .waitForIdleSync()
            }
            Thread.sleep(50L)
        }
        error("timed out after ${timeoutMs}ms waiting for $message")
    }

    fun waitForState(
        expected: RecorderState,
        timeoutMs: Long = 5_000L,
    ) {
        waitUntil(timeoutMs, "SessionReplay.state()==$expected") {
            SessionReplay.state() == expected
        }
    }
}
