package `fun`.abbas.replay.recorder

import android.app.Activity
import android.content.res.Configuration
import android.os.SystemClock
import android.util.Log
import `fun`.abbas.replay.recorder.api.RecorderError
import `fun`.abbas.replay.recorder.api.RecorderState
import `fun`.abbas.replay.recorder.api.ReplayFile
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.api.ReplayRecorder
import `fun`.abbas.replay.recorder.api.ReplayRecorderConfig
import `fun`.abbas.replay.recorder.capture.PrivacyMask
import `fun`.abbas.replay.recorder.capture.ViewIdentityMap
import `fun`.abbas.replay.recorder.capture.ViewTreeCapture
import `fun`.abbas.replay.recorder.capture.WindowCaptureSession
import `fun`.abbas.replay.recorder.internal.OfferResult
import `fun`.abbas.replay.recorder.internal.RecorderTask
import `fun`.abbas.replay.recorder.internal.RecordingPerformanceMetrics
import `fun`.abbas.replay.recorder.internal.RecordingTaskQueue
import `fun`.abbas.replay.recorder.writer.AtomicReplayFileWriter
import `fun`.abbas.replay.recorder.writer.PendingReplayRecovery
import `fun`.abbas.replay.recorder.writer.PendingReplayResult
import `fun`.abbas.replay.recorder.writer.RecordingSessionBuffer
import `fun`.abbas.replay.recorder.writer.ReplayFileIntegrityChecker
import `fun`.abbas.replay.recorder.writer.TimelineNormalizer
import `fun`.abbas.replay.recorder.writer.model.ReplayHeader
import `fun`.abbas.replay.recorder.writer.safeRecoverPending
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/**
 * MVP recorder for Activity Windows.
 * Supports [reattach] when navigation moves to another in-process Activity so Full Snapshots
 * continue with the new window and `screenId`.
 *
 * Main thread: sampling / signature / View property capture / stop acceptance.
 * Writer thread: timeline normalize, document buffer, validate, JSON encode, atomic file write.
 */
class DefaultReplayRecorder(
    activity: Activity,
    private val config: ReplayRecorderConfig = ReplayRecorderConfig(),
) : ReplayRecorder {
    private var activityRef = WeakReference(activity)
    private val lock = Any()

    @Volatile
    private var stateValue: RecorderState = RecorderState.Idle
    override val state: RecorderState get() = stateValue

    private var recordingId: String? = null
    private var output: ReplayOutput? = null
    private var startElapsedNanos: Long = 0L
    private var header: ReplayHeader? = null
    private var queue: RecordingTaskQueue? = null
    private var buffer: RecordingSessionBuffer? = null
    private var session: WindowCaptureSession? = null
    private var identityMap: ViewIdentityMap? = null
    private var privacyMask: PrivacyMask? = null
    private var capture: ViewTreeCapture? = null
    private var writerThread: Thread? = null
    private var pendingFinalize: PendingFinalize? = null
    private var metrics: RecordingPerformanceMetrics? = null
    private val writerFailure = AtomicReference<Throwable?>(null)

    /**
     * Synchronously scans [directory] for leftover `*.replay.tmp` and recovers valid files.
     * Prefer [scheduleRecoverPending] from app init so recording start is not blocked.
     */
    fun recoverPending(directory: File): List<PendingReplayResult> {
        return PendingReplayRecovery(ReplayFileIntegrityChecker(config.maxFileBytes))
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

    override fun start(output: ReplayOutput): Result<Unit> = synchronized(lock) {
        when (stateValue) {
            RecorderState.Idle, RecorderState.Stopped -> Unit
            RecorderState.Recording, RecorderState.Paused ->
                return Result.failure(RecorderError.AlreadyStarted())
        }

        val activity = activityRef.get()
            ?: return Result.failure(RecorderError.NoActivity())
        val window = activity.window
            ?: return Result.failure(RecorderError.NoActivity())

        val recordingId = UUID.randomUUID().toString()
        val identityMap = ViewIdentityMap()
        val privacyMask = PrivacyMask(
            maskEditTextContent = config.maskEditTextContent,
            passwordPlaceholder = config.passwordPlaceholder,
        )
        val capture = ViewTreeCapture(identityMap, privacyMask)
        val metrics = RecordingPerformanceMetrics(queueCapacity = config.queueCapacity)
        val queue = RecordingTaskQueue(
            capacity = config.queueCapacity,
            onSizeChanged = { metrics.noteQueueSize(it) },
        )
        val buffer = RecordingSessionBuffer(TimelineNormalizer(config.maxDurationMs))
        writerFailure.set(null)
        pendingFinalize = null

        this.recordingId = recordingId
        this.output = output
        this.startElapsedNanos = SystemClock.elapsedRealtimeNanos()
        this.queue = queue
        this.buffer = buffer
        this.identityMap = identityMap
        this.privacyMask = privacyMask
        this.capture = capture
        this.metrics = metrics
        this.header = buildHeader(activity)

        writerThread = Thread(
            {
                runWriterLoop(queue, buffer, metrics)
            },
            "replay-recorder-writer",
        ).also { it.start() }

        stateValue = RecorderState.Recording

        if (!enqueueEvent("recordingStarted", critical = true)) {
            abortForQueueOverflow()
            return Result.failure(RecorderError.QueueOverflow())
        }

        val bindResult = bindSession(activity, window, announce = true)
        if (bindResult.isFailure) {
            return bindResult
        }
        Result.success(Unit)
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
        // First start also announces recordingStarted before bindSession historically —
        // keep recordingStarted only on initial start.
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

    override fun stop(onComplete: (Result<ReplayFile>) -> Unit): Result<Unit> = synchronized(lock) {
        when (stateValue) {
            RecorderState.Recording, RecorderState.Paused -> Unit
            else -> return Result.failure(RecorderError.InvalidState(stateValue, "stop"))
        }
        if (pendingFinalize != null) {
            return Result.failure(RecorderError.InvalidState(stateValue, "stop"))
        }

        val output = this.output
            ?: return Result.failure(RecorderError.WriteFailed("Missing output"))
        val header = this.header
            ?: return Result.failure(RecorderError.WriteFailed("Missing header"))
        val queue = this.queue
            ?: return Result.failure(RecorderError.WriteFailed("Missing queue"))
        val recordingId = this.recordingId
            ?: return Result.failure(RecorderError.WriteFailed("Missing recording id"))

        val durationMs = elapsedMs()
        val finalizeStartedAtNs = SystemClock.elapsedRealtimeNanos()
        try {
            session?.captureFullSnapshot(critical = true)
            enqueueEvent("recordingStopped", critical = true)
        } finally {
            session?.stop()
            session = null
            stateValue = RecorderState.Stopped
            pendingFinalize = PendingFinalize(
                output = output,
                header = header,
                recordingId = recordingId,
                durationMs = durationMs,
                finalizeStartedAtNs = finalizeStartedAtNs,
                onComplete = onComplete,
            )
            queue.requestShutdown()
        }
        Result.success(Unit)
    }

    private fun runWriterLoop(
        queue: RecordingTaskQueue,
        buffer: RecordingSessionBuffer,
        metrics: RecordingPerformanceMetrics,
    ) {
        try {
            while (true) {
                val task = queue.poll(200)
                if (task == null) {
                    if (queue.isShutdownRequested()) {
                        val remaining = ArrayList<RecorderTask>()
                        queue.drainTo(remaining)
                        applyTasks(buffer, remaining, metrics)
                        break
                    }
                    continue
                }
                applyTask(buffer, task, metrics)
            }
        } catch (error: Exception) {
            writerFailure.compareAndSet(null, error)
            buffer.markFailed(error.message ?: "Writer loop failed", error)
        } finally {
            completeFinalize(queue, buffer, metrics)
        }
    }

    private fun applyTasks(
        buffer: RecordingSessionBuffer,
        tasks: List<RecorderTask>,
        metrics: RecordingPerformanceMetrics,
    ) {
        for (task in tasks) {
            applyTask(buffer, task, metrics)
        }
    }

    private fun applyTask(
        buffer: RecordingSessionBuffer,
        task: RecorderTask,
        metrics: RecordingPerformanceMetrics,
    ) {
        when (task) {
            is RecorderTask.FullSnapshot -> {
                buffer.addFullSnapshot(
                    timestampMs = task.timestampMs,
                    screenId = task.tree.screenId,
                    nodes = task.tree.nodes,
                )
                metrics.noteFullSnapshot()
            }

            is RecorderTask.Event -> buffer.addEvent(task.type, task.timestampMs, task.payload)
        }
    }

    private fun completeFinalize(
        queue: RecordingTaskQueue,
        buffer: RecordingSessionBuffer,
        metrics: RecordingPerformanceMetrics,
    ) {
        val pending = synchronized(lock) { pendingFinalize }
        if (pending == null) {
            synchronized(lock) { cleanupSession() }
            return
        }

        val result = try {
            val writerError = writerFailure.get()
            when {
                writerError != null ->
                    Result.failure(
                        RecorderError.WriteFailed(writerError.message ?: "Writer failed", writerError),
                    )

                buffer.failure != null ->
                    Result.failure(
                        RecorderError.WriteFailed(buffer.failure!!.message, buffer.failure!!.cause),
                    )

                else -> {
                    val document = buffer.buildDocument(pending.header)
                    AtomicReplayFileWriter(config.maxFileBytes).write(document, pending.output).map { file ->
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
                            frameCount = buffer.frameCount,
                            eventCount = buffer.eventCount,
                            droppedSampleCount = queue.droppedSampleCount,
                            performance = metrics.buildSummary(),
                        )
                    }
                }
            }
        } catch (error: Exception) {
            Result.failure(RecorderError.WriteFailed("Finalize failed", error))
        }

        synchronized(lock) {
            cleanupSession()
        }
        pending.onComplete(result)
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
        writerFailure.compareAndSet(null, RecorderError.QueueOverflow())
        buffer?.markFailed("Critical recorder task rejected: queue full")
        metrics?.noteRejectedCritical()
        if (stateValue == RecorderState.Recording || stateValue == RecorderState.Paused) {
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
        session?.stop()
        session = null
        queue?.clear()
        queue = null
        buffer?.clear()
        buffer = null
        identityMap?.clear()
        identityMap = null
        privacyMask = null
        capture = null
        writerThread = null
        pendingFinalize = null
        metrics = null
        output = null
        header = null
        recordingId = null
    }

    private data class PendingFinalize(
        val output: ReplayOutput,
        val header: ReplayHeader,
        val recordingId: String,
        val durationMs: Long,
        val finalizeStartedAtNs: Long,
        val onComplete: (Result<ReplayFile>) -> Unit,
    )

    companion object {
        private const val TAG = "ReplayRecorder"
    }
}
