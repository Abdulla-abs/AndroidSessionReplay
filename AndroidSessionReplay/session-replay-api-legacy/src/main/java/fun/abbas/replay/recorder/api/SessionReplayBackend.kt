package `fun`.abbas.replay.recorder.api

import android.app.Application
import android.view.Window
import java.io.File

/**
 * SPI for the process-scoped facade. Implemented in `:session-replay-core-legacy`.
 */
interface SessionReplayBackend {
    fun initialize()

    fun start(session: ReplaySession, callback: (ReplayStartResult) -> Unit)

    fun start(output: ReplayOutput, session: ReplaySession, callback: (ReplayStartResult) -> Unit)

    fun pause(): ReplayError?

    fun resume(): ReplayError?

    fun stop(callback: (ReplayStopResult) -> Unit)

    fun release()

    fun setScreen(name: String)

    fun attachWindow(window: Window, name: String, type: ReplayWindowType)

    fun detachWindow(window: Window)

    fun state(): RecorderState?

    fun setAutoStopListener(listener: ReplayRecorderListener?)

    fun scheduleRecoverPending(
        directory: File,
        onComplete: (List<PendingReplayRecoveryResult>) -> Unit,
    )
}

/**
 * Core registers a factory so [SessionReplay.initialize] can construct a backend
 * without the api module depending on core.
 */
object SessionReplayInstaller {
    @Volatile
    private var factory: ((Application, SessionReplayConfig) -> SessionReplayBackend)? = null

    @JvmStatic
    fun register(factory: (Application, SessionReplayConfig) -> SessionReplayBackend) {
        this.factory = factory
    }

    @JvmStatic
    fun create(application: Application, config: SessionReplayConfig): SessionReplayBackend {
        val f = factory
        if (f == null) {
            runCatching {
                Class.forName("fun.abbas.replay.recorder.SessionReplayCoreBootstrap")
            }
        }
        val resolved = factory
            ?: error(
                "SessionReplay backend not registered. " +
                    "Add dependency on :session-replay-core-legacy and call " +
                    "SessionReplayCoreBootstrap.ensureLoaded() before initialize.",
            )
        return resolved(application, config)
    }
}
