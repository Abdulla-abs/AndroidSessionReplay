package `fun`.abbas.replay.sdk

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Window
import android.widget.PopupWindow
import `fun`.abbas.replay.format.VisualCompletion
import `fun`.abbas.replay.format.VisualEndReason
import `fun`.abbas.replay.format.VisualEncryptionProvider
import `fun`.abbas.replay.format.VisualFileLimit
import `fun`.abbas.replay.format.VisualFormatRevision
import `fun`.abbas.replay.format.VisualRecordingWriter
import `fun`.abbas.replay.format.VisualSceneLimit
import `fun`.abbas.replay.format.UnsupportedVisualReplay
import `fun`.abbas.replay.recorder.api.ReplayProtection
import `fun`.abbas.replay.recorder.api.ReplayPrivacy
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference
import java.util.ArrayDeque

object VisualReplay {
    fun supportsEncryption(provider: VisualEncryptionProvider?): Boolean =
        Build.VERSION.SDK_INT >= 24 && provider?.isSupported() == true

    /** Starts a session on the main thread. Its terminal callback also runs on the main thread. */
    fun start(
        context: Context,
        config: VisualReplayConfig = VisualReplayConfig(),
        onFinished: (VisualRecordingResult) -> Unit,
    ): VisualStartResult {
        requireMainThread()
        if (config.protection == ReplayProtection.EncryptedPortable &&
            !supportsEncryption(config.encryption)) return VisualStartResult.Unsupported
        return VisualStartResult.Started(VisualRecording(context.applicationContext, config, onFinished))
    }

    /** Call off the main thread. Scans only pending VSC3 files in this directory. */
    fun recoverPending(directory: File, encryption: VisualEncryptionProvider? = null): List<VisualRecoveryResult> {
        if (encryption != null && !supportsEncryption(encryption)) {
            throw UnsupportedVisualReplay("Encrypted VSC3 recovery requires a supported provider on Android API 24 or newer")
        }
        return PendingVisualFiles.recover(directory, encryption)
    }
}

data class VisualReplayConfig(
    val outputDirectory: File? = null,
    val maxFileBytes: Long = 64L * 1024 * 1024,
    val captureImages: Boolean = true,
    val protection: ReplayProtection = ReplayProtection.Plaintext,
    val encryption: VisualEncryptionProvider? = null,
    val collectDiagnostics: Boolean = false,
    val adapters: List<VisualViewAdapter> = emptyList(),
    /** Soft main-thread budget. A scene or platform draw already in progress is not interrupted. */
    val captureBudgetMs: Long = 8L,
) {
    init {
        val encrypted = protection == ReplayProtection.EncryptedPortable
        require(encrypted || encryption == null) { "Select EncryptedPortable when supplying a provider" }
        require(maxFileBytes >= if (encrypted) VisualRecordingWriter.MIN_ENCRYPTED_FILE_BYTES else VisualRecordingWriter.MIN_FILE_BYTES)
        require(captureBudgetMs in 1..100)
    }
}

sealed interface VisualStartResult {
    data class Started(val recording: VisualRecording) : VisualStartResult
    data object Unsupported : VisualStartResult
}

sealed interface VisualRecordingResult {
    data class Published(val file: File, val reason: VisualEndReason) : VisualRecordingResult
    data class Failed(val stage: FailureStage, val cause: Exception, val pendingFile: File?) : VisualRecordingResult
}

enum class FailureStage { Capture, Write, Publish }

data class VisualRecordingDiagnostics(
    val samples: Long,
    val maxSampleGapMs: Long,
    val peakQueueItems: Int,
    val peakQueueBytes: Int,
    val peakImagesInFlight: Int,
    val peakImageCandidates: Int,
    val peakImageBindings: Int,
    val peakPendingIndexEntries: Int,
    val peakImageCacheBytes: Int,
    val reusedImageBindings: Long,
    val performance: CapturePerformanceDiagnostics? = null,
)

sealed interface VisualRecoveryResult {
    data class Published(val file: File, val completion: VisualCompletion) : VisualRecoveryResult
    data class Rejected(val pendingFile: File, val cause: IOException) : VisualRecoveryResult
}

class VisualRecording internal constructor(
    private val context: Context,
    private val config: VisualReplayConfig,
    private val onFinished: (VisualRecordingResult) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val startedAt = SystemClock.uptimeMillis()
    private val queue = CaptureQueue(config.collectDiagnostics)
    // NativeSceneCapture admits at most two outstanding image jobs, including completed results.
    private val imageBindings = CaptureMailbox<ImageBinding>(2)
    private val diagnostics = if (config.collectDiagnostics) Diagnostics() else null
    private val capture = NativeSceneCapture(config.captureImages, adapters = config.adapters.toList(),
        performance = diagnostics?.performance)
    private val budget = CaptureBudget(config.captureBudgetMs)
    private val metrics = DisplayMetrics()
    private val invalidateCapture: () -> Unit = {
        cadence.invalidate()
        capture.invalidateImages()
    }
    private val windows = LinkedHashMap<Long, CaptureWindow>()
    private val retired = ArrayDeque<RetiredWindow>()
    private var nextWindowId = 1L
    private var stopped = false
    private var paused = false
    private var captureEpoch = 0L
    private var captureFailure: RuntimeException? = null
    private val sample = Runnable { observe() }
    private val cadence = CaptureCadence()
    private var privacyRevision = ReplayPrivacy.revision()
    private var imageOnlyNext = false

    val isStopped: Boolean
        get() {
            requireMainThread()
            return stopped
        }

    init {
        Thread(::writeRecording, "VSC3 recorder").start()
        main.post(sample)
    }

    /** Attach an Activity or Dialog window after the host has configured its window flags. */
    fun attach(window: Window): WindowBinding = attachWindow(window, null)

    /**
     * Attach a shown popup on the main thread, after attaching any windows below it.
     * Pass the Window that owns the popup so its FLAG_SECURE also protects popup content.
     * Call [WindowBinding.detach] from the host's dismiss callback, then attach again on the next show.
     */
    fun attachPopup(popup: PopupWindow, owner: Window): WindowBinding {
        requireMainThread()
        require(popup.isShowing) { "Show the popup before attaching it" }
        return attachWindow(owner, popup)
    }

    private fun attachWindow(owner: Window, popup: PopupWindow?): WindowBinding {
        requireMainThread()
        check(!stopped)
        val identity = popup ?: owner
        require(windows.values.none { it.identity === identity }) { "Window is already attached" }
        require(windows.size < 32) { "Too many attached windows" }
        val previous = retired.firstOrNull { it.identity.get() === identity }
        if (previous != null) retired.remove(previous)
        val binding = CaptureWindow(owner, previous?.id ?: nextWindowId++, (previous?.generation ?: 0L) + 1L, popup)
        windows[binding.id] = binding
        cadence.invalidate()
        return WindowBinding(binding.id, binding.generation)
    }

    fun recordEvent(name: String, payloadJson: String? = null) {
        requireMainThread()
        check(!stopped)
        if (paused) return
        if (name.length > 4096 || (payloadJson?.length ?: 0) > 65_536) {
            requestStop(VisualEndReason.SceneLimit)
            return
        }
        offer(Work.Event(elapsed(), name, payloadJson))
    }

    /** Holds the last scene on the continuous timeline. Accepted work still drains. */
    fun pause() {
        requireMainThread()
        check(!stopped)
        if (paused) return
        drainImageBindings()
        if (stopped) return
        recordEvent("recording:pause")
        paused = true
        captureEpoch++
        main.removeCallbacks(sample)
        windows.values.forEach(CaptureWindow::stopWatching)
        capture.clear()
    }

    /** Resamples attached windows immediately; time spent paused is retained. */
    fun resume() {
        requireMainThread()
        check(!stopped)
        if (!paused) return
        paused = false
        imageOnlyNext = false
        cadence.invalidate()
        recordEvent("recording:resume")
        main.post(sample)
    }

    /** Stops sampling and drains already accepted work before publication. */
    fun stop() {
        requireMainThread()
        if (!stopped) drainImageBindings()
        // Preserve the end of a quiet (or paused) interval even when no scene was sampled.
        if (!stopped) offer(Work.Event(elapsed(), "recording:stop"))
        requestStop(VisualEndReason.Stopped)
    }

    /** Local counters for this session. Read on the main thread. */
    fun diagnostics(): VisualRecordingDiagnostics? {
        requireMainThread()
        val stats = diagnostics ?: return null
        return queue.diagnostics(stats)
    }

    inner class WindowBinding internal constructor(private val id: Long, private val generation: Long) {
        /** Update host draw order while preserving window identity. */
        fun bringToFront() {
            requireMainThread()
            val current = windows[id]?.takeIf { it.generation == generation } ?: return
            windows.remove(id)
            windows[id] = current
            cadence.invalidate()
        }

        fun detach() {
            requireMainThread()
            val current = windows[id]?.takeIf { it.generation == generation } ?: return
            windows.remove(id)
            current.stopWatching()
            cadence.invalidate()
            current.active = false
            current.clearViewIds()
            if (retired.size == 64) retired.removeFirst()
            retired.addLast(RetiredWindow(WeakReference(current.identity), current.id, current.generation))
        }
    }

    private fun elapsed(): Long = SystemClock.uptimeMillis() - startedAt

    private fun observe(): Unit = captureTrace("VSC3.sample") {
        if (stopped || paused) return@captureTrace
        val now = SystemClock.uptimeMillis()
        val started = System.nanoTime()
        try {
            // Reuse the existing main-thread wakeup rather than posting one message per image.
            drainImageBindings()
            if (stopped) return@captureTrace
            if (queue.hasBackpressure()) {
                diagnostics?.performance?.let { it.backpressureSkips++ }
                main.postDelayed(sample, 100L)
                return@captureTrace
            }
            windows.values.forEach { it.watchChanges(invalidateCapture) }
            val privacy = ReplayPrivacy.revision()
            if (privacy != privacyRevision) {
                privacyRevision = privacy
                cadence.invalidate()
            }
            // Adapters may expose state independently of the Android draw lifecycle.
            if (config.adapters.isNotEmpty()) cadence.invalidate()
            val imageOnly = imageOnlyNext
            imageOnlyNext = false
            if (!imageOnly && cadence.shouldSample(now)) {
                val first = windows.values.firstOrNull()
                if (first == null) metrics.setTo(context.resources.displayMetrics)
                else first.owner.windowManager.defaultDisplay.getRealMetrics(metrics)
                val sceneStarted = System.nanoTime()
                val scene = captureTrace("VSC3.observe") {
                    capture.observe(windows.values, metrics.widthPixels.coerceAtLeast(1), metrics.heightPixels.coerceAtLeast(1))
                }
                diagnostics?.performance?.let {
                    val duration = System.nanoTime() - sceneStarted
                    it.sceneNanos += duration
                    it.maxSceneNanos = maxOf(it.maxSceneNanos, duration)
                }
                if (!offer(Work.Scene(elapsed(), scene))) return@captureTrace
                diagnostics?.sample(now, scene.imageRevisions.size)
                // A persistently expensive tree must not starve initial image bindings.
                if (budget.exhausted(System.nanoTime() - started) && capture.hasImageWork(now)) imageOnlyNext = true
            }
            for (index in 0 until 2) {
                if (budget.exhausted(System.nanoTime() - started) || queue.hasBackpressure()) break
                val imageStarted = System.nanoTime()
                val image = capture.nextImage(now) ?: break
                diagnostics?.performance?.let {
                    val duration = System.nanoTime() - imageStarted
                    it.imageNanos += duration
                    it.maxImageNanos = maxOf(it.maxImageNanos, duration)
                    it.imageJobs++
                }
                diagnostics?.imagesInFlight(capture.imagesInFlight)
                if (!offer(Work.Pixels(image, captureEpoch))) return@captureTrace
            }
            val duration = System.nanoTime() - started
            if (budget.exhausted(duration)) diagnostics?.performance?.let { it.budgetOverruns++ }
            // Schedule from completion: never catch up immediately after a slow sample.
            main.postDelayed(sample, budget.delayAfter(duration))
        } catch (_: VisualSceneLimit) {
            requestStop(VisualEndReason.SceneLimit)
        } catch (error: RuntimeException) {
            captureFailure = error
            clearCapture()
            queue.abort()
        }
    }

    private fun offer(work: Work): Boolean {
        if (queue.offer(work)) return true
        work.discard()
        requestStop(VisualEndReason.QueueOverflow)
        return false
    }

    private fun requestStop(reason: VisualEndReason) {
        if (stopped) return
        clearCapture()
        queue.finish(reason)
    }

    private fun clearCapture() {
        stopped = true
        imageBindings.close()
        main.removeCallbacks(sample)
        capture.clear()
        windows.values.forEach(CaptureWindow::stopWatching)
        windows.clear()
        retired.clear()
    }

    private fun writeRecording() {
        var pending: File? = null
        var stage = FailureStage.Write
        val result = try {
            val directory = config.outputDirectory ?: File(context.filesDir, "replays-v3")
            val encrypted = config.protection == ReplayProtection.EncryptedPortable
            val file = PendingVisualFiles.reserve(directory, encrypted)
            pending = file
            val encryption = if (encrypted) checkNotNull(config.encryption) else null
            val revision = if (config.captureImages) VisualFormatRevision.V2 else VisualFormatRevision.V1
            val reason = VisualRecordingWriter(file, config.maxFileBytes, encryption, revision).use { writer ->
                consume(writer)?.also(writer::finish)
            }
            if (reason == null) {
                VisualRecordingResult.Failed(FailureStage.Capture, IOException("Capture aborted"), file)
            } else {
                stage = FailureStage.Publish
                VisualRecordingResult.Published(PendingVisualFiles.publish(file), reason)
            }
        } catch (error: Exception) {
            VisualRecordingResult.Failed(stage, error, pending)
        } finally {
            queue.abort()
            pending?.let(PendingVisualFiles::release)
        }
        main.post {
            clearCapture()
            val captureError = captureFailure
            onFinished(if (captureError == null) result else VisualRecordingResult.Failed(FailureStage.Capture, captureError, pending))
        }
    }

    private fun consume(writer: VisualRecordingWriter): VisualEndReason? {
        val scenes = SceneWriter(writer)
        try {
            while (true) {
                val work = queue.take() ?: return queue.endReason()
                try {
                    when (work) {
                        is Work.Scene -> scenes.observe(work.time, work.scene)
                        is Work.Event -> writer.appendEvent(work.time, work.name, work.payloadJson)
                        is Work.Pixels -> captureTrace("VSC3.prepare") {
                            val prepared = work.image.pixels.prepare(scenes)
                            val binding = ImageBinding(work.image.id, work.image.revision, work.epoch, prepared)
                            // A closed mailbox means capture has stopped. Dropping its detached result
                            // does not retain a View, bitmap or callback in the main message queue.
                            check(imageBindings.offer(binding) || imageBindings.isClosed)
                        }
                        is Work.BindImage -> scenes.bind(work.time, work.id, work.revision, work.image)
                    }
                    diagnostics?.write(scenes, writer.pendingIndexEntries)
                } finally {
                    work.discard()
                    queue.complete(work)
                }
            }
        } catch (_: VisualFileLimit) {
            return VisualEndReason.LimitReached
        } catch (_: VisualSceneLimit) {
            return VisualEndReason.SceneLimit
        }
    }

    private fun drainImageBindings() {
        // At most two items, bounded by the capture in-flight limit. Revalidate on the main
        // thread before binding; epoch, privacy, appearance and attachment may have changed.
        repeat(2) {
            if (stopped) return
            val binding = imageBindings.poll() ?: return
            val accepted = captureTrace("VSC3.acceptImage") { capture.accept(binding.id, binding.revision) }
            if (accepted && !paused && binding.epoch == captureEpoch) {
                offer(Work.BindImage(elapsed(), binding.id, binding.revision, binding.prepared))
            }
        }
    }

    private data class ImageBinding(val id: Long, val revision: Long, val epoch: Long, val prepared: PreparedImage)
    private data class RetiredWindow(val identity: WeakReference<Any>, val id: Long, val generation: Long)
}

internal sealed class Work(val bytes: Int) {
    class Scene(val time: Long, val scene: CapturedScene) : Work(scene.bytes)
    class Event(val time: Long, val name: String, val payloadJson: String? = null) :
        Work(32 + 3 * name.length + 3 * (payloadJson?.length ?: 0))
    class Pixels(val image: NativeSceneCapture.ImageJob, val epoch: Long = 0L) : Work(image.pixels.bytes)
    class BindImage(val time: Long, val id: Long, val revision: Long, val image: PreparedImage) : Work(image.queueBytes)

    fun discard() {
        if (this is Pixels) image.pixels.discard()
    }
}

internal class Diagnostics {
    val performance = CapturePerformance()
    var samples = 0L
        private set
    var maxSampleGapMs = 0L
        private set
    var peakImagesInFlight = 0
        private set
    var peakImageCandidates = 0
        private set
    @Volatile var peakImageBindings = 0
        private set
    @Volatile var peakPendingIndexEntries = 0
        private set
    @Volatile var peakImageCacheBytes = 0
        private set
    @Volatile var reusedImageBindings = 0L
        private set
    private var lastSample = 0L

    fun sample(now: Long, candidates: Int) {
        if (samples > 0) maxSampleGapMs = maxOf(maxSampleGapMs, now - lastSample)
        lastSample = now
        samples++
        peakImageCandidates = maxOf(peakImageCandidates, candidates)
    }

    fun imagesInFlight(count: Int) {
        peakImagesInFlight = maxOf(peakImagesInFlight, count)
    }

    fun write(scenes: SceneWriter, indexEntries: Int) {
        if (scenes.bindingCount > peakImageBindings) peakImageBindings = scenes.bindingCount
        if (indexEntries > peakPendingIndexEntries) peakPendingIndexEntries = indexEntries
        if (scenes.peakCacheBytes > peakImageCacheBytes) peakImageCacheBytes = scenes.peakCacheBytes
        if (scenes.reusedBindings > reusedImageBindings) reusedImageBindings = scenes.reusedBindings
    }
}

internal class CaptureQueue(private val collectDiagnostics: Boolean) {
    private val lock = java.lang.Object()
    private val pending = ArrayDeque<Work>()
    private var bytes = 0
    private var active = 0
    private var peakItems = 0
    private var peakBytes = 0
    private var terminal: VisualEndReason? = null
    private var aborted = false

    fun hasBackpressure(): Boolean = synchronized(lock) {
        aborted || terminal != null || pending.size + active >= 4 || bytes >= 4 * 1024 * 1024
    }

    fun offer(work: Work): Boolean = synchronized(lock) {
        if (terminal != null || aborted || pending.size + active >= 32 || work.bytes > 8 * 1024 * 1024 - bytes) {
            return false
        }
        pending.addLast(work)
        bytes += work.bytes
        if (collectDiagnostics) {
            peakItems = maxOf(peakItems, pending.size + active)
            peakBytes = maxOf(peakBytes, bytes)
        }
        lock.notifyAll()
        true
    }

    fun take(): Work? = synchronized(lock) {
        while (pending.isEmpty() && terminal == null && !aborted) lock.wait()
        pending.pollFirst()?.also { active++ }
    }

    fun complete(work: Work) = synchronized(lock) {
        active--
        bytes -= work.bytes
    }

    fun finish(reason: VisualEndReason) = synchronized(lock) {
        terminal = reason
        lock.notifyAll()
    }

    fun endReason(): VisualEndReason? = synchronized(lock) { if (aborted) null else terminal }

    fun diagnostics(stats: Diagnostics) = synchronized(lock) {
        VisualRecordingDiagnostics(
            stats.samples, stats.maxSampleGapMs, peakItems, peakBytes, stats.peakImagesInFlight,
            stats.peakImageCandidates, stats.peakImageBindings, stats.peakPendingIndexEntries,
            stats.peakImageCacheBytes, stats.reusedImageBindings,
            stats.performance.snapshot(),
        )
    }

    fun abort() = synchronized(lock) {
        aborted = true
        while (pending.isNotEmpty()) {
            val work = pending.removeFirst()
            bytes -= work.bytes
            work.discard()
        }
        lock.notifyAll()
    }
}

private fun requireMainThread() {
    check(Looper.myLooper() === Looper.getMainLooper()) { "VisualReplay requires the main thread" }
}
