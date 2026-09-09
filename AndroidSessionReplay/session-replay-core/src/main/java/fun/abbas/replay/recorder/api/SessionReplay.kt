package `fun`.abbas.replay.recorder.api

import android.app.Application
import android.view.Window
import `fun`.abbas.replay.recorder.SessionReplayCoreBootstrap
import `fun`.abbas.replay.recorder.crypto.EncryptedReplayOutput
import java.io.File

/**
 * Public process-scoped Session Replay facade (implemented in `:session-replay-core`).
 *
 * Call [SessionReplayCoreBootstrap.ensureLoaded] then [initialize] from [Application.onCreate].
 * Activity windows are followed via lifecycle callbacks; hosts should not reattach manually.
 */
object SessionReplay {
    @Volatile
    private var backend: SessionReplayBackend? = null

    @JvmStatic
    fun initialize(
        application: Application,
        config: SessionReplayConfig = SessionReplayConfig(),
    ) {
        SessionReplayCoreBootstrap.ensureLoaded()
        synchronized(this) {
            backend?.release()
            val created = SessionReplayInstaller.create(application, config)
            backend = created
            created.initialize()
        }
    }

    @JvmStatic
    fun start(
        session: ReplaySession = ReplaySession(),
        callback: (ReplayStartResult) -> Unit,
    ) {
        requireBackend(callback)?.start(session, callback)
    }

    /**
     * Starts plaintext recording to an explicit [output] (Demo / fixture override of output dir).
     */
    @JvmStatic
    fun start(
        output: ReplayOutput,
        session: ReplaySession = ReplaySession(fileName = output.fileName),
        callback: (ReplayStartResult) -> Unit,
    ) {
        requireBackend(callback)?.start(output, session, callback)
    }

    /**
     * Starts encrypted recording. Requires `:session-replay-core` (and file) on the classpath.
     */
    @JvmStatic
    fun startEncrypted(
        output: EncryptedReplayOutput,
        session: ReplaySession = ReplaySession(fileName = output.fileName),
        callback: (ReplayStartResult) -> Unit,
    ) {
        val active = backend
        if (active == null) {
            callback(
                ReplayStartResult.Failure(
                    ReplayError(ReplayError.Code.NotInitialized, "Call SessionReplay.initialize first"),
                ),
            )
            return
        }
        val encrypted = active as? SessionReplayEncryptedBackend
        if (encrypted == null) {
            callback(
                ReplayStartResult.Failure(
                    ReplayError(ReplayError.Code.Unknown, "Encrypted start is unavailable"),
                ),
            )
            return
        }
        encrypted.startEncrypted(output, session, callback)
    }

    @JvmStatic
    fun pause(): ReplayError? = backend?.pause()

    @JvmStatic
    fun resume(): ReplayError? = backend?.resume()

    @JvmStatic
    fun stop(callback: (ReplayStopResult) -> Unit) {
        val active = backend
        if (active == null) {
            callback(
                ReplayStopResult.Failure(
                    ReplayError(ReplayError.Code.NotInitialized, "Call SessionReplay.initialize first"),
                ),
            )
            return
        }
        active.stop(callback)
    }

    @JvmStatic
    fun release() {
        synchronized(this) {
            backend?.release()
            backend = null
        }
    }

    @JvmStatic
    fun setScreen(name: String) {
        backend?.setScreen(name)
    }

    @JvmStatic
    fun attachWindow(
        window: Window,
        name: String,
        type: ReplayWindowType = ReplayWindowType.Other,
    ) {
        backend?.attachWindow(window, name, type)
    }

    @JvmStatic
    fun detachWindow(window: Window) {
        backend?.detachWindow(window)
    }

    @JvmStatic
    fun state(): RecorderState? = backend?.state()

    @JvmStatic
    fun setAutoStopListener(listener: ReplayRecorderListener?) {
        backend?.setAutoStopListener(listener)
    }

    @JvmStatic
    fun composeCaptureScope(): ReplayComposeCaptureScope? = backend?.composeCaptureScope()

    @JvmStatic
    fun scheduleRecoverPending(
        directory: File,
        onComplete: (List<PendingReplayRecoveryResult>) -> Unit,
    ) {
        backend?.scheduleRecoverPending(directory, onComplete)
            ?: onComplete(emptyList())
    }

    private fun requireBackend(callback: (ReplayStartResult) -> Unit): SessionReplayBackend? {
        val active = backend
        if (active == null) {
            callback(
                ReplayStartResult.Failure(
                    ReplayError(ReplayError.Code.NotInitialized, "Call SessionReplay.initialize first"),
                ),
            )
        }
        return active
    }
}

/**
 * Optional encrypted start capability. Implemented by the core backend.
 */
interface SessionReplayEncryptedBackend {
    fun startEncrypted(
        output: EncryptedReplayOutput,
        session: ReplaySession,
        callback: (ReplayStartResult) -> Unit,
    )
}
