package `fun`.abbas.replay.recorder.capture

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.Window
import androidx.recyclerview.widget.RecyclerView
import `fun`.abbas.replay.recorder.capture.compose.ReplayComposeRegistry
import `fun`.abbas.replay.recorder.internal.OfferResult
import `fun`.abbas.replay.recorder.internal.RecorderTask
import `fun`.abbas.replay.recorder.internal.RecordingPerformanceMetrics
import `fun`.abbas.replay.recorder.internal.RecordingTaskQueue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.abs

/**
 * Registers OnPreDraw + touch/scroll listeners for a single Window.
 */
class WindowCaptureSession(
    private val window: Window,
    private val identityMap: ViewIdentityMap,
    private val privacyMask: PrivacySanitizer,
    private val capture: ViewTreeCapture,
    private val queue: RecordingTaskQueue,
    private val sampleIntervalMs: Long,
    private val fullSnapshotIntervalMs: Long,
    private val recordTouchCoordinates: Boolean,
    @Volatile private var screenId: String,
    private val isRecording: () -> Boolean,
    private val elapsedMs: () -> Long,
    private val onCriticalRejected: () -> Unit,
    private val metrics: RecordingPerformanceMetrics? = null,
    private val composeRegistry: ReplayComposeRegistry? = null,
) {
    private val decorView: View = window.decorView
    private var lastSignature: Long? = null
    private var lastSampleMs: Long = Long.MIN_VALUE / 2
    private var lastFullSnapshotMs: Long = Long.MIN_VALUE / 2
    private var lastTouchX: Float = 0f
    private var lastTouchY: Float = 0f
    private var scrolling = false
    private var originalCallback: Window.Callback? = null

    private val preDrawListener = ViewTreeObserver.OnPreDrawListener {
        onPreDraw()
        true
    }

    private val scrollListeners = ArrayList<Pair<RecyclerView, RecyclerView.OnScrollListener>>()

    fun start() {
        decorView.viewTreeObserver.addOnPreDrawListener(preDrawListener)
        originalCallback = window.callback
        val wrapped = originalCallback
        if (wrapped != null) {
            window.callback = object : Window.Callback by wrapped {
                override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                    if (isRecording()) {
                        handleTouch(event)
                    }
                    return wrapped.dispatchTouchEvent(event)
                }
            }
        }
        attachScrollListeners(decorView)
        captureFullSnapshot(critical = true)
    }

    fun stop() {
        val observer = decorView.viewTreeObserver
        if (observer.isAlive) {
            observer.removeOnPreDrawListener(preDrawListener)
        }
        originalCallback?.let { window.callback = it }
        originalCallback = null
        for ((recycler, listener) in scrollListeners) {
            recycler.removeOnScrollListener(listener)
        }
        scrollListeners.clear()
    }

    /** Updates logical screen id for subsequent captures (page / Activity switches). */
    fun updateScreenId(nextScreenId: String) {
        screenId = nextScreenId
    }

    /**
     * @return false if a critical snapshot could not be enqueued
     */
    fun captureFullSnapshot(critical: Boolean): Boolean {
        if (!isRecording() && !critical) return true
        val timestampMs = elapsedMs()
        val tree = timedCapture()
        lastSignature = timedSignature()
        lastFullSnapshotMs = timestampMs
        lastSampleMs = timestampMs
        return offerTask(
            RecorderTask.FullSnapshot(
                timestampMs = timestampMs,
                tree = tree,
                critical = critical,
            ),
        )
    }

    private fun onPreDraw() {
        if (!isRecording()) return
        val preDrawStartNs = SystemClock.elapsedRealtimeNanos()
        try {
            val now = elapsedMs()
            if (now - lastSampleMs < sampleIntervalMs) return

            val signature = timedSignature()
            val periodicDue = now - lastFullSnapshotMs >= fullSnapshotIntervalMs
            val changed = lastSignature == null || signature != lastSignature
            if (!changed && !periodicDue) return

            lastSampleMs = now
            lastSignature = signature
            val tree = timedCapture()
            if (periodicDue) {
                lastFullSnapshotMs = now
            }
            offerTask(
                RecorderTask.FullSnapshot(
                    timestampMs = now,
                    tree = tree,
                    critical = periodicDue,
                ),
            )
        } finally {
            metrics?.preDraw?.record(SystemClock.elapsedRealtimeNanos() - preDrawStartNs)
        }
    }

    private fun timedSignature(): Long {
        val startNs = SystemClock.elapsedRealtimeNanos()
        val signature = ViewTreeSignature.compute(decorView, privacyMask, composeRegistry)
        metrics?.signature?.record(SystemClock.elapsedRealtimeNanos() - startNs)
        return signature
    }

    private fun timedCapture(): CapturedTree {
        val startNs = SystemClock.elapsedRealtimeNanos()
        val tree = capture.capture(decorView, screenId)
        metrics?.capture?.record(SystemClock.elapsedRealtimeNanos() - startNs)
        return tree
    }

    private fun handleTouch(event: MotionEvent) {
        val now = elapsedMs()
        val payload = if (recordTouchCoordinates) {
            JsonObject(
                mapOf(
                    "x" to JsonPrimitive(event.rawX.toDouble()),
                    "y" to JsonPrimitive(event.rawY.toDouble()),
                ),
            )
        } else {
            null
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchX = event.rawX
                lastTouchY = event.rawY
                scrolling = false
                offerTask(
                    RecorderTask.Event(
                        type = "touchDown",
                        timestampMs = now,
                        payload = payload,
                        critical = false,
                    ),
                )
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = abs(event.rawX - lastTouchX)
                val dy = abs(event.rawY - lastTouchY)
                if (!scrolling && (dx > 20f || dy > 20f)) {
                    scrolling = true
                    offerTask(
                        RecorderTask.Event(
                            type = "scroll",
                            timestampMs = now,
                            payload = payload,
                            critical = false,
                        ),
                    )
                }
            }

            MotionEvent.ACTION_UP -> {
                offerTask(
                    RecorderTask.Event(
                        type = "touchUp",
                        timestampMs = now,
                        payload = payload,
                        critical = false,
                    ),
                )
                if (!scrolling) {
                    offerTask(
                        RecorderTask.Event(
                            type = "click",
                            timestampMs = now,
                            payload = payload,
                            critical = false,
                        ),
                    )
                }
            }
        }
    }

    private fun attachScrollListeners(root: View) {
        if (root is RecyclerView) {
            val listener = object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    if (!isRecording()) return
                    if (dx == 0 && dy == 0) return
                    val payload = if (recordTouchCoordinates) {
                        JsonObject(
                            mapOf(
                                "dx" to JsonPrimitive(dx),
                                "dy" to JsonPrimitive(dy),
                            ),
                        )
                    } else {
                        null
                    }
                    offerTask(
                        RecorderTask.Event(
                            type = "scroll",
                            timestampMs = elapsedMs(),
                            payload = payload,
                            critical = false,
                        ),
                    )
                }
            }
            root.addOnScrollListener(listener)
            scrollListeners += root to listener
        }
        if (root is android.view.ViewGroup) {
            for (i in 0 until root.childCount) {
                attachScrollListeners(root.getChildAt(i))
            }
        }
    }

    private fun offerTask(task: RecorderTask): Boolean {
        return when (queue.offer(task)) {
            OfferResult.Accepted, OfferResult.DroppedSample -> true
            OfferResult.RejectedCritical -> {
                metrics?.noteRejectedCritical()
                onCriticalRejected()
                false
            }
        }
    }
}
