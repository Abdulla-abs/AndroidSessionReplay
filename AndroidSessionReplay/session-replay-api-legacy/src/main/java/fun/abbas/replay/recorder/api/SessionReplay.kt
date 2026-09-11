package `fun`.abbas.replay.recorder.api

import android.app.Application
import android.view.Window
import java.io.File

/**
 * Public process-scoped Session Replay facade (API 19 legacy line).
 *
 * Lives in `:session-replay-api-legacy`. Call [initialize] from [Application.onCreate]
 * with `:session-replay-core-legacy` on the classpath.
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
        runCatching {
            Class.forName("fun.abbas.replay.recorder.SessionReplayCoreBootstrap")
        }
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
     * Encrypted recording is not available in the API 19 legacy artifact.
     * Always returns [ReplayStartResult.Failure] with [ReplayError.Code.Unsupported];
     * never silently starts plaintext.
     */
    @JvmStatic
    fun startEncrypted(
        directory: File,
        fileName: String = "session.replay.enc",
        session: ReplaySession = ReplaySession(),
        callback: (ReplayStartResult) -> Unit,
    ) {
        callback(
            ReplayStartResult.Failure(
                ReplayError(
                    ReplayError.Code.Unsupported,
                    "Encrypted recording is not supported by the API 19 legacy artifact",
                ),
            ),
        )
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
