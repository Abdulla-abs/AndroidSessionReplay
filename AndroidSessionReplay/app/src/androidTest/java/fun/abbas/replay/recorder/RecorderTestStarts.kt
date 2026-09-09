package `fun`.abbas.replay.recorder

import android.os.Looper
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.crypto.EncryptedReplayOutput

/**
 * Runs synchronous [DefaultReplayRecorder.start] on the instrumentation/test thread.
 *
 * Must **not** be called from [androidx.test.core.app.ActivityScenario.onActivity] (main thread):
 * sync start rejects the main thread, and waiting on main would stall View/Window bind.
 *
 * Pattern:
 * ```
 * scenario.onActivity { /* construct recorder + output into AtomicReferences */ }
 * assertTrue(startRecorderBlocking(recorderRef.get(), outputRef.get()).isSuccess)
 * scenario.onActivity { /* assert Recording, stop, etc. */ }
 * ```
 */
internal fun startRecorderBlocking(
    recorder: DefaultReplayRecorder,
    output: ReplayOutput,
): Result<Unit> {
    check(Looper.myLooper() != Looper.getMainLooper()) {
        "startRecorderBlocking must run on the test thread, outside scenario.onActivity"
    }
    return recorder.start(output)
}

/** Same threading rules as [startRecorderBlocking] for the encrypted start path. */
internal fun startEncryptedRecorderBlocking(
    recorder: DefaultReplayRecorder,
    output: EncryptedReplayOutput,
): Result<Unit> {
    check(Looper.myLooper() != Looper.getMainLooper()) {
        "startEncryptedRecorderBlocking must run on the test thread, outside scenario.onActivity"
    }
    return recorder.startEncrypted(output)
}
