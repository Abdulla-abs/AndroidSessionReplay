package `fun`.abbas.replay.recorder.capture

import `fun`.abbas.replay.recorder.api.replayTrace
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager
import `fun`.abbas.replay.recorder.capture.image.CapturedImages
import `fun`.abbas.replay.recorder.capture.image.ImageCapture
import `fun`.abbas.replay.recorder.capture.image.ImageReference
import `fun`.abbas.replay.recorder.core.BuildConfig
import androidx.recyclerview.widget.RecyclerView
import `fun`.abbas.replay.recorder.capture.compose.ReplayComposeRegistry
import `fun`.abbas.replay.recorder.internal.OfferResult
import `fun`.abbas.replay.recorder.internal.RecorderTask
import `fun`.abbas.replay.recorder.internal.RecordingPerformanceMetrics
import `fun`.abbas.replay.recorder.internal.RecordingTaskQueue
import `fun`.abbas.replay.recorder.internal.WindowDescriptor
import `fun`.abbas.replay.recorder.internal.wireName
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.lang.ref.WeakReference
import kotlin.math.abs

/**
 * Registers OnPreDraw + touch/scroll listeners for a single Window.
 */
class WindowCaptureSession(
    private val window: Window?,
    private val root: View? = null,
    private val descriptor: WindowDescriptor,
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
    private val installRootTouchListener: Boolean = false,
    private val dimAmountProvider: () -> Float = { 0f },
    private val announceAttach: Boolean = false,
    /** Best-effort cleanup when Popup root leaves the window (host forgot detach). */
    private val onRootDetached: (() -> Unit)? = null,
) {
    val windowId: String get() = descriptor.id

    private val decorView: View = root ?: requireNotNull(window) { "window or root is required" }.decorView
    private var lastSignature: Long? = null
    private var lastSampleMs: Long = Long.MIN_VALUE / 2
    private var lastFullSnapshotMs: Long = Long.MIN_VALUE / 2
    private var lastTouchX: Float = 0f
    private var lastTouchY: Float = 0f
    private var scrolling = false
    private var originalCallback: Window.Callback? = null
    /** The Callback instance this session installed; used to avoid restoring over a newer owner. */
    private var installedCallback: Window.Callback? = null
    private var rootTouchInstalled = false
    private var stopped = false
    private val imageCapture = if (capture.imageObservationEnabled && window != null) ImageCapture(capture.imageBudget) else null
    private val imageHandler = imageCapture?.let { Handler(Looper.getMainLooper()) }
    private val validateImageWindow = imageCapture?.let {
        val session = WeakReference(this)
        val validate: () -> Boolean = { session.get()?.canCaptureImages() == true }
        validate
    }
    private var lastImagePollMs = Long.MIN_VALUE / 2
    private var nextImagePollMs = Long.MAX_VALUE
    private var latestTree: CapturedTree? = null
    private val imagePoll = Runnable {
        nextImagePollMs = Long.MAX_VALUE
        if (!stopped && isRecording()) {
            lastImagePollMs = SystemClock.uptimeMillis()
            if (canCaptureImages()) {
                // Keep the existing periodic checkpoint even when a static window has no pre-draw.
                if (elapsedMs() - lastFullSnapshotMs >= fullSnapshotIntervalMs) {
                    captureFullSnapshot(critical = true)
                }
                val tree = latestTree
                val references = tree?.images?.references
                if (tree != null && references != null) {
                    val images = replayTrace("Replay.imagePoll") {
                        checkNotNull(imageCapture).poll(decorView, references, elapsedMs, checkNotNull(validateImageWindow))
                    }
                    if (images.sceneChanged) {
                        // Actual drawable/privacy changes need a new scene; ordinary image polling does not.
                        val updated = timedCapture(pollImages = true)
                        val timestamp = updated.images?.samples?.firstOrNull()?.capturedAtMs ?: elapsedMs()
                        offerTask(RecorderTask.FullSnapshot(timestamp, updated, critical = false))
                    } else if (images.samples.isNotEmpty()) {
                        offerTask(RecorderTask.ImageUpdate(images.samples.first().capturedAtMs, tree, images))
                    }
                }
            } else {
                imageCapture?.stop()
            }
            scheduleImagePoll(active = false)
        }
    }

    private fun canCaptureImages(): Boolean =
        !stopped && isRecording() && decorView.isAttachedToWindow &&
            decorView.windowVisibility == View.VISIBLE &&
            window != null && window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE == 0

    private fun scheduleImagePoll(active: Boolean) {
        val handler = imageHandler ?: return
        val now = SystemClock.uptimeMillis()
        val pendingIntervalMs = if (BuildConfig.VSC3_BASELINE_PNG) sampleIntervalMs else 50L
        val whenMs = if (imageCapture?.hasPendingImages() == true) maxOf(now, lastImagePollMs + pendingIntervalMs) else if (active) maxOf(now, lastImagePollMs + 250L) else now + 1_000L
        if (whenMs >= nextImagePollMs) return
        nextImagePollMs = whenMs
        handler.removeCallbacks(imagePoll)
        handler.postAtTime(imagePoll, whenMs)
    }

    private val preDrawListener = ViewTreeObserver.OnPreDrawListener {
        onPreDraw()
        true
    }

    private val attachStateListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = Unit

        override fun onViewDetachedFromWindow(v: View) {
            if (stopped) return
            onRootDetached?.invoke()
        }
    }

    private val scrollListeners = ArrayList<Pair<RecyclerView, RecyclerView.OnScrollListener>>()

    fun start() {
        decorView.viewTreeObserver.addOnPreDrawListener(preDrawListener)
        window?.let { currentWindow ->
            originalCallback = currentWindow.callback
            val wrapped = originalCallback
            if (wrapped != null) {
                val installed = object : Window.Callback by wrapped {
                    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                        if (isRecording()) {
                            handleTouch(event)
                        }
                        return wrapped.dispatchTouchEvent(event)
                    }
                }
                currentWindow.callback = installed
                installedCallback = installed
            }
        }
        if (window == null && installRootTouchListener) {
            // PopupWindow has no Window.Callback. Install a non-consuming listener so
            // the host still receives the event while replay records it.
            decorView.setOnTouchListener { _, event ->
                if (isRecording()) handleTouch(event)
                false
            }
            rootTouchInstalled = true
        }
        if (onRootDetached != null) {
            decorView.addOnAttachStateChangeListener(attachStateListener)
        }
        attachScrollListeners(decorView)
        if (announceAttach) {
            captureAndAnnounceAttach()
        } else {
            captureFullSnapshot(critical = true)
        }
        scheduleImagePoll(active = true)
        // PopupWindow content views can still be zero-sized immediately after
        // showAsDropDown/showAtLocation. A 0x0 view may also skip draw/preDraw,
        // so keep posting a few critical captures until bounds become non-zero.
        if (root != null) {
            scheduleDeferredBoundsCapture(remainingAttempts = 5)
        }
    }

    private fun scheduleDeferredBoundsCapture(remainingAttempts: Int) {
        if (remainingAttempts <= 0) return
        decorView.post {
            if (stopped || !isRecording()) return@post
            captureFullSnapshot(critical = true)
            if (decorView.width <= 0 || decorView.height <= 0) {
                scheduleDeferredBoundsCapture(remainingAttempts - 1)
            }
        }
    }

    fun stop() {
        if (stopped) return
        stopped = true
        imageHandler?.removeCallbacks(imagePoll)
        imageCapture?.stop()
        latestTree = null
        val observer = decorView.viewTreeObserver
        if (observer.isAlive) {
            observer.removeOnPreDrawListener(preDrawListener)
        }
        if (onRootDetached != null) {
            decorView.removeOnAttachStateChangeListener(attachStateListener)
        }
        // Only restore when we still own the Window.Callback; a newer session may
        // already have replaced us (rebind / recreate).
        val currentWindow = window
        val installed = installedCallback
        if (currentWindow != null && installed != null && currentWindow.callback === installed) {
            originalCallback?.let { currentWindow.callback = it }
        }
        installedCallback = null
        originalCallback = null
        if (rootTouchInstalled) {
            // Do not retain the session through a listener after Popup dismissal.
            decorView.setOnTouchListener(null)
            rootTouchInstalled = false
        }
        for ((recycler, listener) in scrollListeners) {
            recycler.removeOnScrollListener(listener)
        }
        scrollListeners.clear()
    }

    /** Updates logical screen id for subsequent captures (page / Activity switches). */
    fun updateScreenId(nextScreenId: String) {
        screenId = nextScreenId
    }

    /** For PopupWindow hosts that forward touch events without installing a listener. */
    fun onRootTouch(event: MotionEvent) {
        if (isRecording()) handleTouch(event)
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

    private fun captureAndAnnounceAttach(): Boolean {
        val timestampMs = elapsedMs()
        val tree = timedCapture()
        lastSignature = timedSignature()
        lastFullSnapshotMs = timestampMs
        lastSampleMs = timestampMs
        return offerTask(
            RecorderTask.WindowAttached(
                timestampMs = timestampMs,
                tree = tree,
                critical = true,
            ),
        )
    }

    private fun onPreDraw() {
        if (!isRecording()) return
        scheduleImagePoll(active = true)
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

    private fun timedSignature(): Long = replayTrace("Replay.signature") {
        val startNs = SystemClock.elapsedRealtimeNanos()
        val signature = ViewTreeSignature.compute(decorView, privacyMask, composeRegistry)
        metrics?.signature?.record(SystemClock.elapsedRealtimeNanos() - startNs)
        signature
    }

    private fun timedCapture(pollImages: Boolean = false): CapturedTree = replayTrace("Replay.tree") {
        val startNs = SystemClock.elapsedRealtimeNanos()
        val location = IntArray(2)
        decorView.getLocationOnScreen(location)
        val images = imageCapture?.takeIf { canCaptureImages() }
        val references = images?.let { HashMap<Long, ImageReference>() }
        val base = if (images != null && references != null) {
            capture.capture(decorView, screenId) { view, id -> images.observe(view, id, references) }
        } else {
            imageCapture?.stop()
            capture.capture(decorView, screenId)
        }
        val tree = base.copy(
            windowId = descriptor.id,
            windowName = descriptor.name,
            windowType = descriptor.type.wireName(),
            zIndex = descriptor.zIndex,
            visible = decorView.isShown,
            left = location[0].toDouble(),
            top = location[1].toDouble(),
            right = (location[0] + decorView.width).toDouble(),
            bottom = (location[1] + decorView.height).toDouble(),
            dimAmount = dimAmountProvider().toDouble().coerceIn(0.0, 1.0),
        )
        if (images != null && references != null) {
            tree.images = images.finish(
                decorView, references, pollImages, elapsedMs, checkNotNull(validateImageWindow),
            )
        } else if (pollImages) {
            tree.images = CapturedImages(emptyMap(), samples = emptyList(), polling = true)
        }
        metrics?.capture?.record(SystemClock.elapsedRealtimeNanos() - startNs)
        latestTree = tree
        tree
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
