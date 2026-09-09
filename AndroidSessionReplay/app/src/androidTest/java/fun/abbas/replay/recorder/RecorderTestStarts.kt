package `fun`.abbas.replay.recorder

import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.api.ReplayStartResult
import `fun`.abbas.replay.recorder.crypto.EncryptedReplayOutput

/**
 * Runs [SessionReplay] start on the instrumentation/test thread.
 *
 * Must **not** be called from [androidx.test.core.app.ActivityScenario.onActivity] (main thread)
 * when using the blocking helpers — waiting on main would stall View/Window bind and can deadlock
 * with [SessionReplay.stop] callbacks posted to the main looper.
 *
 * Pattern:
 * ```
 * SessionReplayTestSupport.install(config)
 * ActivityScenario.launch(...).use { scenario ->
 *   scenario.onActivity { /* prepare ReplayOutput into AtomicReference */ }
 *   assertTrue(startSessionReplayBlocking(outputRef.get()) is ReplayStartResult.Success)
 * }
 * ```
 */
internal fun startSessionReplayBlocking(output: ReplayOutput): ReplayStartResult =
    SessionReplayTestSupport.startBlocking(output)

/** Same threading rules as [startSessionReplayBlocking] for the encrypted start path. */
internal fun startEncryptedSessionReplayBlocking(output: EncryptedReplayOutput): ReplayStartResult =
    SessionReplayTestSupport.startEncryptedBlocking(output)
