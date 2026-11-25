package `fun`.abbas.replay

import android.app.Activity
import android.app.Application
import android.os.Handler
import android.os.Looper
import `fun`.abbas.replay.crypto.VisualAesGcm
import `fun`.abbas.replay.recorder.DemoPortableKeySession
import `fun`.abbas.replay.recorder.DemoReplayArtifacts
import `fun`.abbas.replay.recorder.api.ReplayProtection
import `fun`.abbas.replay.recorder.api.ReplayPortableKeyMaterial
import `fun`.abbas.replay.format.VisualAuthenticationFailed
import `fun`.abbas.replay.format.VisualKeyRequired
import `fun`.abbas.replay.sdk.VisualRecording
import `fun`.abbas.replay.sdk.VisualRecordingResult
import `fun`.abbas.replay.sdk.VisualRecoveryResult
import `fun`.abbas.replay.sdk.VisualReplay
import `fun`.abbas.replay.sdk.VisualReplayConfig
import `fun`.abbas.replay.sdk.VisualStartResult
import java.io.File
import java.lang.ref.WeakReference

/** Process-owned native demo session. All calls and notifications run on the main thread. */
class NativeReplaySession(private val application: Application) {
    enum class State { Idle, Recording, Paused, Saving }

    val keys = DemoPortableKeySession()
    val artifacts = DemoReplayArtifacts()
    var state = State.Idle
        private set
    var encrypted = false
        private set
    var result: VisualRecordingResult? = null
        private set
    var recovery: VisualRecoveryResult.Published? = null
        private set
    var recovering = false
        private set
    var recoveryMessage: String? = null
        private set
    var observer: (() -> Unit)? = null
    val busy get() = state != State.Idle || recovering
    private val main = Handler(Looper.getMainLooper())
    private var recording: VisualRecording? = null
    private var host = WeakReference<Activity>(null)
    private var hostBinding: VisualRecording.WindowBinding? = null
    private var backgroundPaused = false

    fun show(activity: Activity) {
        if (host.get() === activity) return
        hostBinding?.detach()
        hostBinding = null
        host = WeakReference(activity)
        recording?.takeUnless { it.isStopped }?.let {
            hostBinding = it.attach(activity.window)
            if (backgroundPaused && state == State.Recording) it.resume()
            backgroundPaused = false
            event("screen:${activity.javaClass.simpleName}")
        }
    }

    fun hide(activity: Activity) {
        if (host.get() !== activity) return
        hostBinding?.detach()
        hostBinding = null
        host.clear()
        if (state == State.Recording) {
            recording?.takeUnless { it.isStopped }?.pause()
            backgroundPaused = true
        }
    }

    fun start(directory: File, encrypted: Boolean): Boolean {
        if (busy) return false
        val provider = if (encrypted) VisualAesGcm { keys.provider().acquire().use { it.copyBytes() } } else null
        if (encrypted && !VisualReplay.supportsEncryption(provider)) return false
        if (encrypted) keys.begin() else keys.destroy()
        val started = VisualReplay.start(application, VisualReplayConfig(
            outputDirectory = directory,
            protection = if (encrypted) ReplayProtection.EncryptedPortable else ReplayProtection.Plaintext,
            encryption = provider,
            adapters = listOf((application as DemoApp).composeCapture),
        )) { finished ->
            recording = null
            hostBinding = null
            backgroundPaused = false
            state = State.Idle
            result = finished
            if (finished is VisualRecordingResult.Published) artifacts.remember(finished.file)
            observer?.invoke()
        }
        if (started !is VisualStartResult.Started) {
            keys.destroy()
            return false
        }
        this.encrypted = encrypted
        recording = started.recording
        state = State.Recording
        result = null
        recovery = null
        recoveryMessage = null
        artifacts.clear()
        host.get()?.let { activity ->
            hostBinding = started.recording.attach(activity.window)
            event("screen:${activity.javaClass.simpleName}")
        }
        observer?.invoke()
        return true
    }

    fun pause() {
        if (state != State.Recording) return
        recording?.takeUnless { it.isStopped }?.pause() ?: return
        state = State.Paused
        observer?.invoke()
    }

    fun resume() {
        if (state != State.Paused) return
        state = State.Recording
        if (host.get() != null) {
            recording?.takeUnless { it.isStopped }?.resume()
            backgroundPaused = false
            event("screen:${host.get()?.javaClass?.simpleName}")
        } else backgroundPaused = true
        observer?.invoke()
    }

    fun stop() {
        if (state != State.Recording && state != State.Paused) return
        state = State.Saving
        recording?.stop()
        observer?.invoke()
    }

    fun event(name: String, payloadJson: String? = null) {
        if (state == State.Recording && !backgroundPaused) recording?.takeUnless { it.isStopped }?.recordEvent(name, payloadJson)
    }

    fun rememberRecovered(recovered: VisualRecoveryResult.Published) {
        check(!busy)
        // The previous recording's key may not belong to this recovered file.
        keys.destroy()
        result = null
        recovery = recovered
        artifacts.remember(recovered.file)
        observer?.invoke()
    }

    /** Takes ownership of the disposable key; recovery survives Activity destruction. */
    fun recover(directory: File, key: ReplayPortableKeyMaterial?) {
        if (busy) {
            key?.destroy()
            return
        }
        recovering = true
        observer?.invoke()
        Thread({
            val recovered = runCatching {
                key.use {
                    VisualReplay.recoverPending(directory, key?.let { VisualAesGcm(it::copyBytes) })
                }
            }
            main.post {
                recovering = false
                recovered.onSuccess { results ->
                    val published = results.filterIsInstance<VisualRecoveryResult.Published>()
                    published.lastOrNull()?.let(::rememberRecovered)
                    val rejected = results.filterIsInstance<VisualRecoveryResult.Rejected>()
                    recoveryMessage = when {
                        rejected.any { it.cause is VisualKeyRequired } -> "Recovered ${published.size}; encrypted pending files require their original key"
                        rejected.any { it.cause is VisualAuthenticationFailed } -> "Recovered ${published.size}; authentication failed, pending files retained"
                        rejected.isNotEmpty() -> "Recovered ${published.size}; ${rejected.size} pending files retained"
                        else -> "Recovered ${published.size} recording(s)"
                    }
                }.onFailure { recoveryMessage = "Recovery failed: ${it.message}" }
                observer?.invoke()
            }
        }, "Native demo recovery").start()
    }

    fun recordTouch(touch: android.view.MotionEvent) {
        val action = when (touch.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> "down"
            android.view.MotionEvent.ACTION_UP -> "up"
            android.view.MotionEvent.ACTION_CANCEL -> "cancel"
            else -> return
        }
        if (touch.rawX.isFinite() && touch.rawY.isFinite()) {
            event("touch:$action", """{"x":${touch.rawX},"y":${touch.rawY}}""")
        }
    }

    fun attachDialog(window: android.view.Window): VisualRecording.WindowBinding? =
        recording?.takeIf { !it.isStopped && (state == State.Recording || state == State.Paused) }?.attach(window)

    fun attachPopup(popup: android.widget.PopupWindow, owner: android.view.Window): VisualRecording.WindowBinding? =
        recording?.takeIf { !it.isStopped && (state == State.Recording || state == State.Paused) }?.attachPopup(popup, owner)
}
