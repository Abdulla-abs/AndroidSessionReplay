package `fun`.abbas.replay.recorder

import `fun`.abbas.replay.recorder.api.replayTrace
import android.app.Activity
import android.widget.PopupWindow
import android.app.Dialog
import android.view.View
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import `fun`.abbas.replay.recorder.api.RecorderError
import `fun`.abbas.replay.recorder.api.RecorderState
import `fun`.abbas.replay.recorder.api.RecordingStopReason
import `fun`.abbas.replay.recorder.api.ReplayComposeCaptureScope
import `fun`.abbas.replay.recorder.api.ReplayEncoding
import `fun`.abbas.replay.recorder.api.ReplayEncryptedOutput
import `fun`.abbas.replay.recorder.api.ReplayFile
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.api.ReplayProtection
import `fun`.abbas.replay.recorder.api.ReplayRecorder
import `fun`.abbas.replay.recorder.api.ReplayRecorderConfig
import `fun`.abbas.replay.recorder.core.BuildConfig
import `fun`.abbas.replay.recorder.api.ReplayRecorderListener
import `fun`.abbas.replay.recorder.api.ReplayWindowBinding
import `fun`.abbas.replay.recorder.api.ReplayWindowType
import `fun`.abbas.replay.recorder.api.withAcquiredPortableKey
import `fun`.abbas.replay.recorder.crypto.EnvelopeError
import `fun`.abbas.replay.recorder.crypto.PlaintextStagedCleanup
import `fun`.abbas.replay.recorder.crypto.PreparedEncryptionSession
import `fun`.abbas.replay.recorder.crypto.RecordingDestination
import `fun`.abbas.replay.recorder.crypto.ReplayEnvelopeWriter
import `fun`.abbas.replay.recorder.crypto.ReplayFileNames
import `fun`.abbas.replay.recorder.crypto.ReplayPortableKey
import `fun`.abbas.replay.recorder.crypto.fromEncoding
import `fun`.abbas.replay.recorder.crypto.mapEnvelopeError
import `fun`.abbas.replay.protocol.ReplayPayloadFormat
import `fun`.abbas.replay.recorder.capture.CapturedTree
import `fun`.abbas.replay.recorder.capture.PrivacySanitizer
import `fun`.abbas.replay.recorder.api.ReplayImageMode
import `fun`.abbas.replay.recorder.capture.image.ImageCaptureBudget
import `fun`.abbas.replay.recorder.capture.image.ImageResourceWriter
import `fun`.abbas.replay.recorder.capture.image.imageOnlyWindowDiff
import `fun`.abbas.replay.recorder.capture.TextPrivacyPolicy
import `fun`.abbas.replay.recorder.capture.ViewIdentityMap
import `fun`.abbas.replay.recorder.capture.ViewTreeCapture
import `fun`.abbas.replay.recorder.capture.WindowCaptureSession
import `fun`.abbas.replay.recorder.capture.compose.ReplayComposeRegistry
import `fun`.abbas.replay.recorder.internal.AndroidReplayStorageProbe
import `fun`.abbas.replay.recorder.internal.ExecutorLimitTaskScheduler
import `fun`.abbas.replay.recorder.internal.OfferResult
import `fun`.abbas.replay.recorder.internal.RecorderTask
import `fun`.abbas.replay.recorder.internal.RecordingLimitMonitor
import `fun`.abbas.replay.recorder.internal.RecordingPerformanceMetrics
import `fun`.abbas.replay.recorder.internal.RecordingTaskQueue
import `fun`.abbas.replay.recorder.internal.SceneSnapshotAggregator
import `fun`.abbas.replay.recorder.internal.WindowDescriptor
import `fun`.abbas.replay.recorder.internal.WindowSessionRegistry
import `fun`.abbas.replay.recorder.internal.ReplayStorageProbe
import `fun`.abbas.replay.recorder.internal.requireUsableSpace
import `fun`.abbas.replay.recorder.internal.safeRequiredBytes
import `fun`.abbas.replay.recorder.sink.FileReplaySink
import `fun`.abbas.replay.recorder.sink.ProtoReplaySink
import `fun`.abbas.replay.recorder.sink.RecordingReplaySink
import `fun`.abbas.replay.recorder.sink.SinkResult
import `fun`.abbas.replay.recorder.writer.AtomicReplayFileWriter
import `fun`.abbas.replay.recorder.writer.BudgetAppendResult
import `fun`.abbas.replay.recorder.writer.PendingReplayRecovery
import `fun`.abbas.replay.recorder.writer.PendingReplayResult
import `fun`.abbas.replay.recorder.writer.ReplayFileIntegrityChecker
import `fun`.abbas.replay.recorder.writer.model.ReplayHeader
import `fun`.abbas.replay.recorder.writer.model.ReplayWindowSnapshot
import `fun`.abbas.replay.recorder.writer.model.WindowDiffFrame
import `fun`.abbas.replay.recorder.writer.safeRecoverPending
import android.view.MotionEvent
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * MVP recorder for Activity Windows.
 * Supports [reattach] when navigation moves to another in-process Activity so Full Snapshots
 * continue with the new window and `screenId`.
 *
 * Main thread: sampling / signature / View property capture / stop acceptance.
 * Writer thread: timeline normalize, segmented FileReplaySink flush, validate, JSON encode, atomic file write.
 */
internal class DefaultReplayRecorder(
    activity: Activity,
    private val config: ReplayRecorderConfig = ReplayRecorderConfig(),
    private val listener: ReplayRecorderListener = ReplayRecorderListener { _, _ -> },
    private val storageProbe: ReplayStorageProbe = AndroidReplayStorageProbe(),
) : ReplayRecorder {
    private var activityRef = WeakReference(activity)
    private val lock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    /** Created per recording session; shut down in [cleanupSession] / [release]. */
    private var limitScheduler: ExecutorLimitTaskScheduler? = null
    private val autoStopPosted = AtomicBoolean(false)
    private val startPrepareInFlight = AtomicBoolean(false)
    private val startGeneration = AtomicLong(0L)
    private var activeStartGeneration: Long = 0L
    private val released = AtomicBoolean(false)
    private var stateBeforePrepare: RecorderState = RecorderState.Idle

    @Volatile
    private var stateValue: RecorderState = RecorderState.Idle
    override val state: RecorderState get() = stateValue

    private var recordingId: String? = null
    private var destination: RecordingDestination? = null
    private var startElapsedNanos: Long = 0L
    private var header: ReplayHeader? = null
    private var queue: RecordingTaskQueue? = null
    private var sink: RecordingReplaySink? = null
    private val windowSessions = WindowSessionRegistry<WindowCaptureSession>()
    private var primaryActivityWindowId: String? = null
    private val nextZIndex = AtomicInteger(0)
    /**
     * Per-[windowId] token for [ReplayWindowBinding]. Bumped on replace/detach/stop so an
     * older binding cannot detach or touch a newer session that reused the same id.
     */
    private val bindingGenerations = java.util.concurrent.ConcurrentHashMap<String, Long>()
    /** Monotonic source; it must survive clearing the per-window map. */
    private val nextBindingGeneration = java.util.concurrent.atomic.AtomicLong(0L)

    private fun stopAllWindowSessions() {
        // Snapshot the registry before stopping: stop() removes listeners and may
        // synchronously trigger callbacks on the main thread.
        windowSessions.values().forEach { it.stop() }
    }

    private fun invalidateWindowBindings() {
        bindingGenerations.clear()
    }

    private fun bumpBindingGeneration(windowId: String): Long {
        val generation = nextBindingGeneration.incrementAndGet()
        bindingGenerations[windowId] = generation
        return generation
    }

    private fun nextWindowZIndex(): Int = nextZIndex.getAndIncrement()

    /**
     * Stop any prior session for [id] before installing [session], then start.
     * Ordering matters: starting first then stopping the previous owner restores
     * an old Window.Callback over the newly installed one.
     *
     * @param beforeStart invoked with the new binding generation before [WindowCaptureSession.start]
     * @return binding generation token for this install
     */
    private fun replaceAndStartSession(
        id: String,
        session: WindowCaptureSession,
        beforeStart: (generation: Long) -> Unit = {},
    ): Long {
        windowSessions.remove(id)?.stop()
        val generation = bumpBindingGeneration(id)
        beforeStart(generation)
        windowSessions.put(id, session)
        session.start()
        return generation
    }

    private var identityMap: ViewIdentityMap? = null
    private var privacyMask: PrivacySanitizer? = null
    private var capture: ViewTreeCapture? = null
    private var composeRegistry: ReplayComposeRegistry? = null
    private var writerThread: Thread? = null
    private var pendingFinalize: PendingFinalize? = null
    private var metrics: RecordingPerformanceMetrics? = null
    private var limitMonitor: RecordingLimitMonitor? = null
    private val writerFailure = AtomicReference<Throwable?>(null)

    /**
     * Compose capture scope for the active recording session, or null when idle.
     * Pass explicitly into [fun.abbas.replay.recorder.api.replayCapture] markers.
     */
    fun composeCaptureScope(): ReplayComposeCaptureScope? = composeRegistry

    /**
     * Attaches a PopupWindow content root while recording.
     *
     * Touch capture is **not** automatic by default ([captureTouches] = false): PopupWindow has no
     * [android.view.Window.Callback], so the host must forward events via [ReplayWindowBinding.onTouch]
     * (or enable [captureTouches] to install a non-consuming contentView OnTouchListener).
     * Call [ReplayWindowBinding.detach] on dismiss; detach is idempotent. Popup also
     * best-effort auto-detaches after a deferred confirm when the content view stays
     * detached (Dialog does not — host should detach on dismiss).
     */
    fun attachPopup(
        popup: PopupWindow,
        name: String,
        captureTouches: Boolean = false,
    ): Result<ReplayWindowBinding> = synchronized(lock) {
        if (stateValue != RecorderState.Recording && stateValue != RecorderState.Paused) {
            return Result.failure(RecorderError.InvalidState(stateValue, "attachPopup"))
        }
        val root = popup.contentView
            ?: return Result.failure(RecorderError.WriteFailed("PopupWindow.contentView is null"))
        val descriptor = WindowDescriptor.forPopup(popup, name, nextWindowZIndex())
        return bindRootSession(root, descriptor, installRootTouchListener = captureTouches).map { generation ->
            bindingFor(descriptor.id, generation) { windowSessions.get(descriptor.id)?.onRootTouch(it) }
        }
    }

    /** Attaches a Dialog decor root while recording. Call after show(); call binding.detach() on dismiss. */
    fun attachDialog(dialog: Dialog, name: String): Result<ReplayWindowBinding> = synchronized(lock) {
        if (stateValue != RecorderState.Recording && stateValue != RecorderState.Paused) {
            return Result.failure(RecorderError.InvalidState(stateValue, "attachDialog"))
        }
        val window = dialog.window
            ?: return Result.failure(RecorderError.WriteFailed("Dialog.window is null; call after show()"))
        val descriptor = WindowDescriptor.forDialog(dialog, name, nextWindowZIndex())
        return bindDialogSession(
            window = window,
            descriptor = descriptor,
            dimAmountProvider = { window.attributes?.dimAmount ?: 0f },
        ).map { generation ->
            bindingFor(descriptor.id, generation)
        }
    }

    /** Attaches an arbitrary Window (Dialog, Popup-compatible Window, or third-party overlay). */
    fun attachWindow(
        window: android.view.Window,
        name: String,
        type: ReplayWindowType = ReplayWindowType.Other,
    ): Result<ReplayWindowBinding> = synchronized(lock) {
        if (stateValue != RecorderState.Recording && stateValue != RecorderState.Paused) {
            return Result.failure(RecorderError.InvalidState(stateValue, "attachWindow"))
        }
        val descriptor = WindowDescriptor.forWindow(window, name, type, nextWindowZIndex())
        return bindDialogSession(window, descriptor).map { generation ->
            bindingFor(descriptor.id, generation)
        }
    }

    fun detachWindow(windowId: String) {
        synchronized(lock) {
            detachWindowLocked(windowId)
        }
    }

    /** Must be called with [lock] held. */
    private fun detachWindowLocked(windowId: String) {
        val removed = windowSessions.remove(windowId) ?: return
        bumpBindingGeneration(windowId)
        removed.stop()
        queue?.offer(
            RecorderTask.WindowDetached(
                timestampMs = elapsedMs(),
                windowId = windowId,
                critical = true,
            ),
        )
    }

    /**
     * Popup-only: one main-looper pass later, detach only if the root is still detached
     * and this binding generation still owns the session (avoids transient reparent glitches).
     */
    private fun schedulePopupAutoDetach(windowId: String, root: View, generation: Long) {
        mainHandler.post {
            synchronized(lock) {
                if (bindingGenerations[windowId] != generation) return@synchronized
                if (root.isAttachedToWindow) return@synchronized
                if (windowSessions.get(windowId) == null) return@synchronized
                detachWindowLocked(windowId)
            }
        }
    }

    private fun bindingFor(
        windowId: String,
        generation: Long,
        onTouch: ((MotionEvent) -> Unit)? = null,
    ): ReplayWindowBinding {
        return object : ReplayWindowBinding {
            private val detached = AtomicBoolean(false)
            override val windowId: String = windowId
            override fun detach() {
                if (!detached.compareAndSet(false, true)) return
                synchronized(lock) {
                    if (bindingGenerations[windowId] != generation) return
                    detachWindowLocked(windowId)
                }
            }

            override fun onTouch(event: MotionEvent) {
                if (detached.get()) return
                if (bindingGenerations[windowId] != generation) return
                onTouch?.invoke(event)
            }
        }
    }

    /**
     * Synchronously scans [directory] for leftover `*.replay.tmp` and recovers valid files.
     * Prefer [scheduleRecoverPending] from app init so recording start is not blocked.
     */
    fun recoverPending(directory: File): List<PendingReplayResult> {
        return PendingReplayRecovery(ReplayFileIntegrityChecker(config.maxFileBytes), config.maxFileBytes)
            .recover(directory)
    }

    /**
     * Recovers leftover `*.replay.enc.tmp` using an explicit portable access key.
     */
    fun recoverPendingWithPortableKey(
        directory: File,
        portableKey: ReplayPortableKey,
    ): List<PendingReplayResult> {
        return PendingReplayRecovery(ReplayFileIntegrityChecker(config.maxFileBytes), config.maxFileBytes)
            .recoverEncryptedWithPortableKey(directory, portableKey)
    }

    /**
     * Starts pending `.replay.tmp` recovery on a background thread.
     * Safe to call from the main thread; [onComplete] / [onError] also run off the main thread.
     *
     * Scan/IO failures are reported as [PendingReplayResult.Failed] via [onComplete]
     * (never disguised as an empty success list) and also forwarded to [onError] when present.
     */
    fun scheduleRecoverPending(
        directory: File,
        onError: ((Throwable) -> Unit)? = null,
        onComplete: ((List<PendingReplayResult>) -> Unit)? = null,
    ) {
        Thread(
            {
                val results = safeRecoverPending(directory) { recoverPending(directory) }
                for (failed in results.filterIsInstance<PendingReplayResult.Failed>()) {
                    Log.e(TAG, "Pending replay recovery failed: ${failed.reason}", failed.cause)
                    val error = failed.cause
                        ?: RecorderError.IntegrityFailed(failed.reason)
                    onError?.invoke(error)
                }
                onComplete?.invoke(results)
            },
            "replay-pending-recovery",
        ).start()
    }

    override fun start(output: ReplayOutput): Result<Unit> {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return Result.failure(RecorderError.MainThreadForbidden("start"))
        }
        if (released.get()) {
            return Result.failure(RecorderError.InvalidState(stateValue, "start"))
        }
        validateEncodingOutput(output).getOrElse { return Result.failure(it) }
        val token = claimStartPrepare()
            ?: return Result.failure(RecorderError.AlreadyStarted())
        val prepared = prepareOutputStorage(output.directory)
        if (prepared.isFailure) {
            abandonStartPrepare(token)
            return prepared
        }
        if (released.get()) {
            abandonStartPrepare(token)
            return Result.failure(RecorderError.InvalidState(stateValue, "start"))
        }
        return awaitBeginRecordingOnMain(RecordingDestination.Plaintext(output), token)
    }

    override fun start(output: ReplayOutput, onComplete: (Result<Unit>) -> Unit) {
        startAsync(RecordingDestination.Plaintext(output), onComplete)
    }

    override fun startEncrypted(output: ReplayEncryptedOutput): Result<Unit> {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return Result.failure(RecorderError.MainThreadForbidden("startEncrypted"))
        }
        if (released.get()) {
            return Result.failure(RecorderError.InvalidState(stateValue, "start"))
        }
        val token = claimStartPrepare()
            ?: return Result.failure(RecorderError.AlreadyStarted())
        val destination = prepareEncryptedDestination(output).getOrElse { error ->
            abandonStartPrepare(token)
            return Result.failure(
                if (error is RecorderError) error else mapEnvelopeError(error),
            )
        }
        val prepared = prepareOutputStorage(output.directory)
        if (prepared.isFailure) {
            destination.destroySecrets()
            abandonStartPrepare(token)
            return prepared
        }
        if (released.get()) {
            destination.destroySecrets()
            abandonStartPrepare(token)
            return Result.failure(RecorderError.InvalidState(stateValue, "start"))
        }
        return awaitBeginRecordingOnMain(destination, token)
    }

    override fun startEncrypted(output: ReplayEncryptedOutput, onComplete: (Result<Unit>) -> Unit) {
        if (released.get()) {
            mainHandler.post {
                onComplete(Result.failure(RecorderError.InvalidState(stateValue, "start")))
            }
            return
        }
        val token = claimStartPrepare()
        if (token == null) {
            mainHandler.post {
                onComplete(Result.failure(RecorderError.AlreadyStarted()))
            }
            return
        }
        Thread(
            {
                if (released.get()) {
                    abandonStartPrepare(token)
                    mainHandler.post {
                        onComplete(Result.failure(RecorderError.InvalidState(stateValue, "start")))
                    }
                    return@Thread
                }
                val destination = prepareEncryptedDestination(output).getOrElse { error ->
                    abandonStartPrepare(token)
                    mainHandler.post {
                        onComplete(
                            Result.failure(
                                if (error is RecorderError) error else mapEnvelopeError(error),
                            ),
                        )
                    }
                    return@Thread
                }
                val prepared = prepareOutputStorage(output.directory)
                if (prepared.isFailure || released.get()) {
                    destination.destroySecrets()
                    abandonStartPrepare(token)
                    mainHandler.post {
                        onComplete(
                            if (released.get()) {
                                Result.failure(RecorderError.InvalidState(stateValue, "start"))
                            } else {
                                prepared
                            },
                        )
                    }
                    return@Thread
                }
                mainHandler.post {
                    val result = synchronized(lock) { beginRecordingSafelyLocked(destination, token) }
                    onComplete(result)
                }
            },
            "replay-start-prepare",
        ).start()
    }

    private fun startAsync(
        destination: RecordingDestination,
        onComplete: (Result<Unit>) -> Unit,
    ) {
        if (released.get()) {
            mainHandler.post {
                onComplete(Result.failure(RecorderError.InvalidState(stateValue, "start")))
            }
            return
        }
        val token = claimStartPrepare()
        if (token == null) {
            mainHandler.post {
                onComplete(Result.failure(RecorderError.AlreadyStarted()))
            }
            return
        }
        Thread(
            {
                if (released.get()) {
                    abandonStartPrepare(token)
                    mainHandler.post {
                        onComplete(Result.failure(RecorderError.InvalidState(stateValue, "start")))
                    }
                    return@Thread
                }
                val prepared = prepareOutputStorage(destination.directory)
                if (prepared.isFailure || released.get()) {
                    destination.destroySecrets()
                    abandonStartPrepare(token)
                    mainHandler.post {
                        onComplete(
                            if (released.get()) {
                                Result.failure(RecorderError.InvalidState(stateValue, "start"))
                            } else {
                                prepared
                            },
                        )
                    }
                    return@Thread
                }
                mainHandler.post {
                    val result = synchronized(lock) { beginRecordingSafelyLocked(destination, token) }
                    onComplete(result)
                }
            },
            "replay-start-prepare",
        ).start()
    }

    private fun prepareEncryptedDestination(output: ReplayEncryptedOutput): Result<RecordingDestination.Encrypted> {
        return try {
            ReplayFileNames.requireEncryptedFileName(output.fileName)
            withAcquiredPortableKey(output.portableKeyProvider) { acquired ->
                val session = PreparedEncryptionSession.prepare(
                    portableKey = acquired,
                    enableLocalRecoverySlot = output.enableLocalRecoverySlot,
                    payloadFormat = ReplayPayloadFormat.fromEncoding(config.encoding),
                ).getOrElse { return@withAcquiredPortableKey Result.failure(it) }
                val isPrivate = activityRef.get()
                    ?.let { ReplayFileNames.isAppPrivateStorage(it, output.directory) }
                Result.success(
                    RecordingDestination.Encrypted(
                        output = output,
                        session = session,
                        isAppPrivateStorage = isPrivate,
                    ),
                )
            }
        } catch (error: Exception) {
            Result.failure(
                when (error) {
                    is EnvelopeError -> error
                    is IllegalArgumentException ->
                        RecorderError.ValidationFailed(error.message ?: "Invalid encrypted output")
                    else -> EnvelopeError.EncryptionFailed(cause = error)
                },
            )
        }
    }

    /**
     * Tears down limit monitors/schedulers and terminates any active recording.
     * Call from Activity.onDestroy.
     *
     * - [RecorderState.Preparing]: cancels in-flight prepare; returns to prior Idle/Stopped.
     * - [RecorderState.Recording] / [RecorderState.Paused]: requests finalize (session stop +
     *   queue shutdown + writer exit); falls back to emergency teardown if stop is rejected
     *   or throws.
     * - [RecorderState.Finalizing]: leaves the in-flight writer finalize to complete cleanup.
     * - Idle/Stopped: only shuts down any leftover scheduler.
     */
    fun release() {
        if (!released.compareAndSet(false, true)) return

        val shouldFinalize: Boolean
        synchronized(lock) {
            startPrepareInFlight.set(false)
            activeStartGeneration = 0L
            limitMonitor?.cancel()
            limitMonitor = null
            shouldFinalize = when (stateValue) {
                RecorderState.Preparing -> {
                    stateValue = stateBeforePrepare
                    shutdownLimitSchedulerLocked()
                    false
                }
                RecorderState.Recording, RecorderState.Paused -> true
                RecorderState.Finalizing -> false
                RecorderState.Idle, RecorderState.Stopped -> {
                    shutdownLimitSchedulerLocked()
                    false
                }
            }
        }

        if (shouldFinalize) {
            try {
                val accepted = requestStop(RecordingStopReason.UserRequested) { result ->
                    result.onFailure { error ->
                        Log.w(TAG, "release finalize failed: ${error.message}", error)
                    }
                }
                if (accepted.isFailure) {
                    synchronized(lock) {
                        emergencyTeardownLocked()
                    }
                }
            } catch (error: Exception) {
                Log.e(TAG, "release stop threw", error)
                synchronized(lock) {
                    emergencyTeardownLocked()
                }
            }
        }
    }

    private fun claimStartPrepare(): Long? = synchronized(lock) {
        if (released.get()) return null
        when (stateValue) {
            RecorderState.Idle, RecorderState.Stopped -> Unit
            else -> return null
        }
        if (!startPrepareInFlight.compareAndSet(false, true)) return null
        stateBeforePrepare = stateValue
        stateValue = RecorderState.Preparing
        val token = startGeneration.incrementAndGet()
        activeStartGeneration = token
        token
    }

    private fun abandonStartPrepare(token: Long) = synchronized(lock) {
        if (activeStartGeneration != token) return
        startPrepareInFlight.set(false)
        activeStartGeneration = 0L
        if (stateValue == RecorderState.Preparing) {
            stateValue = stateBeforePrepare
        }
    }

    private fun awaitBeginRecordingOnMain(destination: RecordingDestination, token: Long): Result<Unit> {
        val box = AtomicReference<Result<Unit>>()
        val latch = CountDownLatch(1)
        val posted = mainHandler.post {
            try {
                box.set(synchronized(lock) { beginRecordingSafelyLocked(destination, token) })
            } finally {
                latch.countDown()
            }
        }
        if (!posted) {
            destination.destroySecrets()
            abandonStartPrepare(token)
            return Result.failure(RecorderError.WriteFailed("Cannot post start bind to main looper"))
        }
        val finished = latch.await(30, TimeUnit.SECONDS)
        if (!finished) {
            val cancelledBeforeCommit = synchronized(lock) {
                if (activeStartGeneration == token && stateValue == RecorderState.Preparing) {
                    destination.destroySecrets()
                    abandonStartPrepare(token)
                    true
                } else {
                    false
                }
            }
            if (cancelledBeforeCommit) {
                return Result.failure(
                    RecorderError.StorageCheckFailed("Timed out waiting for main-thread start bind"),
                )
            }
            if (released.get()) {
                return Result.failure(RecorderError.InvalidState(stateValue, "start"))
            }
            latch.await()
        }
        return box.get()
            ?: Result.failure(RecorderError.WriteFailed("Missing main-thread start result"))
    }

    /** Must be called with [lock] held. */
    private fun beginRecordingSafelyLocked(destination: RecordingDestination, token: Long): Result<Unit> {
        return try {
            val result = beginRecordingAfterPrepared(destination, token)
            if (result.isFailure) {
                // Always wipe secrets that were not successfully retained by a live session.
                // destroy() is idempotent if cleanupSession also runs.
                destination.destroySecrets()
                if (activeStartGeneration == token) {
                    emergencyTeardownLocked()
                }
            }
            result
        } catch (error: Exception) {
            destination.destroySecrets()
            if (activeStartGeneration == token) {
                emergencyTeardownLocked()
            }
            Result.failure(RecorderError.WriteFailed("start bind failed", error))
        }
    }

    private fun emergencyTeardownLocked() {
        startPrepareInFlight.set(false)
        activeStartGeneration = 0L
        limitMonitor?.cancel()
        limitMonitor = null
        try {
            stopAllWindowSessions()
        } catch (error: Exception) {
            Log.w(TAG, "emergency session stop failed", error)
        }
        primaryActivityWindowId = null
        invalidateWindowBindings()
        autoStopPosted.set(true)
        if (pendingFinalize == null) {
            if (stateValue == RecorderState.Recording ||
                stateValue == RecorderState.Paused ||
                stateValue == RecorderState.Preparing
            ) {
                stateValue = if (stateValue == RecorderState.Preparing) {
                    stateBeforePrepare
                } else {
                    RecorderState.Stopped
                }
            }
            queue?.requestShutdown()
        }
        shutdownLimitSchedulerLocked()
        // A failure before the writer thread starts has nobody left to perform cleanup.
        if (writerThread == null) {
            cleanupSession()
        }
    }

    private fun prepareOutputStorage(directory: File): Result<Unit> {
        if (!directory.exists() && !directory.mkdirs()) {
            return Result.failure(
                RecorderError.WriteFailed("Cannot create output directory: ${directory.absolutePath}"),
            )
        }
        val requiredAtStart = safeRequiredBytes(config.maxFileBytes, config.minFreeDiskBytes)
            ?: return Result.failure(
                RecorderError.InsufficientStorage(
                    requiredBytes = Long.MAX_VALUE,
                    availableBytes = null,
                ),
            )
        return requireUsableSpace(storageProbe, directory, requiredAtStart).map { }
    }

    private fun beginRecordingAfterPrepared(destination: RecordingDestination, token: Long): Result<Unit> {
        if (released.get()) {
            abandonStartPrepare(token)
            return Result.failure(RecorderError.InvalidState(stateValue, "start"))
        }
        if (activeStartGeneration != token || stateValue != RecorderState.Preparing) {
            return Result.failure(RecorderError.AlreadyStarted())
        }

        val activity = activityRef.get()
            ?: run {
                abandonStartPrepare(token)
                return Result.failure(RecorderError.NoActivity())
            }
        val window = activity.window
            ?: run {
                abandonStartPrepare(token)
                return Result.failure(RecorderError.NoActivity())
            }

        val jsonBudget = try {
            destination.jsonBudgetMaxFileBytes(config.maxFileBytes)
        } catch (error: Exception) {
            abandonStartPrepare(token)
            return Result.failure(RecorderError.EncryptionFailed(cause = error))
        }
        if (jsonBudget <= config.finalizationHeadroomBytes) {
            abandonStartPrepare(token)
            return Result.failure(
                RecorderError.EncryptionFailed("Envelope overhead leaves no room for replay content"),
            )
        }

        val recordingId = UUID.randomUUID().toString()
        val identityMap = ViewIdentityMap()
        val textPolicy = TextPrivacyPolicy(
            maskEditTextContent = config.maskEditTextContent,
            passwordPlaceholder = config.passwordPlaceholder,
        )
        val privacyMask = PrivacySanitizer(
            maskEditTextContent = config.maskEditTextContent,
            passwordPlaceholder = config.passwordPlaceholder,
            textPolicy = textPolicy,
        )
        val composeRegistry = ReplayComposeRegistry(
            identityMap = identityMap,
            textPolicy = textPolicy,
            onDirty = {
                // Wake OnPreDraw so Compose-only state changes are sampled.
                activityRef.get()?.window?.decorView?.postInvalidateOnAnimation()
            },
        )
        val capture = ViewTreeCapture(identityMap, privacyMask, composeRegistry).apply {
            imageObservationEnabled = config.effectiveImageMode != ReplayImageMode.OFF
            if (config.effectiveImageMode == ReplayImageMode.CAPTURE) imageBudget = ImageCaptureBudget()
        }
        val metrics = RecordingPerformanceMetrics(queueCapacity = config.queueCapacity)
        val queue = RecordingTaskQueue(
            capacity = config.queueCapacity,
            onSizeChanged = { metrics.noteQueueSize(it) },
        )
        val header = buildHeader(activity)
        val scratchOutput = createSinkOutput(destination)
        val sink: RecordingReplaySink = `fun`.abbas.replay.recorder.sink.LiveVisualProbe.wrap(when (config.encoding) {
            ReplayEncoding.VISUAL_V2 -> `fun`.abbas.replay.recorder.sink.VisualReplaySink(scratchOutput,jsonBudget,config.maxDurationMs)
            ReplayEncoding.JSON_V1 -> FileReplaySink(
                output = scratchOutput,
                maxFileBytes = jsonBudget,
                finalizationHeadroomBytes = config.finalizationHeadroomBytes,
                maxDurationMs = config.maxDurationMs,
            )
            ReplayEncoding.PROTOBUF_V1 -> ProtoReplaySink(
                output = scratchOutput,
                maxFileBytes = jsonBudget,
                finalizationHeadroomBytes = config.finalizationHeadroomBytes,
                maxDurationMs = config.maxDurationMs,
                runId = recordingId,
            )
        })
        sink.open(header)
        writerFailure.set(null)
        pendingFinalize = null
        autoStopPosted.set(false)

        this.recordingId = recordingId
        this.destination = destination
        this.startElapsedNanos = SystemClock.elapsedRealtimeNanos()
        this.queue = queue
        this.sink = sink
        this.identityMap = identityMap
        this.privacyMask = privacyMask
        this.capture = capture
        this.composeRegistry = composeRegistry
        this.metrics = metrics
        this.header = header

        writerThread = Thread(
            {
                runWriterLoop(queue, sink, metrics)
            },
            "replay-recorder-writer",
        ).also { it.start() }

        stateValue = RecorderState.Recording

        shutdownLimitSchedulerLocked()
        val scheduler = ExecutorLimitTaskScheduler()
        limitScheduler = scheduler
        val monitor = RecordingLimitMonitor(
            maxDurationMs = config.maxDurationMs,
            diskCheckIntervalMs = config.diskCheckIntervalMs,
            minFreeDiskBytes = config.minFreeDiskBytes,
            storageProbe = storageProbe,
            directory = { this.destination?.directory },
            estimatedDocumentBytes = { this.sink?.estimatedDocumentBytes ?: 0L },
            onLimit = { reason -> postAutoStop(reason) },
            scheduler = scheduler,
        )
        limitMonitor = monitor
        monitor.start()

        if (!enqueueEvent("recordingStarted", critical = true)) {
            abortForQueueOverflow()
            return Result.failure(RecorderError.QueueOverflow())
        }

        val bindResult = bindSession(activity, window, announce = true)
        if (bindResult.isFailure) {
            return bindResult
        }
        startPrepareInFlight.set(false)
        activeStartGeneration = 0L
        return Result.success(Unit)
    }

    private fun shutdownLimitSchedulerLocked() {
        limitScheduler?.shutdown()
        limitScheduler = null
    }

    /**
     * Rebinds capture to [activity]'s window after in-process navigation.
     * Emits activity/window change events and a critical Full Snapshot.
     */
    fun reattach(activity: Activity): Result<Unit> = synchronized(lock) {
        when (stateValue) {
            RecorderState.Recording, RecorderState.Paused -> Unit
            else -> return Result.failure(RecorderError.InvalidState(stateValue, "reattach"))
        }
        val window = activity.window
            ?: return Result.failure(RecorderError.NoActivity())
        activityRef = WeakReference(activity)
        // Reattach replaces the active Activity/window scene. Stop the old capture
        // sessions, but also tell the writer to remove them from the aggregated
        // scene; merely clearing the registry would leave them in Aggregator.lastKnown.
        val detachedWindowIds = windowSessions.ids()
        stopAllWindowSessions()
        windowSessions.clear { it.stop() }
        val detachTimestampMs = elapsedMs()
        detachedWindowIds.forEach { windowId ->
            queue?.offer(
                RecorderTask.WindowDetached(
                    timestampMs = detachTimestampMs,
                    windowId = windowId,
                    critical = true,
                ),
            )
        }
        invalidateWindowBindings()
        primaryActivityWindowId = null
        nextZIndex.set(0)
        return bindSession(activity, window, announce = true)
    }

    private fun bindSession(
        activity: Activity,
        window: android.view.Window,
        announce: Boolean,
    ): Result<Unit> {
        val identityMap = this.identityMap
            ?: return Result.failure(RecorderError.WriteFailed("Missing identity map"))
        val privacyMask = this.privacyMask
            ?: return Result.failure(RecorderError.WriteFailed("Missing privacy mask"))
        val capture = this.capture
            ?: return Result.failure(RecorderError.WriteFailed("Missing capture"))
        val queue = this.queue
            ?: return Result.failure(RecorderError.WriteFailed("Missing queue"))
        val metrics = this.metrics
        val composeRegistry = this.composeRegistry

        val descriptor = WindowDescriptor.forActivity(activity, nextWindowZIndex())
        val session = WindowCaptureSession(
            window = window,
            descriptor = descriptor,
            identityMap = identityMap,
            privacyMask = privacyMask,
            capture = capture,
            queue = queue,
            sampleIntervalMs = config.sampleIntervalMs,
            fullSnapshotIntervalMs = config.fullSnapshotIntervalMs,
            recordTouchCoordinates = config.recordTouchCoordinates,
            screenId = descriptor.name,
            isRecording = { stateValue == RecorderState.Recording },
            elapsedMs = ::elapsedMs,
            onCriticalRejected = { abortForQueueOverflow() },
            metrics = metrics,
            composeRegistry = composeRegistry,
            announceAttach = false,
        )
        primaryActivityWindowId = descriptor.id
        windowSessions.remove(descriptor.id)?.stop()
        windowSessions.put(descriptor.id, session)

        if (announce) {
            if (!enqueueEvent(
                    type = "activityChanged",
                    payload = JsonObject(
                        mapOf("activity" to JsonPrimitive(activity.javaClass.name)),
                    ),
                    critical = true,
                ) ||
                !enqueueEvent(
                    type = "windowChanged",
                    payload = JsonObject(
                        mapOf(
                            "screenId" to JsonPrimitive(descriptor.name),
                            "windowId" to JsonPrimitive(descriptor.id),
                        ),
                    ),
                    critical = true,
                )
            ) {
                abortForQueueOverflow()
                return Result.failure(RecorderError.QueueOverflow())
            }
        }
        session.start()
        return Result.success(Unit)
    }

    private fun bindRootSession(
        root: View,
        descriptor: WindowDescriptor,
        installRootTouchListener: Boolean = false,
    ): Result<Long> {
        val identityMap = this.identityMap ?: return Result.failure(RecorderError.WriteFailed("Missing identity map"))
        val privacyMask = this.privacyMask ?: return Result.failure(RecorderError.WriteFailed("Missing privacy mask"))
        val capture = this.capture ?: return Result.failure(RecorderError.WriteFailed("Missing capture"))
        val queue = this.queue ?: return Result.failure(RecorderError.WriteFailed("Missing queue"))
        val windowId = descriptor.id
        val generationHolder = java.util.concurrent.atomic.AtomicLong(0L)
        val popupSession = WindowCaptureSession(
            window = null,
            root = root,
            descriptor = descriptor,
            identityMap = identityMap,
            privacyMask = privacyMask,
            capture = capture,
            queue = queue,
            sampleIntervalMs = config.sampleIntervalMs,
            fullSnapshotIntervalMs = config.fullSnapshotIntervalMs,
            recordTouchCoordinates = config.recordTouchCoordinates,
            screenId = descriptor.name,
            isRecording = { stateValue == RecorderState.Recording },
            elapsedMs = ::elapsedMs,
            onCriticalRejected = { abortForQueueOverflow() },
            metrics = metrics,
            composeRegistry = composeRegistry,
            installRootTouchListener = installRootTouchListener,
            announceAttach = true,
            onRootDetached = {
                val generation = generationHolder.get()
                if (generation != 0L) {
                    schedulePopupAutoDetach(windowId, root, generation)
                }
            },
        )
        return Result.success(
            replaceAndStartSession(windowId, popupSession) { generationHolder.set(it) },
        )
    }

    private fun bindDialogSession(
        window: android.view.Window,
        descriptor: WindowDescriptor,
        dimAmountProvider: () -> Float = { 0f },
    ): Result<Long> {
        val identityMap = this.identityMap ?: return Result.failure(RecorderError.WriteFailed("Missing identity map"))
        val privacyMask = this.privacyMask ?: return Result.failure(RecorderError.WriteFailed("Missing privacy mask"))
        val capture = this.capture ?: return Result.failure(RecorderError.WriteFailed("Missing capture"))
        val queue = this.queue ?: return Result.failure(RecorderError.WriteFailed("Missing queue"))
        val windowId = descriptor.id
        // Dialog: no auto root-detach. Transient decor detach during config/transition
        // must not end the session; host should detach() from dismiss.
        val dialogSession = WindowCaptureSession(
            window = window,
            descriptor = descriptor,
            identityMap = identityMap,
            privacyMask = privacyMask,
            capture = capture,
            queue = queue,
            sampleIntervalMs = config.sampleIntervalMs,
            fullSnapshotIntervalMs = config.fullSnapshotIntervalMs,
            recordTouchCoordinates = config.recordTouchCoordinates,
            screenId = descriptor.name,
            isRecording = { stateValue == RecorderState.Recording },
            elapsedMs = ::elapsedMs,
            onCriticalRejected = { abortForQueueOverflow() },
            metrics = metrics,
            composeRegistry = composeRegistry,
            dimAmountProvider = dimAmountProvider,
            announceAttach = true,
            onRootDetached = null,
        )
        return Result.success(replaceAndStartSession(windowId, dialogSession))
    }

    override fun pause(): Result<Unit> = synchronized(lock) {
        if (stateValue != RecorderState.Recording) {
            return Result.failure(RecorderError.InvalidState(stateValue, "pause"))
        }
        stateValue = RecorderState.Paused
        if (!enqueueEvent("recordingPaused", critical = true)) {
            abortForQueueOverflow()
            return Result.failure(RecorderError.QueueOverflow())
        }
        Result.success(Unit)
    }

    override fun resume(): Result<Unit> = synchronized(lock) {
        if (stateValue != RecorderState.Paused) {
            return Result.failure(RecorderError.InvalidState(stateValue, "resume"))
        }
        stateValue = RecorderState.Recording
        if (!enqueueEvent("recordingResumed", critical = true)) {
            abortForQueueOverflow()
            return Result.failure(RecorderError.QueueOverflow())
        }
        if (primarySession()?.captureFullSnapshot(critical = true) == false) {
            abortForQueueOverflow()
            return Result.failure(RecorderError.QueueOverflow())
        }
        Result.success(Unit)
    }

    override fun stop(onComplete: (Result<ReplayFile>) -> Unit): Result<Unit> =
        requestStop(RecordingStopReason.UserRequested, onComplete)

    private fun requestStop(
        reason: RecordingStopReason,
        completion: (Result<ReplayFile>) -> Unit,
    ): Result<Unit> = synchronized(lock) {
        when (stateValue) {
            RecorderState.Recording, RecorderState.Paused -> Unit
            else -> return Result.failure(RecorderError.InvalidState(stateValue, "stop"))
        }
        if (pendingFinalize != null) {
            return Result.failure(RecorderError.InvalidState(stateValue, "stop"))
        }

        val destination = this.destination
            ?: return Result.failure(RecorderError.WriteFailed("Missing output"))
        val header = this.header
            ?: return Result.failure(RecorderError.WriteFailed("Missing header"))
        val queue = this.queue
            ?: return Result.failure(RecorderError.WriteFailed("Missing queue"))
        val recordingId = this.recordingId
            ?: return Result.failure(RecorderError.WriteFailed("Missing recording id"))

        limitMonitor?.cancel()
        limitMonitor = null
        autoStopPosted.set(true)

        val durationMs = elapsedMs()
        val finalizeStartedAtNs = SystemClock.elapsedRealtimeNanos()
        try {
            try {
                // Best-effort final snapshot via the queue. recordingStopped is appended on the
                // writer thread after drain so a full critical queue cannot drop the stop event.
                primarySession()?.captureFullSnapshot(critical = true)
            } catch (error: Exception) {
                Log.w(TAG, "final snapshot failed during stop", error)
            }
        } finally {
            try {
                stopAllWindowSessions()
            } catch (error: Exception) {
                Log.w(TAG, "session stop failed during stop", error)
                writerFailure.compareAndSet(null, error)
            } finally {
                primaryActivityWindowId = null
                invalidateWindowBindings()
            }
            stateValue = RecorderState.Finalizing
            pendingFinalize = PendingFinalize(
                destination = destination,
                header = header,
                recordingId = recordingId,
                durationMs = durationMs,
                finalizeStartedAtNs = finalizeStartedAtNs,
                stopReason = reason,
                onComplete = completion,
            )
            queue.requestShutdown()
        }
        Result.success(Unit)
    }

    private fun postAutoStop(reason: RecordingStopReason) {
        if (!autoStopPosted.compareAndSet(false, true)) return
        mainHandler.post {
            val accepted = requestStop(reason) { result ->
                listener.onAutoStopped(reason, result)
            }
            if (accepted.isFailure) {
                // User stop or abort already won; allow a later recording to auto-stop.
                autoStopPosted.set(false)
            }
        }
    }

    private fun runWriterLoop(
        queue: RecordingTaskQueue,
        sink: RecordingReplaySink,
        metrics: RecordingPerformanceMetrics,
    ) {
        val imageWriter = if (config.effectiveImageMode == ReplayImageMode.CAPTURE) {
            val useWebp = config.encoding == ReplayEncoding.VISUAL_V2 && !BuildConfig.VSC3_BASELINE_PNG
            ImageResourceWriter(sink, losslessWebp = useWebp)
        } else null
        var acceptedScene: List<ReplayWindowSnapshot>? = null
        val aggregator = SceneSnapshotAggregator(bucketMs = 16L) { timestampMs, windows, forceFull ->
            val diff = if (forceFull || config.encoding == ReplayEncoding.VISUAL_V2) null else acceptedScene?.let {
                imageOnlyWindowDiff(timestampMs, previous = it, current = windows)
            }
            if (appendSceneFrame(sink, metrics, timestampMs, windows, diff)) {
                `fun`.abbas.replay.recorder.sink.LiveVisualProbe.scene(sink, timestampMs, windows)
                if (imageWriter != null && config.encoding != ReplayEncoding.VISUAL_V2) acceptedScene = windows
            }
        }
        try {
            while (true) {
                val task = queue.poll(200)
                if (task == null) {
                    if (queue.isShutdownRequested()) {
                        break
                    }
                    continue
                }
                replayTrace("Replay.writerTask") { applyTask(sink, aggregator, task, metrics, imageWriter) }
            }
        } catch (error: Exception) {
            writerFailure.compareAndSet(null, error)
            sink.markFailed(error.message ?: "Writer loop failed", error)
        } finally {
            aggregator.flush()
            val pending = synchronized(lock) { pendingFinalize }
            if (pending != null) {
                ensureStopEvent(sink, pending)
            }
            completeFinalize(queue, sink, metrics)
        }
    }

    private fun ensureStopEvent(
        sink: RecordingReplaySink,
        pending: PendingFinalize,
    ) {
        val result = sink.ensureRecordingStopped(
            reason = pending.stopReason,
            timestampMs = pending.durationMs,
        )
        if (result is BudgetAppendResult.WouldExceed) {
            sink.markFailed(
                RecorderError.FileSizeLimitReached(
                    maxFileBytes = config.maxFileBytes,
                    estimatedBytes = result.currentBytes,
                ).message ?: "Replay file size limit reached",
            )
        }
    }

    private fun applyTask(
        sink: RecordingReplaySink,
        aggregator: SceneSnapshotAggregator,
        task: RecorderTask,
        metrics: RecordingPerformanceMetrics,
        imageWriter: ImageResourceWriter?,
    ) {
        val observation = when (task) {
            is RecorderTask.FullSnapshot -> task.tree to task.timestampMs
            is RecorderTask.WindowAttached -> task.tree to task.timestampMs
            else -> null
        }
        val observedTree = observation?.first
        observedTree?.images?.changes?.forEach { change ->
            applyTask(sink, aggregator, RecorderTask.Event(
                type = "imageAppearanceChanged",
                timestampMs = observation.second,
                payload = JsonObject(mapOf(
                    "windowId" to JsonPrimitive(observedTree.windowId ?: observedTree.screenId ?: "activity"),
                    "nodeId" to JsonPrimitive(change.nodeId),
                    "change" to JsonPrimitive(change.kind),
                )),
                critical = false,
            ), metrics, imageWriter)
        }
        when (task) {
            is RecorderTask.ImageUpdate -> {
                task.images.samples.forEach { sample -> checkNotNull(imageWriter).write(sample) }
                val id = task.tree.windowId ?: task.tree.screenId ?: "activity"
                // A dropped/replaced full snapshot must never be resurrected by an image task.
                if (aggregator.isCurrentSource(id, task.tree)) {
                    aggregator.acceptIfChanged(task.tree.toWindowSnapshot(), task.timestampMs)
                }
            }
            is RecorderTask.FullSnapshot -> {
                val images = task.tree.images
                images?.samples?.forEach { sample ->
                    checkNotNull(imageWriter).write(sample)
                }
                val snapshot = task.tree.toWindowSnapshot()
                if (images?.polling == true && !task.critical) {
                    aggregator.acceptIfChanged(snapshot, task.timestampMs, source = task.tree)
                } else {
                    aggregator.accept(snapshot, task.timestampMs, requireFull = task.critical, source = task.tree)
                }
            }

            is RecorderTask.WindowAttached -> {
                aggregator.onAttach(task.tree.toWindowSnapshot(), task.timestampMs, source = task.tree)
                metrics.noteFullSnapshot()
            }

            is RecorderTask.WindowDetached -> {
                aggregator.onDetach(task.windowId, task.timestampMs)
            }

            is RecorderTask.Event -> {
                // Flush pending scene before lifecycle events so timestamps stay ordered.
                if (task.critical) {
                    aggregator.flush()
                }
                val reserveHeadroom = task.type != "recordingStopped"
                val result = sink.tryAddEvent(
                    type = task.type,
                    timestampMs = task.timestampMs,
                    payload = task.payload,
                    reserveHeadroom = reserveHeadroom,
                )
                if (result is BudgetAppendResult.WouldExceed) {
                    if (task.type == "recordingStopped") {
                        sink.markFailed(
                            RecorderError.FileSizeLimitReached(
                                maxFileBytes = config.maxFileBytes,
                                estimatedBytes = result.currentBytes,
                            ).message ?: "Replay file size limit reached",
                        )
                    } else {
                        postAutoStop(RecordingStopReason.FileSizeLimit)
                    }
                }
            }
        }
    }

    private fun appendSceneFrame(
        sink: RecordingReplaySink,
        metrics: RecordingPerformanceMetrics,
        timestampMs: Long,
        windows: List<ReplayWindowSnapshot>,
        diff: WindowDiffFrame?,
    ): Boolean {
        val hadFullSnapshot = sink.hasFullSnapshot
        val result = if (diff == null) {
            sink.tryAddSceneSnapshot(timestampMs, windows, reserveHeadroom = true)
        } else {
            sink.tryAddWindowDiff(diff)
        }
        if (result is BudgetAppendResult.Accepted && sink.failure == null) {
            if (diff == null) metrics.noteFullSnapshot()
            return true
        }
        if (result is BudgetAppendResult.WouldExceed) {
            if (!hadFullSnapshot) {
                sink.markFailed(
                    RecorderError.FileSizeLimitReached(
                        maxFileBytes = config.maxFileBytes,
                        estimatedBytes = result.candidateBytes.coerceAtLeast(result.currentBytes),
                    ).message ?: "Replay file size limit reached",
                )
            }
            postAutoStop(RecordingStopReason.FileSizeLimit)
        }
        return false
    }

    private fun CapturedTree.toWindowSnapshot(): ReplayWindowSnapshot {
        val base = resolvedSnapshot ?: ReplayWindowSnapshot(
            id = windowId ?: screenId ?: "activity",
            name = windowName ?: screenId ?: windowId ?: "activity",
            windowType = windowType,
            zIndex = zIndex,
            visible = visible,
            left = left,
            top = top,
            right = right,
            bottom = bottom,
            dimAmount = dimAmount,
            nodes = nodes,
        )
        val references = images?.references.orEmpty()
        val indices = imageNodeIndices ?: buildMap {
            nodes.forEachIndexed { index, node -> if (node.id in references) put(node.id, index) }
        }.also { imageNodeIndices = it }
        var changed: MutableList<`fun`.abbas.replay.recorder.writer.model.ReplayNode>? = null
        val revision = `fun`.abbas.replay.recorder.api.ReplayPrivacy.revision()
        for ((id, index) in indices) {
            val reference = references[id]
            val resource = reference?.takeIf { it.privacyRevision == revision }?.resourceId
            val node = base.nodes[index]
            if (node.resourceId != resource) {
                if (changed == null) changed = base.nodes.toMutableList()
                changed[index] = node.copy(resourceId = resource)
            }
        }
        return (changed?.let { base.copy(nodes = it) } ?: base).also { resolvedSnapshot = it }
    }

    private fun completeFinalize(
        queue: RecordingTaskQueue,
        sink: RecordingReplaySink,
        metrics: RecordingPerformanceMetrics,
    ) {
        val pending = synchronized(lock) { pendingFinalize }
        if (pending == null) {
            synchronized(lock) {
                sink.discardWorkDir()
                cleanupSession()
                if (stateValue == RecorderState.Finalizing) {
                    stateValue = RecorderState.Stopped
                }
            }
            return
        }

        val result = try {
            val writerError = writerFailure.get()
            when {
                writerError != null ->
                    Result.failure(
                        RecorderError.WriteFailed(writerError.message ?: "Writer failed", writerError),
                    )

                sink.failure != null -> {
                    val failure = sink.failure!!
                    val message = failure.message
                    Result.failure(
                        if (message.contains("file size limit", ignoreCase = true)) {
                            RecorderError.FileSizeLimitReached(
                                maxFileBytes = config.maxFileBytes,
                                estimatedBytes = sink.estimatedDocumentBytes,
                            )
                        } else {
                            RecorderError.WriteFailed(message, failure.cause)
                        },
                    )
                }

                else -> {
                    metrics.noteBeforeFinalize()
                    when (val sinkResult = sink.close(pending.stopReason)) {
                        is SinkResult.Failure -> {
                            val message = sinkResult.failure.message
                            Result.failure(
                                if (!sinkResult.hasFullSnapshot ||
                                    message.contains("file size limit", ignoreCase = true) ||
                                    message.contains("no Full Snapshot", ignoreCase = true)
                                ) {
                                    RecorderError.FileSizeLimitReached(
                                        maxFileBytes = config.maxFileBytes,
                                        estimatedBytes = sinkResult.estimatedDocumentBytes,
                                    )
                                } else {
                                    RecorderError.WriteFailed(message, sinkResult.failure.cause)
                                },
                            )
                        }
                        is SinkResult.Success -> {
                            writeStagedWithDiskCheck(
                                staged = sinkResult.stagedFile,
                                bytesWritten = sinkResult.bytesWritten,
                                destination = pending.destination,
                                stopReason = pending.stopReason,
                            ).map { file ->
                                sink.discardWorkDir()
                                metrics.mergeQueuePeak(queue.peak)
                                metrics.mergeRejectedCriticalCount(queue.rejectedCriticalCount)
                                metrics.setFinalizeTimeMs(
                                    ((SystemClock.elapsedRealtimeNanos() - pending.finalizeStartedAtNs) / 1_000_000L)
                                        .coerceAtLeast(0L),
                                )
                                val protection = when (pending.destination) {
                                    is RecordingDestination.Encrypted -> ReplayProtection.EncryptedPortable
                                    is RecordingDestination.Plaintext -> ReplayProtection.Plaintext
                                }
                                val isPrivate = (pending.destination as? RecordingDestination.Encrypted)
                                    ?.isAppPrivateStorage
                                ReplayFile(
                                    recordingId = pending.recordingId,
                                    file = file,
                                    durationMs = pending.durationMs,
                                    frameCount = sinkResult.frameCount,
                                    eventCount = sinkResult.eventCount,
                                    droppedSampleCount = queue.droppedSampleCount,
                                    performance = metrics.buildSummary(),
                                    stopReason = pending.stopReason,
                                    protection = protection,
                                    isAppPrivateStorage = isPrivate,
                                )
                            }
                        }
                    }
                }
            }
        } catch (error: Exception) {
            Result.failure(RecorderError.WriteFailed("Finalize failed", error))
        }

        if (result.isFailure) {
            // Keep segment dir for recovery diagnostics on failure; still try to clean soft state.
        }

        synchronized(lock) {
            cleanupSession()
            stateValue = RecorderState.Stopped
        }
        pending.onComplete(result)
    }

    private fun writeStagedWithDiskCheck(
        staged: java.io.File,
        bytesWritten: Long,
        destination: RecordingDestination,
        stopReason: RecordingStopReason,
    ): Result<java.io.File> {
        val projectedBytes = when (destination) {
            is RecordingDestination.Plaintext -> bytesWritten
            is RecordingDestination.Encrypted ->
                destination.session.projectedEnvelopeBytes(bytesWritten)
        }
        // Low-disk emergency stop: still try to write if the file itself fits.
        // Other paths keep minFreeDiskBytes as a post-write reserve.
        val required = if (stopReason == RecordingStopReason.LowDiskSpace) {
            projectedBytes
        } else {
            safeRequiredBytes(projectedBytes, config.minFreeDiskBytes)
                ?: return Result.failure(
                    RecorderError.InsufficientStorage(
                        requiredBytes = Long.MAX_VALUE,
                        availableBytes = null,
                    ),
                )
        }
        requireUsableSpace(storageProbe, destination.directory, required).getOrElse {
            return Result.failure(it)
        }
        return when (destination) {
            is RecordingDestination.Plaintext ->
                AtomicReplayFileWriter(config.maxFileBytes)
                    .promoteStaged(staged, destination.output)
            is RecordingDestination.Encrypted -> {
                // Stream encrypt staged payload (JSON or Protobuf) — no full-file ByteArray load.
                ReplayEnvelopeWriter(config.maxFileBytes)
                    .write(
                        stagedPayload = staged,
                        output = destination.output,
                        session = destination.session,
                    )
                    .fold(
                        onSuccess = { encrypted ->
                            PlaintextStagedCleanup.deleteOrFail(staged).fold(
                                onSuccess = { Result.success(encrypted) },
                                onFailure = { Result.failure(it) },
                            )
                        },
                        onFailure = { encryptError ->
                            val mapped = mapEnvelopeError(encryptError)
                            PlaintextStagedCleanup.deleteOrFail(staged).fold(
                                onSuccess = { Result.failure(mapped) },
                                onFailure = { deleteError ->
                                    Result.failure(
                                        RecorderError.IntegrityFailed(
                                            "Encryption failed and plaintext staged could not be deleted: ${staged.absolutePath}",
                                            deleteError,
                                        ),
                                    )
                                },
                            )
                        },
                    )
            }
        }
    }

    private fun validateEncodingOutput(output: ReplayOutput): Result<Unit> {
        return when (config.encoding) {
            ReplayEncoding.VISUAL_V2 -> if(output.isVisual) Result.success(Unit) else Result.failure(RecorderError.WriteFailed("VISUAL_V2 requires .replay.vsc"))
            ReplayEncoding.JSON_V1 -> {
                if (output.isProtobuf || output.isVisual) {
                    Result.failure(
                        RecorderError.WriteFailed(
                            "JSON_V1 encoding requires a .replay output, got ${output.fileName}",
                        ),
                    )
                } else {
                    Result.success(Unit)
                }
            }
            ReplayEncoding.PROTOBUF_V1 -> {
                if (!output.isProtobuf) {
                    Result.failure(
                        RecorderError.WriteFailed(
                            "PROTOBUF_V1 encoding requires a .replay.pb output, got ${output.fileName}",
                        ),
                    )
                } else {
                    Result.success(Unit)
                }
            }
        }
    }

    private fun createSinkOutput(destination: RecordingDestination): ReplayOutput {
        return when (config.encoding) {
            ReplayEncoding.VISUAL_V2 -> (destination as? RecordingDestination.Plaintext)?.output ?: error("VISUAL_V2 supports plaintext output only")
            ReplayEncoding.JSON_V1 -> segmentScratchOutput(destination)
            ReplayEncoding.PROTOBUF_V1 -> when (destination) {
                is RecordingDestination.Plaintext -> destination.output
                is RecordingDestination.Encrypted -> protobufScratchOutput(destination)
            }
        }
    }

    private fun enqueueEvent(
        type: String,
        payload: JsonElement? = null,
        critical: Boolean = true,
    ): Boolean {
        val queue = queue ?: return false
        return when (
            queue.offer(
                RecorderTask.Event(
                    type = type,
                    timestampMs = elapsedMs(),
                    payload = payload,
                    critical = critical,
                ),
            )
        ) {
            OfferResult.Accepted -> true
            OfferResult.DroppedSample -> true
            OfferResult.RejectedCritical -> {
                metrics?.noteRejectedCritical()
                false
            }
        }
    }

    private fun abortForQueueOverflow() = synchronized(lock) {
        limitMonitor?.cancel()
        limitMonitor = null
        shutdownLimitSchedulerLocked()
        autoStopPosted.set(true)
        writerFailure.compareAndSet(null, RecorderError.QueueOverflow())
        sink?.markFailed("Critical recorder task rejected: queue full")
        metrics?.noteRejectedCritical()
        if (stateValue == RecorderState.Recording ||
            stateValue == RecorderState.Paused ||
            stateValue == RecorderState.Preparing
        ) {
            stateValue = RecorderState.Stopped
            stopAllWindowSessions()
            primaryActivityWindowId = null
            invalidateWindowBindings()
            queue?.requestShutdown()
        }
    }

    private fun primarySession(): WindowCaptureSession? {
        val id = primaryActivityWindowId ?: return windowSessions.values().firstOrNull()
        return windowSessions.get(id) ?: windowSessions.values().firstOrNull()
    }

    private fun elapsedMs(): Long {
        val deltaNanos = SystemClock.elapsedRealtimeNanos() - startElapsedNanos
        return (deltaNanos / 1_000_000L).coerceAtLeast(0L).coerceAtMost(config.maxDurationMs)
    }

    private fun buildHeader(activity: Activity): ReplayHeader {
        val metrics = activity.resources.displayMetrics
        val orientation = when (activity.resources.configuration.orientation) {
            Configuration.ORIENTATION_LANDSCAPE -> "landscape"
            else -> "portrait"
        }
        return ReplayHeader(
            createdAtMs = System.currentTimeMillis().coerceAtLeast(0L),
            screenWidthPx = metrics.widthPixels.coerceAtLeast(1),
            screenHeightPx = metrics.heightPixels.coerceAtLeast(1),
            density = metrics.density.toDouble().let { if (it.isFinite() && it > 0) it else 1.0 },
            orientation = orientation,
            recorderVersion = config.recorderVersion,
        )
    }

    private fun cleanupSession() {
        limitMonitor?.cancel()
        limitMonitor = null
        shutdownLimitSchedulerLocked()
        stopAllWindowSessions()
        windowSessions.clear()
        primaryActivityWindowId = null
        invalidateWindowBindings()
        nextZIndex.set(0)
        queue?.clear()
        queue = null
        sink = null
        identityMap?.clear()
        identityMap = null
        privacyMask = null
        composeRegistry?.clear()
        composeRegistry = null
        capture = null
        writerThread = null
        pendingFinalize = null
        metrics = null
        destination?.destroySecrets()
        destination = null
        header = null
        recordingId = null
    }

    private fun segmentScratchOutput(destination: RecordingDestination): ReplayOutput {
        return when (destination) {
            is RecordingDestination.Plaintext -> destination.output
            is RecordingDestination.Encrypted -> {
                val encName = destination.output.fileName
                val plainName = when {
                    encName.endsWith(".replay.enc") -> encName.removeSuffix(".enc")
                    else -> "session.replay"
                }
                ReplayOutput(
                    directory = destination.directory,
                    fileName = plainName,
                    stagingSuffix = ReplayOutput.PAYLOAD_STAGE_SUFFIX,
                )
            }
        }
    }

    private fun protobufScratchOutput(destination: RecordingDestination.Encrypted): ReplayOutput {
        val encName = destination.output.fileName
        val plainName = when {
            encName.endsWith(".replay.pb.enc") -> encName.removeSuffix(".enc")
            encName.endsWith(".replay.enc") -> {
                val base = encName.removeSuffix(".enc")
                when {
                    base.endsWith(".replay.pb") -> base
                    base.endsWith(".replay") -> base.removeSuffix(".replay") + ".replay.pb"
                    else -> "session.replay.pb"
                }
            }
            else -> "session.replay.pb"
        }
        return ReplayOutput(
            directory = destination.directory,
            fileName = plainName,
            stagingSuffix = ReplayOutput.PAYLOAD_STAGE_SUFFIX,
        )
    }

    private data class PendingFinalize(
        val destination: RecordingDestination,
        val header: ReplayHeader,
        val recordingId: String,
        val durationMs: Long,
        val finalizeStartedAtNs: Long,
        val stopReason: RecordingStopReason,
        val onComplete: (Result<ReplayFile>) -> Unit,
    )

    companion object {
        private const val TAG = "ReplayRecorder"
    }
}
