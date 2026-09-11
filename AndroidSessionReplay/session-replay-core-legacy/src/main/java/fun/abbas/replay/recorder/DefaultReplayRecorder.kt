package `fun`.abbas.replay.recorder

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewTreeObserver
import `fun`.abbas.replay.recorder.api.RecorderError
import `fun`.abbas.replay.recorder.api.RecorderState
import `fun`.abbas.replay.recorder.api.RecordingStopReason
import `fun`.abbas.replay.recorder.api.ReplayFile
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.api.ReplayProtection
import `fun`.abbas.replay.recorder.api.ReplayRecorder
import `fun`.abbas.replay.recorder.api.ReplayRecorderConfig
import `fun`.abbas.replay.recorder.api.ReplayRecorderListener
import `fun`.abbas.replay.recorder.capture.PrivacySanitizer
import `fun`.abbas.replay.recorder.capture.TextPrivacyPolicy
import `fun`.abbas.replay.recorder.capture.ViewIdentityMap
import `fun`.abbas.replay.recorder.capture.ViewTreeCapture
import `fun`.abbas.replay.recorder.capture.WindowCaptureSession
import `fun`.abbas.replay.recorder.internal.AndroidReplayStorageProbe
import `fun`.abbas.replay.recorder.internal.ExecutorLimitTaskScheduler
import `fun`.abbas.replay.recorder.internal.OfferResult
import `fun`.abbas.replay.recorder.internal.RecorderTask
import `fun`.abbas.replay.recorder.internal.RecordingLimitMonitor
import `fun`.abbas.replay.recorder.internal.RecordingPerformanceMetrics
import `fun`.abbas.replay.recorder.internal.RecordingTaskQueue
import `fun`.abbas.replay.recorder.internal.ReplayStorageProbe
import `fun`.abbas.replay.recorder.internal.requireUsableSpace
import `fun`.abbas.replay.recorder.internal.safeRequiredBytes
import `fun`.abbas.replay.recorder.sink.FileReplaySink
import `fun`.abbas.replay.recorder.sink.SinkResult
import `fun`.abbas.replay.recorder.writer.AtomicReplayFileWriter
import `fun`.abbas.replay.recorder.writer.BudgetAppendResult
import `fun`.abbas.replay.recorder.writer.PendingReplayRecovery
import `fun`.abbas.replay.recorder.writer.RecordingDestination
import `fun`.abbas.replay.recorder.writer.PendingReplayResult
import `fun`.abbas.replay.recorder.writer.ReplayFileIntegrityChecker
import `fun`.abbas.replay.recorder.writer.model.ReplayHeader
import `fun`.abbas.replay.recorder.writer.safeRecoverPending
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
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
    /** Shared by sync [start] and async [start] pending-layout waits. */
    private val initialLayoutWaitTimeoutMs: Long = INITIAL_LAYOUT_WAIT_TIMEOUT_MS,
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
    private var sink: FileReplaySink? = null
    private var session: WindowCaptureSession? = null
    private var identityMap: ViewIdentityMap? = null
    private var privacyMask: PrivacySanitizer? = null
    private var capture: ViewTreeCapture? = null
    private var writerThread: Thread? = null
    private var pendingFinalize: PendingFinalize? = null
    private var metrics: RecordingPerformanceMetrics? = null
    private var limitMonitor: RecordingLimitMonitor? = null
    private val writerFailure = AtomicReference<Throwable?>(null)

    /** Temporary OnPreDraw wait before opening the sink with a real decor viewport. */
    private var pendingLayoutListener: ViewTreeObserver.OnPreDrawListener? = null
    private var pendingLayoutDecor: View? = null
    private var pendingLayoutTimeout: Runnable? = null
    private var pendingStartCallback: ((Result<Unit>) -> Unit)? = null


    /**
     * Synchronously scans [directory] for leftover `*.replay.tmp` and recovers valid files.
     * Prefer [scheduleRecoverPending] from app init so recording start is not blocked.
     */
    fun recoverPending(directory: File): List<PendingReplayResult> {
        return PendingReplayRecovery(ReplayFileIntegrityChecker(config.maxFileBytes), config.maxFileBytes)
            .recover(directory)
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
                    synchronized(lock) {
                        scheduleOrBeginRecordingLocked(destination, token) { result ->
                            onComplete(result)
                        }
                    }
                }
            },
            "replay-start-prepare",
        ).start()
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
            cancelPendingLayoutWaitLocked(
                Result.failure(RecorderError.InvalidState(stateValue, "release")),
            )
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
        cancelPendingLayoutWaitLocked(
            Result.failure(RecorderError.AlreadyStarted()),
        )
        stateBeforePrepare = stateValue
        stateValue = RecorderState.Preparing
        val token = startGeneration.incrementAndGet()
        activeStartGeneration = token
        token
    }

    private fun abandonStartPrepare(token: Long) = synchronized(lock) {
        if (activeStartGeneration != token) return
        cancelPendingLayoutWaitLocked(
            Result.failure(RecorderError.InvalidState(stateValue, "start")),
        )
        startPrepareInFlight.set(false)
        activeStartGeneration = 0L
        if (stateValue == RecorderState.Preparing) {
            stateValue = stateBeforePrepare
        }
    }

    private fun awaitBeginRecordingOnMain(destination: RecordingDestination, token: Long): Result<Unit> {
        val box = AtomicReference<Result<Unit>>()
        val latch = CountDownLatch(1)
        val completed = AtomicBoolean(false)
        fun complete(result: Result<Unit>) {
            if (completed.compareAndSet(false, true)) {
                box.set(result)
                latch.countDown()
            }
        }
        val posted = mainHandler.post {
            try {
                synchronized(lock) {
                    scheduleOrBeginRecordingLocked(destination, token, ::complete)
                }
            } catch (error: Exception) {
                destination.destroySecrets()
                abandonStartPrepare(token)
                complete(Result.failure(RecorderError.WriteFailed("start bind failed", error)))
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
                    cancelPendingLayoutWaitLocked(
                        Result.failure(RecorderError.WriteFailed("Timed out waiting for initial layout")),
                    )
                    abandonStartPrepare(token)
                    true
                } else {
                    false
                }
            }
            if (cancelledBeforeCommit) {
                complete(Result.failure(RecorderError.WriteFailed("Timed out waiting for initial layout")))
            } else if (released.get()) {
                complete(Result.failure(RecorderError.InvalidState(stateValue, "start")))
            } else {
                // Bind may still be finishing on main; wait without a second timeout.
                latch.await()
            }
        }
        return box.get()
            ?: Result.failure(RecorderError.WriteFailed("Missing main-thread start result"))
    }

    /**
     * Waits for a non-zero decor viewport before opening the sink / writing header.
     * Must be called with [lock] held on the main thread.
     */
    private fun scheduleOrBeginRecordingLocked(
        destination: RecordingDestination,
        token: Long,
        onComplete: (Result<Unit>) -> Unit,
    ) {
        if (released.get() || activeStartGeneration != token || stateValue != RecorderState.Preparing) {
            destination.destroySecrets()
            onComplete(Result.failure(RecorderError.AlreadyStarted()))
            return
        }
        val activity = activityRef.get()
        if (activity == null) {
            abandonStartPrepare(token)
            destination.destroySecrets()
            onComplete(Result.failure(RecorderError.NoActivity()))
            return
        }
        val window = activity.window
        if (window == null) {
            abandonStartPrepare(token)
            destination.destroySecrets()
            onComplete(Result.failure(RecorderError.NoActivity()))
            return
        }
        val decorView = window.decorView
        if (decorView.width > 0 && decorView.height > 0) {
            onComplete(beginRecordingSafelyLocked(destination, token))
            return
        }

        cancelPendingLayoutWaitLocked(null)
        pendingStartCallback = onComplete
        val listener = object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                synchronized(lock) {
                    if (pendingLayoutListener !== this) return true
                    if (decorView.width <= 0 || decorView.height <= 0) return true
                    clearPendingLayoutWaitLocked()
                    val callback = pendingStartCallback
                    pendingStartCallback = null
                    if (callback == null) return true
                    if (released.get() || activeStartGeneration != token || stateValue != RecorderState.Preparing) {
                        destination.destroySecrets()
                        callback(Result.failure(RecorderError.InvalidState(stateValue, "start")))
                        return true
                    }
                    callback(beginRecordingSafelyLocked(destination, token))
                }
                return true
            }
        }
        pendingLayoutListener = listener
        pendingLayoutDecor = decorView
        decorView.viewTreeObserver.addOnPreDrawListener(listener)
        val timeout = object : Runnable {
            override fun run() {
                var callback: ((Result<Unit>) -> Unit)? = null
                synchronized(lock) {
                    if (pendingLayoutTimeout !== this) return
                    if (pendingLayoutListener == null) return
                    if (released.get() || activeStartGeneration != token || stateValue != RecorderState.Preparing) {
                        clearPendingLayoutWaitLocked()
                        pendingStartCallback = null
                        return
                    }
                    destination.destroySecrets()
                    // Take callback first, clear wait, then revert Preparing → Idle/Stopped
                    // before the failure is delivered so callers can read a stable state
                    // and retry start immediately.
                    callback = pendingStartCallback
                    pendingStartCallback = null
                    clearPendingLayoutWaitLocked()
                    abandonStartPrepare(token)
                }
                val toNotify = callback ?: return
                val failure = Result.failure<Unit>(
                    RecorderError.WriteFailed("Timed out waiting for initial layout"),
                )
                mainHandler.post { toNotify.invoke(failure) }
            }
        }
        pendingLayoutTimeout = timeout
        mainHandler.postDelayed(timeout, initialLayoutWaitTimeoutMs.coerceAtLeast(1L))
    }

    private fun clearPendingLayoutWaitLocked() {
        val timeout = pendingLayoutTimeout
        pendingLayoutTimeout = null
        if (timeout != null) {
            mainHandler.removeCallbacks(timeout)
        }
        val listener = pendingLayoutListener
        val decor = pendingLayoutDecor
        pendingLayoutListener = null
        pendingLayoutDecor = null
        if (listener != null && decor != null) {
            try {
                val observer = decor.viewTreeObserver
                if (observer.isAlive) {
                    observer.removeOnPreDrawListener(listener)
                }
            } catch (error: Exception) {
                Log.w(TAG, "Failed to remove pending layout listener", error)
            }
        }
    }

    /** Clears layout wait and optionally delivers [result] to the pending start callback. */
    private fun cancelPendingLayoutWaitLocked(result: Result<Unit>?) {
        clearPendingLayoutWaitLocked()
        val callback = pendingStartCallback
        pendingStartCallback = null
        if (result != null) {
            callback?.invoke(result)
        }
    }

    /** Must be called with [lock] held. */
    private fun beginRecordingSafelyLocked(destination: RecordingDestination, token: Long): Result<Unit> {
        return try {
            val result = beginRecordingWithViewport(destination, token)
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
        cancelPendingLayoutWaitLocked(
            Result.failure(RecorderError.InvalidState(stateValue, "start")),
        )
        startPrepareInFlight.set(false)
        activeStartGeneration = 0L
        limitMonitor?.cancel()
        limitMonitor = null
        try {
            session?.stop()
        } catch (error: Exception) {
            Log.w(TAG, "emergency session stop failed", error)
        }
        session = null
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

    private fun beginRecordingWithViewport(destination: RecordingDestination, token: Long): Result<Unit> {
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
        val decorView = window.decorView
        if (decorView.width <= 0 || decorView.height <= 0) {
            abandonStartPrepare(token)
            return Result.failure(RecorderError.WriteFailed("Activity decorView has no layout size"))
        }

        val jsonBudget = destination.jsonBudgetMaxFileBytes(config.maxFileBytes)
        if (jsonBudget <= config.finalizationHeadroomBytes) {
            abandonStartPrepare(token)
            return Result.failure(
                RecorderError.ValidationFailed("maxFileBytes leaves no room for replay content"),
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
        val capture = ViewTreeCapture(identityMap, privacyMask)
        val metrics = RecordingPerformanceMetrics(queueCapacity = config.queueCapacity)
        val queue = RecordingTaskQueue(
            capacity = config.queueCapacity,
            onSizeChanged = { metrics.noteQueueSize(it) },
        )
        val header = buildHeader(activity, decorView)
        val scratchOutput = segmentScratchOutput(destination)
        val sink = FileReplaySink(
            output = scratchOutput,
            maxFileBytes = jsonBudget,
            finalizationHeadroomBytes = config.finalizationHeadroomBytes,
            maxDurationMs = config.maxDurationMs,
        )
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
        session?.stop()
        session = null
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

        val screenId = activity.javaClass.simpleName
        val session = WindowCaptureSession(
            window = window,
            identityMap = identityMap,
            privacyMask = privacyMask,
            capture = capture,
            queue = queue,
            sampleIntervalMs = config.sampleIntervalMs,
            fullSnapshotIntervalMs = config.fullSnapshotIntervalMs,
            recordTouchCoordinates = config.recordTouchCoordinates,
            screenId = screenId,
            isRecording = { stateValue == RecorderState.Recording },
            elapsedMs = ::elapsedMs,
            onCriticalRejected = { abortForQueueOverflow() },
            metrics = metrics,
        )
        this.session = session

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
                        mapOf("screenId" to JsonPrimitive(screenId)),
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
        if (session?.captureFullSnapshot(critical = true) == false) {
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
                session?.captureFullSnapshot(critical = true)
            } catch (error: Exception) {
                Log.w(TAG, "final snapshot failed during stop", error)
            }
        } finally {
            try {
                session?.stop()
            } catch (error: Exception) {
                Log.w(TAG, "session stop failed during stop", error)
                writerFailure.compareAndSet(null, error)
            } finally {
                session = null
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
        sink: FileReplaySink,
        metrics: RecordingPerformanceMetrics,
    ) {
        try {
            while (true) {
                val task = queue.poll(200)
                if (task == null) {
                    if (queue.isShutdownRequested()) {
                        val remaining = ArrayList<RecorderTask>()
                        queue.drainTo(remaining)
                        applyTasks(sink, remaining, metrics)
                        break
                    }
                    continue
                }
                applyTask(sink, task, metrics)
            }
        } catch (error: Exception) {
            writerFailure.compareAndSet(null, error)
            sink.markFailed(error.message ?: "Writer loop failed", error)
        } finally {
            val pending = synchronized(lock) { pendingFinalize }
            if (pending != null) {
                ensureStopEvent(sink, pending)
            }
            completeFinalize(queue, sink, metrics)
        }
    }

    private fun ensureStopEvent(
        sink: FileReplaySink,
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

    private fun applyTasks(
        sink: FileReplaySink,
        tasks: List<RecorderTask>,
        metrics: RecordingPerformanceMetrics,
    ) {
        for (task in tasks) {
            applyTask(sink, task, metrics)
        }
    }

    private fun applyTask(
        sink: FileReplaySink,
        task: RecorderTask,
        metrics: RecordingPerformanceMetrics,
    ) {
        when (task) {
            is RecorderTask.FullSnapshot -> {
                val hadFullSnapshot = sink.hasFullSnapshot
                val result = sink.tryAddFullSnapshot(
                    timestampMs = task.timestampMs,
                    screenId = task.tree.screenId,
                    nodes = task.tree.nodes,
                    reserveHeadroom = true,
                )
                if (result is BudgetAppendResult.Accepted) {
                    metrics.noteFullSnapshot()
                } else if (result is BudgetAppendResult.WouldExceed) {
                    if (!hadFullSnapshot) {
                        // Required first Full Snapshot cannot fit: fail hard, do not publish
                        // an empty-frames document that would only contain events.
                        sink.markFailed(
                            RecorderError.FileSizeLimitReached(
                                maxFileBytes = config.maxFileBytes,
                                estimatedBytes = result.candidateBytes.coerceAtLeast(result.currentBytes),
                            ).message ?: "Replay file size limit reached",
                        )
                    }
                    postAutoStop(RecordingStopReason.FileSizeLimit)
                }
            }

            is RecorderTask.Event -> {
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

    private fun completeFinalize(
        queue: RecordingTaskQueue,
        sink: FileReplaySink,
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
                                stagedJson = sinkResult.stagedJsonFile,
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
                                ReplayFile(
                                    recordingId = pending.recordingId,
                                    file = file,
                                    durationMs = pending.durationMs,
                                    frameCount = sinkResult.frameCount,
                                    eventCount = sinkResult.eventCount,
                                    droppedSampleCount = queue.droppedSampleCount,
                                    performance = metrics.buildSummary(),
                                    stopReason = pending.stopReason,
                                    protection = ReplayProtection.Plaintext,
                                    isAppPrivateStorage = null,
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
        stagedJson: java.io.File,
        bytesWritten: Long,
        destination: RecordingDestination,
        stopReason: RecordingStopReason,
    ): Result<java.io.File> {
        val projectedBytes = bytesWritten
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
                    .promoteStagedJson(stagedJson, destination.output)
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
            session?.stop()
            session = null
            queue?.requestShutdown()
        }
    }

    private fun elapsedMs(): Long {
        val deltaNanos = SystemClock.elapsedRealtimeNanos() - startElapsedNanos
        return (deltaNanos / 1_000_000L).coerceAtLeast(0L).coerceAtMost(config.maxDurationMs)
    }

    private fun buildHeader(
        activity: Activity,
        decorView: View,
    ): ReplayHeader {
        val metrics = activity.resources.displayMetrics
        return ReplayHeader(
            createdAtMs = System.currentTimeMillis().coerceAtLeast(0L),
            screenWidthPx = decorView.width.coerceAtLeast(1),
            screenHeightPx = decorView.height.coerceAtLeast(1),
            density = metrics.density.toDouble()
                .takeIf { it.isFinite() && it > 0.0 } ?: 1.0,
            orientation = if (decorView.width >= decorView.height) {
                "landscape"
            } else {
                "portrait"
            },
            recorderVersion = config.recorderVersion,
        )
    }

    private fun cleanupSession() {
        limitMonitor?.cancel()
        limitMonitor = null
        shutdownLimitSchedulerLocked()
        session?.stop()
        session = null
        queue?.clear()
        queue = null
        sink = null
        identityMap?.clear()
        identityMap = null
        privacyMask = null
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
        }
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
        internal const val INITIAL_LAYOUT_WAIT_TIMEOUT_MS = 30_000L
    }
}
