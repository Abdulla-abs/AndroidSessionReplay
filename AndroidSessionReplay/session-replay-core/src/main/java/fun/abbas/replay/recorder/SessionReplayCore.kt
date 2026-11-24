package `fun`.abbas.replay.recorder

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Window
import android.widget.PopupWindow
import android.app.Dialog
import `fun`.abbas.replay.recorder.api.PendingReplayRecoveryResult
import `fun`.abbas.replay.recorder.api.RecorderState
import `fun`.abbas.replay.recorder.api.ReplayComposeCaptureScope
import `fun`.abbas.replay.recorder.api.ReplayError
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.api.ReplayRecorderListener
import `fun`.abbas.replay.recorder.api.ReplaySession
import `fun`.abbas.replay.recorder.api.ReplayStartResult
import `fun`.abbas.replay.recorder.api.ReplayStopResult
import `fun`.abbas.replay.recorder.api.ReplayWindowBinding
import `fun`.abbas.replay.recorder.api.ReplayWindowType
import `fun`.abbas.replay.recorder.api.SessionReplayBackend
import `fun`.abbas.replay.recorder.api.SessionReplayConfig
import `fun`.abbas.replay.recorder.api.ReplayEncryptedOutput
import `fun`.abbas.replay.recorder.api.SessionReplayEncryptedBackend
import `fun`.abbas.replay.recorder.api.SessionReplayInstaller
import `fun`.abbas.replay.recorder.internal.WindowRegistry
import `fun`.abbas.replay.recorder.writer.PendingReplayRecovery
import `fun`.abbas.replay.recorder.writer.PendingReplayResult
import `fun`.abbas.replay.recorder.writer.ReplayFileIntegrityChecker
import java.io.File
import java.lang.ref.WeakReference

/**
 * Ensures the SessionReplay installer is registered when the core AAR is on the classpath.
 */
object SessionReplayCoreBootstrap {
    init {
        SessionReplayInstaller.register { application, config ->
            DefaultSessionReplayBackend(application, config)
        }
    }

    /** Touch this from [Application] so the class initializer runs before first use. */
    @JvmStatic
    fun ensureLoaded() {
        // no-op; init block registers the factory
    }
}

internal class DefaultSessionReplayBackend(
    private val application: Application,
    private val config: SessionReplayConfig,
) : SessionReplayBackend, SessionReplayEncryptedBackend {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()
    private val windowRegistry = WindowRegistry()
    private val explicitWindowBindings = mutableMapOf<Int, ReplayWindowBinding>()
    private var lifecycleCallbacks: Application.ActivityLifecycleCallbacks? = null
    private var resumedActivityRef: WeakReference<Activity> = WeakReference(null)
    private var recorder: DefaultReplayRecorder? = null
    /** Start requested from Application.onCreate before an Activity exists. */
    private var pendingStart: PendingStart? = null
    private var screenName: String? = null
    private var autoStopListener: ReplayRecorderListener? = null

    override fun initialize() {
        SessionReplayCoreBootstrap.ensureLoaded()
        synchronized(lock) {
            if (lifecycleCallbacks != null) return
            val callbacks = object : Application.ActivityLifecycleCallbacks {
                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

                override fun onActivityStarted(activity: Activity) = Unit

                override fun onActivityResumed(activity: Activity) {
                    resumedActivityRef = WeakReference(activity)
                    val window = activity.window ?: return
                    val name = screenName ?: activity.javaClass.simpleName
                    windowRegistry.attach(
                        window = window,
                        name = name,
                        type = ReplayWindowType.Activity,
                        activity = activity,
                    )
                    val pending = synchronized(lock) {
                        val active = recorder
                        if (active?.state == RecorderState.Recording || active?.state == RecorderState.Paused) {
                            active.reattach(activity)
                        }
                        pendingStart.also { pendingStart = null }
                    }
                    pending?.start(activity)
                }

                override fun onActivityPaused(activity: Activity) {
                    activity.window?.let { windowRegistry.markInactive(it) }
                }

                override fun onActivityStopped(activity: Activity) = Unit

                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

                override fun onActivityDestroyed(activity: Activity) {
                    activity.window?.let { windowRegistry.detach(it) }
                }
            }
            lifecycleCallbacks = callbacks
            application.registerActivityLifecycleCallbacks(callbacks)
        }
        // Normal finalization is not guaranteed after killProcess/System.exit/a fatal crash.
        // Recover any durable segment directories and staged files on the next process start.
        scheduleRecoverPending(resolveDefaultDirectory()) { }
    }

    override fun start(session: ReplaySession, callback: (ReplayStartResult) -> Unit) {
        val directory = resolveDirectory(session)
        val fileName = resolveFileName(session)
        val output = try {
            ReplayOutput(directory = directory, fileName = fileName)
        } catch (t: Throwable) {
            callback(ReplayStartResult.Failure(ReplayError.from(t)))
            return
        }
        start(output, session, callback)
    }

    private fun resolveFileName(session: ReplaySession): String {
        return when (config.encoding) {
            `fun`.abbas.replay.recorder.api.ReplayEncoding.VISUAL_V2 -> if(session.fileName.endsWith(".replay.vsc")) session.fileName else session.fileName.removeSuffix(".replay")+".replay.vsc"
            `fun`.abbas.replay.recorder.api.ReplayEncoding.JSON_V1 -> session.fileName
            `fun`.abbas.replay.recorder.api.ReplayEncoding.PROTOBUF_V1 -> when {
                session.fileName.endsWith(".replay.pb") -> session.fileName
                session.fileName == "session.replay" -> "session.replay.pb"
                session.fileName.endsWith(".replay") ->
                    session.fileName.removeSuffix(".replay") + ".replay.pb"
                else -> session.fileName
            }
        }
    }

    override fun start(
        output: ReplayOutput,
        session: ReplaySession,
        callback: (ReplayStartResult) -> Unit,
    ) {
        startWhenActivityReady(PlaintextStart(output, session, callback))
    }

    override fun startEncrypted(
        output: ReplayEncryptedOutput,
        session: ReplaySession,
        callback: (ReplayStartResult) -> Unit,
    ) {
        startWhenActivityReady(EncryptedStart(output, session, callback))
    }

    private fun startWhenActivityReady(start: PendingStart) {
        var acceptedPending = false
        val activity = synchronized(lock) {
            val resumed = resumedActivityRef.get()
            if (resumed == null && pendingStart == null) {
                pendingStart = start
                acceptedPending = true
            }
            resumed
        }
        if (activity != null) {
            start.start(activity)
        } else if (!acceptedPending) {
            start.fail("A recording start is already waiting for an Activity")
        }
    }

    private fun beginRecording(
        activity: Activity,
        session: ReplaySession,
        startAction: (DefaultReplayRecorder) -> Unit,
    ) {
        val listener = synchronized(lock) { autoStopListener } ?: ReplayRecorderListener { _, _ -> }
        if (!session.screenName.isNullOrBlank()) {
            screenName = session.screenName
        }
        val created = DefaultReplayRecorder(
            activity = activity,
            config = config.toRecorderConfig(),
            listener = listener,
        )
        synchronized(lock) {
            detachAllExplicitWindowsLocked()
            recorder?.release()
            recorder = created
        }
        startAction(created)
    }

    private fun deliverStart(result: Result<Unit>, callback: (ReplayStartResult) -> Unit) {
        val mapped = result.fold(
            onSuccess = { ReplayStartResult.Success },
            onFailure = { ReplayStartResult.Failure(ReplayError.from(it)) },
        )
        if (Looper.myLooper() == Looper.getMainLooper()) {
            callback(mapped)
        } else {
            mainHandler.post { callback(mapped) }
        }
    }

    override fun pause(): ReplayError? {
        val result = synchronized(lock) { recorder?.pause() }
            ?: return ReplayError(ReplayError.Code.InvalidState, "No active recording")
        return result.exceptionOrNull()?.let { ReplayError.from(it) }
    }

    override fun resume(): ReplayError? {
        val result = synchronized(lock) { recorder?.resume() }
            ?: return ReplayError(ReplayError.Code.InvalidState, "No active recording")
        return result.exceptionOrNull()?.let { ReplayError.from(it) }
    }

    override fun stop(callback: (ReplayStopResult) -> Unit) {
        val active = synchronized(lock) { recorder }
        if (active == null) {
            callback(
                ReplayStopResult.Failure(
                    ReplayError(ReplayError.Code.InvalidState, "No active recording"),
                ),
            )
            return
        }
        val accept = active.stop { result ->
            val mapped = result.fold(
                onSuccess = { ReplayStopResult.Success(it) },
                onFailure = { ReplayStopResult.Failure(ReplayError.from(it)) },
            )
            mainHandler.post {
                synchronized(lock) {
                    if (recorder === active) {
                        detachAllExplicitWindowsLocked()
                        recorder = null
                    }
                }
                callback(mapped)
            }
        }
        accept.onFailure { error ->
            callback(ReplayStopResult.Failure(ReplayError.from(error)))
        }
    }

    override fun release() {
        synchronized(lock) {
            pendingStart = null
            detachAllExplicitWindowsLocked()
            recorder?.release()
            recorder = null
            lifecycleCallbacks?.let { application.unregisterActivityLifecycleCallbacks(it) }
            lifecycleCallbacks = null
            windowRegistry.clear()
            resumedActivityRef = WeakReference(null)
            autoStopListener = null
        }
    }

    override fun setScreen(name: String) {
        screenName = name
        val activity = resumedActivityRef.get() ?: return
        activity.window?.let {
            windowRegistry.attach(
                window = it,
                name = name,
                type = ReplayWindowType.Activity,
                activity = activity,
            )
        }
    }

    override fun attachWindow(
        window: Window,
        name: String,
        type: ReplayWindowType,
    ): ReplayWindowBinding? {
        val key = System.identityHashCode(window)
        synchronized(lock) {
            explicitWindowBindings.remove(key)?.detach()
            windowRegistry.attach(window = window, name = name, type = type, activity = null)
            val binding = recorder?.attachWindow(window, name, type)?.getOrNull()
            if (binding != null) {
                explicitWindowBindings[key] = binding
            }
            return binding
        }
    }

    override fun attachPopup(
        popup: PopupWindow,
        name: String,
        captureTouches: Boolean,
    ): ReplayWindowBinding? {
        return recorder?.attachPopup(popup, name, captureTouches)?.getOrNull()
    }

    override fun attachDialog(dialog: Dialog, name: String): ReplayWindowBinding? {
        return recorder?.attachDialog(dialog, name)?.getOrNull()
    }

    @Deprecated("Names are not unique; use ReplayWindowBinding.detach() or detachWindow(Window)")
    override fun detachWindow(name: String) {
        // Best-effort legacy path: name is not the recorder windowId.
        recorder?.detachWindow(name)
    }

    override fun detachWindow(window: Window) {
        val key = System.identityHashCode(window)
        synchronized(lock) {
            explicitWindowBindings.remove(key)?.detach()
            windowRegistry.detach(window)
        }
    }

    private fun detachAllExplicitWindowsLocked() {
        explicitWindowBindings.values.forEach { it.detach() }
        explicitWindowBindings.clear()
    }

    override fun state(): RecorderState? = synchronized(lock) { recorder?.state }

    override fun setAutoStopListener(listener: ReplayRecorderListener?) {
        synchronized(lock) {
            autoStopListener = listener
        }
    }

    override fun composeCaptureScope(): ReplayComposeCaptureScope? =
        synchronized(lock) { recorder?.composeCaptureScope() }

    override fun scheduleRecoverPending(
        directory: File,
        onComplete: (List<PendingReplayRecoveryResult>) -> Unit,
    ) {
        Thread(
            {
                val results = runCatching {
                    PendingReplayRecovery(
                        checker = ReplayFileIntegrityChecker(
                            maxFileBytes = config.maxFileBytes,
                        ),
                        maxFileBytes = config.maxFileBytes,
                    ).recover(directory)
                }.getOrElse { error ->
                    listOf(
                        PendingReplayResult.Failed(
                            directory = directory,
                            reason = error.message ?: "pending recovery failed",
                            cause = error,
                        ),
                    )
                }
                val mapped = results.map { it.toPublic() }
                mainHandler.post { onComplete(mapped) }
            },
            "session-replay-recover",
        ).start()
    }

    private fun resolveDirectory(session: ReplaySession): File {
        config.outputDirectory?.let { return it.also { dir -> dir.mkdirs() } }
        return resolveDefaultDirectory()
    }

    private fun resolveDefaultDirectory(): File =
        (config.outputDirectory ?: File(application.noBackupFilesDir, "replays")).also { it.mkdirs() }

    private sealed interface PendingStart {
        fun start(activity: Activity)
        fun fail(message: String)
    }

    private inner class PlaintextStart(
        private val output: ReplayOutput,
        private val session: ReplaySession,
        private val callback: (ReplayStartResult) -> Unit,
    ) : PendingStart {
        override fun start(activity: Activity) = beginRecording(activity, session) { created ->
            created.start(output) { deliverStart(it, callback) }
        }

        override fun fail(message: String) =
            deliverStart(Result.failure(IllegalStateException(message)), callback)
    }

    private inner class EncryptedStart(
        private val output: ReplayEncryptedOutput,
        private val session: ReplaySession,
        private val callback: (ReplayStartResult) -> Unit,
    ) : PendingStart {
        override fun start(activity: Activity) = beginRecording(activity, session) { created ->
            created.startEncrypted(output) { deliverStart(it, callback) }
        }

        override fun fail(message: String) =
            deliverStart(Result.failure(IllegalStateException(message)), callback)
    }

    private fun PendingReplayResult.toPublic(): PendingReplayRecoveryResult = when (this) {
        is PendingReplayResult.Recovered -> PendingReplayRecoveryResult.Recovered(finalFile)
        is PendingReplayResult.NeedsPortableKey ->
            PendingReplayRecoveryResult.NeedsPortableKey(tempFile)
        is PendingReplayResult.Ignored ->
            PendingReplayRecoveryResult.Ignored(tempFile, reason)
        is PendingReplayResult.Rejected ->
            PendingReplayRecoveryResult.Ignored(tempFile, reason)
        is PendingReplayResult.Failed ->
            PendingReplayRecoveryResult.Failed(directory, reason)
    }
}
