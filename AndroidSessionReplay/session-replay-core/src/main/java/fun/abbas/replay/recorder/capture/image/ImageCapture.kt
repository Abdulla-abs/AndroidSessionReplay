package `fun`.abbas.replay.recorder.capture.image

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.View
import android.widget.ImageView
import `fun`.abbas.replay.recorder.api.ReplayPrivacy
import `fun`.abbas.replay.recorder.api.ReplayPrivacyMode
import `fun`.abbas.replay.recorder.capture.PrivacyPolicyResolver
import java.lang.ref.WeakReference
import java.util.concurrent.Semaphore

/** Shared across windows. A permit covers the bitmap from allocation through writer completion. */
internal class ImageCaptureBudget {
    private val slots = Semaphore(2)
    fun reserve(): Boolean = slots.tryAcquire()
    fun release() = slots.release()
}

internal class ImageReference {
    @Volatile var valid = true
    // Only the writer reads and updates this field.
    var resourceId: String? = null
}

internal class ImageSample(
    val reference: ImageReference,
    val bitmap: Bitmap?,
    val capturedAtMs: Long,
    val deadlineMs: Long,
    val privacyRevision: Long,
    val validateOnMain: () -> Boolean,
    private val budget: ImageCaptureBudget,
) {
    fun release() {
        bitmap?.recycle()
        budget.release()
    }
}

internal data class ImageAppearanceChange(val nodeId: Long, val kind: String)

internal data class CapturedImages(
    val references: Map<Long, ImageReference>,
    val sample: ImageSample?,
    val polling: Boolean,
    val changes: List<ImageAppearanceChange> = emptyList(),
)

/** Main-thread state for one window. Queued snapshots carry only revision handles and pixels. */
internal class ImageCapture(private val budget: ImageCaptureBudget?) {
    private data class Appearance(
        val width: Int,
        val height: Int,
        val padding: Rect,
        val bounds: Rect,
        val matrix: Matrix,
        val cropToPadding: Boolean,
        val alpha: Int,
        val state: List<Int>,
        val level: Int,
        val layoutDirection: Int,
        val colorFilter: Any?,
        val color: Int?,
        val bitmapGeneration: Int?,
    )

    private class Candidate(
        val view: WeakReference<ImageView>,
        val drawable: WeakReference<Drawable>,
        val appearance: Appearance,
        val reference: ImageReference = ImageReference(),
        var lastSampleMs: Long = Long.MIN_VALUE / 2,
    )

    private val changes = ArrayList<ImageAppearanceChange>()
    private val candidates = LinkedHashMap<Long, Candidate>()
    private val visibleBounds = Rect()
    private val resolver = PrivacyPolicyResolver()

    fun observe(view: ImageView, id: Long, references: MutableMap<Long, ImageReference>) {
        val drawable = eligibleDrawable(view) ?: run {
            if (view.drawable == null) {
                candidates.remove(id)?.let {
                    it.reference.valid = false
                    changes += ImageAppearanceChange(id, "cleared")
                }
            }
            return
        }
        val appearance = appearance(view, drawable)
        val previous = candidates[id]
        val candidate = if (previous?.view?.get() === view &&
            previous.drawable.get() === drawable && previous.appearance == appearance
        ) {
            previous
        } else {
            changes += ImageAppearanceChange(id, if (previous == null) "appeared" else "changed")
            previous?.reference?.valid = false
            Candidate(WeakReference(view), WeakReference(drawable), appearance).also {
                candidates[id] = it
            }
        }
        references[id] = candidate.reference
    }

    fun finish(
        root: View,
        references: Map<Long, ImageReference>,
        polling: Boolean,
        elapsedMs: () -> Long,
        mayCapture: () -> Boolean,
    ): CapturedImages {
        candidates.entries.removeAll { (id, candidate) ->
            (id !in references).also {
                if (it) {
                    candidate.reference.valid = false
                    // Includes hidden, removed, unsupported and privacy-protected images.
                    changes += ImageAppearanceChange(id, "unavailable")
                }
            }
        }
        val sample = if (polling && budget != null) sample(root, elapsedMs, mayCapture) else null
        return CapturedImages(references, sample, polling, changes.toList()).also { changes.clear() }
    }

    fun stop() {
        candidates.values.forEach { it.reference.valid = false }
        candidates.clear()
        changes.clear()
    }

    private fun sample(
        root: View,
        elapsedMs: () -> Long,
        mayCapture: () -> Boolean,
    ): ImageSample? {
        val budget = budget ?: return null
        val now = SystemClock.uptimeMillis()
        val candidate = candidates.values.minByOrNull { it.lastSampleMs } ?: return null
        if (now - candidate.lastSampleMs < 250L) return null
        val view = candidate.view.get() ?: return null
        val drawable = candidate.drawable.get() ?: return null
        if (!budget.reserve()) return null
        candidate.lastSampleMs = now
        val privacyRevision = ReplayPrivacy.revision()
        val capturedAtMs = elapsedMs()
        val bitmap = try {
            ImageViewRasterizer.rasterize(view, drawable)
        } catch (_: RuntimeException) {
            null
        }
        val weakRoot = WeakReference(root)
        return ImageSample(candidate.reference, bitmap, capturedAtMs, now + 200L, privacyRevision, {
            val currentRoot = weakRoot.get()
            val currentView = candidate.view.get()
            val currentDrawable = candidate.drawable.get()
            currentRoot != null && currentView != null && currentDrawable != null &&
                mayCapture() && isAllowed(currentView, currentRoot) &&
                eligibleDrawable(currentView) === currentDrawable &&
                appearance(currentView, currentDrawable) == candidate.appearance
        }, budget)
    }

    private fun eligibleDrawable(view: ImageView): Drawable? {
        if (!ImageViewRasterizer.supportedView(view) || !view.isAttachedToWindow || !view.isShown ||
            view.width <= 0 || view.height <= 0 || view.clipToOutline ||
            !view.getGlobalVisibleRect(visibleBounds)
        ) return null
        return view.drawable?.takeIf(ImageViewRasterizer::supportedDrawable)
    }

    private fun appearance(view: ImageView, drawable: Drawable) = Appearance(
        view.width, view.height,
        Rect(view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom),
        drawable.copyBounds(), Matrix(view.imageMatrix), view.cropToPadding, drawable.alpha,
        drawable.state.toList(), drawable.level, drawable.layoutDirection, drawable.colorFilter,
        (drawable as? android.graphics.drawable.ColorDrawable)?.color,
        (drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap?.generationId,
    )

    private fun isAllowed(view: View, root: View): Boolean {
        val parentPrivacy = if (view === root) {
            ReplayPrivacyMode.Default
        } else {
            val parent = view.parent as? View ?: return false
            val resolved = resolveAncestor(parent, root) ?: return false
            if (resolved == ReplayPrivacyMode.Block) return false
            resolved
        }
        val resolved = resolver.resolve(view, parentPrivacy)
        return !resolved.isPassword &&
            resolved.mode != ReplayPrivacyMode.Mask && resolved.mode != ReplayPrivacyMode.Block
    }

    private fun resolveAncestor(view: View, root: View): ReplayPrivacyMode? {
        val inherited = if (view === root) {
            ReplayPrivacyMode.Default
        } else {
            val parent = view.parent as? View ?: return null
            resolveAncestor(parent, root) ?: return null
        }
        if (inherited == ReplayPrivacyMode.Block) return inherited
        return PrivacyPolicyResolver.childInherited(resolver.resolve(view, inherited))
    }
}
