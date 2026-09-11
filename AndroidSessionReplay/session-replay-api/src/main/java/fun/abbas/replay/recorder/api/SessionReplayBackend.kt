package `fun`.abbas.replay.recorder.api

import android.app.Application
import android.view.Window
import android.widget.PopupWindow
import android.app.Dialog
import java.io.File

/**
 * SPI for the process-scoped facade. Implemented in `:session-replay-core`.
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

    fun attachWindow(window: Window, name: String, type: ReplayWindowType): ReplayWindowBinding?

    fun detachWindow(window: Window)

    /** Optional PopupWindow hook; returns a binding the host should detach on dismiss. */
    fun attachPopup(
        popup: PopupWindow,
        name: String,
        captureTouches: Boolean = false,
    ): ReplayWindowBinding? = null

    /** Optional Dialog hook; call after show(). Returns a binding the host should detach on dismiss. */
    fun attachDialog(dialog: Dialog, name: String): ReplayWindowBinding? = null

    /**
     * Detach by host-facing name. Prefer [ReplayWindowBinding.detach] or [detachWindow] with the
     * [Window] instance — names are not unique and are not the recorder's internal windowId.
     */
    @Deprecated(
        message = "Names are not unique; use ReplayWindowBinding.detach() or detachWindow(Window)",
        replaceWith = ReplaceWith("binding.detach()"),
    )
    fun detachWindow(name: String) = Unit

    fun state(): RecorderState?

    fun setAutoStopListener(listener: ReplayRecorderListener?)

    fun composeCaptureScope(): ReplayComposeCaptureScope?

    fun scheduleRecoverPending(
        directory: File,
        onComplete: (List<PendingReplayRecoveryResult>) -> Unit,
    )
}

/**
 * Optional encrypted start capability. Implemented by the core backend.
 * Accepts the API [ReplayEncryptedOutput] port; file supplies the default
 * implementation, but core must not require that concrete type.
 */
interface SessionReplayEncryptedBackend {
    fun startEncrypted(
        output: ReplayEncryptedOutput,
        session: ReplaySession,
        callback: (ReplayStartResult) -> Unit,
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
                    "Add dependency on :session-replay-core and call " +
                    "SessionReplayCoreBootstrap.ensureLoaded() before initialize.",
            )
        return resolved(application, config)
    }
}
