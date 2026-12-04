package `fun`.abbas.replay.sdk

import android.annotation.TargetApi
import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.text.InputType
import android.text.Layout
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.PopupWindow
import android.widget.TextView
import `fun`.abbas.replay.format.VisualElement
import `fun`.abbas.replay.format.VisualPaint
import `fun`.abbas.replay.format.VisualRect
import `fun`.abbas.replay.format.VisualScene
import `fun`.abbas.replay.format.VisualSceneLimit
import `fun`.abbas.replay.format.VisualWindow
import `fun`.abbas.replay.recorder.api.ReplayPrivacy
import `fun`.abbas.replay.recorder.api.ReplayPrivacyMode
import java.util.IdentityHashMap

internal class CaptureWindow(
    val owner: Window,
    val id: Long,
    val generation: Long,
    private val popup: PopupWindow? = null,
) {
    val identity: Any get() = popup ?: owner
    var viewIds = IdentityHashMap<View, Long>()
    var spareViewIds = IdentityHashMap<View, Long>()

    fun clearViewIds() { viewIds.clear(); spareViewIds.clear() }
    var active = true
    private var observedRoot: View? = null
    private var observer: ViewTreeObserver? = null
    private var drawListener: ViewTreeObserver.OnDrawListener? = null

    fun watchChanges(invalidate: () -> Unit) {
        val current = root()
        val tree = current?.viewTreeObserver
        if (current === observedRoot && tree === observer && tree?.isAlive != false) return
        stopWatching()
        invalidate()
        observedRoot = current
        if (tree?.isAlive == true) {
            observer = tree
            drawListener = ViewTreeObserver.OnDrawListener { invalidate() }.also(tree::addOnDrawListener)
        }
    }

    fun stopWatching() {
        val tree = observer
        if (tree?.isAlive == true) drawListener?.let(tree::removeOnDrawListener)
        observer = null
        observedRoot = null
        drawListener = null
    }

    fun root(): View? {
        if (owner.isSecure()) return null
        if (popup == null) return owner.peekDecorView()
        if (!popup.isShowing) return null
        val content = popup.contentView ?: return null
        if (!content.isAttachedToWindow) return null
        val root = content.rootView
        if (root === owner.peekDecorView()) return null
        val attributes = root.layoutParams as? WindowManager.LayoutParams ?: return null
        return root.takeUnless { attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0 }
    }
}

internal data class CapturedScene(
    val scene: VisualScene,
    val imageRevisions: Map<Long, Long>,
    val bytes: Int,
)

/** Main-thread-only View state. The returned scene and bitmap jobs contain detached data. */
internal class NativeSceneCapture(
    private val captureImages: Boolean,
    private val sdkInt: Int = Build.VERSION.SDK_INT,
    private val adapters: List<VisualViewAdapter> = emptyList(),
    private val performance: CapturePerformance? = null,
) {
    private var nextViewId = 1L
    private var nextRevision = 1L
    private val images = LinkedHashMap<Long, ImageCandidate>()
    private var inFlight = 0
    private var imageGeneration = 0L
    private var observationGeneration = 0L
    private val textCache = IdentityHashMap<TextView, CachedText>()
    private val location = IntArray(2)
    private val clip = Rect()
    private val clips = CaptureClipStack()
    internal val cachedTextCount get() = textCache.size
    internal val imageCandidateCount get() = images.size
    val imagesInFlight get() = inFlight

    fun invalidateImages() {
        imageGeneration++
    }

    fun observe(windows: Collection<CaptureWindow>, width: Int, height: Int): CapturedScene {
        observationGeneration++
        val observation = Observation()
        val viewport = VisualRect(0f, 0f, width.toFloat(), height.toFloat())
        val observed = windows.mapNotNull { captureWindow(it, viewport, observation) }
        images.entries.removeAll { (id, image) ->
            (id !in observation.revisions).also { removed -> if (removed) image.dispose() }
        }
        textCache.entries.removeAll { it.value.generation != observationGeneration }
        performance?.let { it.visitedViews += observation.visits }
        return CapturedScene(VisualScene(width, height, observed), observation.revisions, observation.bytes)
    }

    fun nextImage(now: Long): ImageJob? {
        if (inFlight >= 2) return null
        var oldest: ImageCandidate? = null
        for (image in images.values) {
            if (!image.needsSample(now)) continue
            if (oldest == null || (image.lastSample ?: Long.MIN_VALUE) < (oldest.lastSample ?: Long.MIN_VALUE)) oldest = image
        }
        val candidate = oldest ?: return null
        candidate.lastSample = now
        if (!candidate.isCurrent()) return null
        candidate.sampledGeneration = imageGeneration
        val pixels = captureTrace("VSC3.captureImage") { ImagePixels.capture(candidate.view, candidate.drawable) }
        candidate.pending = true
        inFlight++
        return ImageJob(candidate.id, candidate.revision, pixels)
    }

    fun hasImageWork(now: Long) = inFlight < 2 && images.values.any { it.needsSample(now) }

    private fun ImageCandidate.needsSample(now: Long): Boolean {
        if (pending || (accepted && appearance.reusable)) return false
        val interval = if (accepted && sampledGeneration == imageGeneration) 10_000L else 1_000L
        return lastSample == null || now - lastSample!! >= interval
    }

    fun accept(id: Long, revision: Long): Boolean {
        inFlight--
        val candidate = images[id] ?: return false
        if (candidate.revision != revision) return false
        candidate.pending = false
        return candidate.isCurrent().also { candidate.accepted = it }
    }

    fun clear() {
        images.values.forEach(ImageCandidate::dispose)
        images.clear()
        textCache.clear()
    }

    private fun captureWindow(
        binding: CaptureWindow,
        viewport: VisualRect,
        observation: Observation,
    ): VisualWindow? {
        val root = binding.root()
        if (root == null || !root.isAttachedToWindow || !root.isShown) {
            binding.clearViewIds()
            return null
        }
        root.getLocationOnScreen(location)
        val left = location[0].toFloat()
        val top = location[1].toFloat()
        val bounds = VisualRect(left, top, left + root.width, top + root.height)
        val elements = ArrayList<VisualElement>()
        val visible = binding.spareViewIds
        visible.clear()
        clips.restore(0)
        clips.push(viewport)
        clips.push(bounds)
        try {
            walk(root, binding, root, left, top, root.alpha,
                ReplayPrivacyMode.Default, observation, visible, elements, 0)
        } finally { clips.restore(0) }
        val previous = binding.viewIds
        binding.viewIds = visible
        binding.spareViewIds = previous
        previous.clear()
        return VisualWindow(binding.id, binding.generation, bounds, elements)
    }

    private fun walk(
        view: View,
        binding: CaptureWindow,
        root: View,
        left: Float,
        top: Float,
        alpha: Float,
        inherited: ReplayPrivacyMode,
        observation: Observation,
        visible: IdentityHashMap<View, Long>,
        elements: MutableList<VisualElement>,
        depth: Int,
    ) {
        if (view.visibility != View.VISIBLE || !alpha.isFinite() || alpha <= 0f || view.width <= 0 || view.height <= 0) return
        if (depth >= 64 || ++observation.visits > 32_768) throw VisualSceneLimit()
        val parent = view.parent as? ViewGroup
        val bounds = VisualRect(left, top, left + view.width, top + view.height)
        val clipDepth = clips.size
        try {
            if (view !== root && parent?.clipChildren == true) clips.push(bounds)
            val hasClip = if (Build.VERSION.SDK_INT >= 23) Api23.clipBounds(view, clip)
                else view.clipBounds?.let { clip.set(it); true } ?: false
            if (hasClip) {
                if (clip.isEmpty) return
                clips.push(VisualRect(left + clip.left, top + clip.top, left + clip.right, top + clip.bottom))
            }
            val mode = view.effectiveMode(inherited)
            val password = view.isPassword()
            val protected = password || mode == ReplayPrivacyMode.Mask || mode == ReplayPrivacyMode.Block
            val onScreen = clips.intersects(bounds)
            if (onScreen) {
                val baseId = (binding.viewIds[view] ?: nextViewId++).also { visible[view] = it } * 32_768
                val elementClips = if (protected || view is TextView || (captureImages && view is ImageView) ||
                    view.background is ColorDrawable) clips.snapshot() else emptyList()
                fun add(slot: Int, paint: VisualPaint) {
                    val element = VisualElement(baseId + slot, bounds, alpha.coerceAtMost(1f), elementClips, paint)
                    observation.add(element)
                    elements += element
                }
                if (protected || (view is EditText && mode != ReplayPrivacyMode.Unmask)) {
                    add(1, VisualPaint.Redaction)
                } else {
                    (view.background as? ColorDrawable)?.color?.let { add(0, VisualPaint.Fill(it)) }
                    if (view is TextView) {
                        val started = if (performance != null) System.nanoTime() else 0L
                        captureText(view) { line, paint -> add(3 + line, paint) }
                        performance?.let { it.textNanos += System.nanoTime() - started }
                    }
                    if (captureImages && view is ImageView) {
                        val drawable = view.drawable
                        if (drawable != null && supported(drawable)) {
                            val id = baseId + 2
                            val privacy = ReplayPrivacy.revision()
                            val current = images[id]
                            val candidate = if (current?.matches(drawable, privacy) == true) current else {
                                current?.dispose()
                                ImageCandidate(id, nextRevision++, binding, root, view, drawable,
                                    ImageAppearance(view, drawable), privacy)
                                    .also { images[id] = it }
                            }
                            observation.revisions[id] = candidate.revision
                            add(2, VisualPaint.Image(null))
                        }
                    }
                }
            }
            if (mode == ReplayPrivacyMode.Block || password || view !is ViewGroup) return
            for (adapter in adapters) {
                val adapted = adapter.capture(view, mode) ?: continue
                val baseId = (visible[view] ?: (binding.viewIds[view] ?: nextViewId++).also { visible[view] = it }) * 32_768
                val ids = HashSet<Long>()
                for (element in adapted) {
                    // Adapter hosts are ViewGroups; slots 0 and 1 hold background/redaction.
                    require(element.id in 2L..32767L && ids.add(element.id)) { "Invalid adapter element ID" }
                    require(element.alpha.isFinite() && element.alpha in 0f..1f)
                    if (((element.paint as? VisualPaint.Text)?.text?.length ?: 0) > 65_536) throw VisualSceneLimit()
                    val captured = element.copy(id = baseId + element.id, alpha = alpha.coerceAtMost(1f) * element.alpha,
                        clips = clips.snapshot() + bounds + element.clips)
                    observation.add(captured)
                    elements += captured
                }
                return
            }
            if (view.clipsPadding(sdkInt)) {
                val right = view.width - view.paddingRight
                val bottom = view.height - view.paddingBottom
                if (right <= view.paddingLeft || bottom <= view.paddingTop) return
                if (view.paddingLeft != 0 || view.paddingTop != 0 || view.paddingRight != 0 || view.paddingBottom != 0) {
                    clips.push(VisualRect(left + view.paddingLeft, top + view.paddingTop, left + right, top + bottom))
                }
            }
            for (index in 0 until view.childCount) {
                val child = view.getChildAt(index)
                walk(
                    child, binding, root,
                    left + child.left + child.translationX - view.scrollX,
                    top + child.top + child.translationY - view.scrollY,
                    alpha * child.alpha, mode, observation, visible, elements, depth + 1,
                )
            }
        } finally { clips.restore(clipDepth) }
    }

    private fun captureText(view: TextView, emit: (Int, VisualPaint.Text) -> Unit) {
        if (view.textSize <= 0f) return
        val layout = view.layout ?: return
        val source = layout.text ?: return
        if (source.length > 65_536 || layout.lineCount > 16_384) throw VisualSceneLimit()
        val top = view.baseline - layout.getLineBaseline(0) - view.scrollY
        val left = view.compoundPaddingLeft - view.scrollX
        val cacheable = source is String && (layout.javaClass == android.text.BoringLayout::class.java ||
            layout.javaClass == android.text.StaticLayout::class.java)
        val cached = textCache[view]
        if (cacheable && cached?.matches(view, layout, source as String, top, left) == true) {
            cached.generation = observationGeneration
            performance?.let { it.textCacheHits++ }
            for ((line, paint) in cached.lines) emit(line, paint)
            return
        }
        textCache.remove(view)
        // Editable/spanned text is intentionally not cached; bound retained text and View keys.
        val lines = if (cacheable && source.length <= 4_096 && textCache.size < 512)
            ArrayList<Pair<Int, VisualPaint.Text>>() else null
        for (line in 0 until layout.lineCount) {
            val start = layout.getLineStart(line)
            val end = layout.getLineVisibleEnd(line)
            if (end <= start) continue
            val ellipsisCount = layout.getEllipsisCount(line)
            val text = if (ellipsisCount == 0) source.subSequence(start, end).toString() else {
                val at = (start + layout.getEllipsisStart(line)).coerceAtMost(end)
                source.subSequence(start, at).toString() + "…" +
                    source.subSequence((at + ellipsisCount).coerceAtMost(end), end)
            }
            val paint = VisualPaint.Text(
                text, view.currentTextColor, view.textSize,
                top.toFloat() + layout.getLineBaseline(line),
                left + layout.getLineLeft(line),
                view.typeface?.isBold == true, view.typeface?.isItalic == true,
            )
            emit(line, paint)
            lines?.add(line to paint)
        }
        if (lines != null) textCache[view] = CachedText(layout, source as String, top, left,
            view.currentTextColor, view.textSize, view.typeface?.isBold == true,
            view.typeface?.isItalic == true, lines, observationGeneration)
    }

    private class CachedText(
        val layout: Layout, val source: String, val top: Int, val left: Int,
        val color: Int, val size: Float, val bold: Boolean, val italic: Boolean,
        val lines: List<Pair<Int, VisualPaint.Text>>, var generation: Long,
    ) {
        private val width = layout.width
        private val height = layout.height
        private val ellipsizedWidth = layout.ellipsizedWidth
        private val typeface = layout.paint.typeface
        private val scaleX = layout.paint.textScaleX
        private val skewX = layout.paint.textSkewX
        private val alignment = layout.alignment
        // BoringLayout.replaceOrMake can mutate the same instance without changing its size.
        private val firstLineLeft = layout.getLineLeft(0)
        private val firstLineBaseline = layout.getLineBaseline(0)
        private val firstLineEnd = layout.getLineVisibleEnd(0)
        private val ellipsisStart = layout.getEllipsisStart(0)
        private val ellipsisCount = layout.getEllipsisCount(0)
        fun matches(view: TextView, layout: Layout, source: String, top: Int, left: Int) =
            this.layout === layout && this.source == source && this.top == top && this.left == left &&
                width == layout.width && height == layout.height && ellipsizedWidth == layout.ellipsizedWidth &&
                typeface === layout.paint.typeface && scaleX == layout.paint.textScaleX && skewX == layout.paint.textSkewX &&
                alignment == layout.alignment &&
                (layout !is android.text.BoringLayout ||
                    (firstLineLeft == layout.getLineLeft(0) && firstLineBaseline == layout.getLineBaseline(0) &&
                        firstLineEnd == layout.getLineVisibleEnd(0) && ellipsisStart == layout.getEllipsisStart(0) &&
                        ellipsisCount == layout.getEllipsisCount(0))) &&
                color == view.currentTextColor && size == view.textSize &&
                bold == (view.typeface?.isBold == true) && italic == (view.typeface?.isItalic == true)
    }

    private class Observation {
        var visits = 0
        var bytes = 4096
        var count = 0
        val revisions = LinkedHashMap<Long, Long>()

        fun add(element: VisualElement) {
            bytes += 96 + element.clips.size * 16 + ((element.paint as? VisualPaint.Text)?.text?.length ?: 0) * 3
            if (bytes > 4 * 1024 * 1024 || ++count > 16_384 || element.clips.size > 64) throw VisualSceneLimit()
        }
    }

    data class ImageJob(val id: Long, val revision: Long, val pixels: ImagePixels)

    private class ImageCandidate(
        val id: Long,
        val revision: Long,
        val binding: CaptureWindow,
        val root: View,
        val view: ImageView,
        val drawable: Drawable,
        val appearance: ImageAppearance,
        val privacy: Long,
    ) : View.OnAttachStateChangeListener {
        var pending = false
        // Redraws advance imageGeneration; appearance changes create a fresh revision. A slow
        // fallback still catches state with no invalidation (e.g. custom shader state).
        var accepted = false
        var sampledGeneration = -1L
        var lastSample: Long? = null
        private var valid = true
        private val visibleRect = Rect()

        init {
            view.addOnAttachStateChangeListener(this)
        }

        override fun onViewAttachedToWindow(view: View) = Unit

        override fun onViewDetachedFromWindow(view: View) {
            valid = false
        }

        fun dispose() {
            valid = false
            view.removeOnAttachStateChangeListener(this)
        }

        fun matches(drawable: Drawable, privacy: Long): Boolean =
            valid && this.drawable === drawable && this.privacy == privacy && appearance.matches(view, drawable)

        fun isCurrent(): Boolean =
            valid && binding.active && binding.root() === root &&
                view.isAttachedToWindow && view.isShown && view.getGlobalVisibleRect(visibleRect) &&
                view.drawable === drawable && supported(drawable) && privacy == ReplayPrivacy.revision() &&
                allowed(root, view) && appearance.matches(view, drawable)
    }
}

private fun Window.isSecure() = attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0

private fun View.effectiveMode(inherited: ReplayPrivacyMode): ReplayPrivacyMode =
    ReplayPrivacy.modeOf(this).let { if (it == ReplayPrivacyMode.Default) inherited else it }

private fun View.isPassword(): Boolean {
    if (this !is TextView) return false
    if (transformationMethod is PasswordTransformationMethod) return true
    val variation = inputType and InputType.TYPE_MASK_VARIATION
    return when (inputType and InputType.TYPE_MASK_CLASS) {
        InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        else -> false
    }
}

private fun allowed(root: View, target: View): Boolean {
    val chain = ArrayList<View>()
    var current: View? = target
    while (current != null && chain.size < 64) {
        chain += current
        if (current === root) {
            var mode = ReplayPrivacyMode.Default
            var alpha = 1f
            for (view in chain.asReversed()) {
                alpha *= view.alpha
                if (!alpha.isFinite() || alpha <= 0f) return false
                mode = view.effectiveMode(mode)
                if (mode == ReplayPrivacyMode.Block || view.isPassword()) return false
            }
            return mode != ReplayPrivacyMode.Mask
        }
        current = current.parent as? View
    }
    return false
}

private fun ViewGroup.clipsPadding(sdkInt: Int): Boolean {
    if (paddingLeft == 0 && paddingTop == 0 && paddingRight == 0 && paddingBottom == 0) return false
    return if (sdkInt >= 21) Api21.clipsPadding(this) else LegacyPaddingClip.read(this)
}

private object LegacyPaddingClip {
    // AOSP KitKat and KitKat Watch store clipToPadding in bit 0x2 of mGroupFlags.
    private const val FLAG_CLIP_TO_PADDING = 0x2
    private val groupFlags by lazy(LazyThreadSafetyMode.NONE, ::findGroupFlags)

    // The production caller only uses reflection below API 21.
    @SuppressLint("SoonBlockedPrivateApi")
    private fun findGroupFlags() =
        try {
            ViewGroup::class.java.getDeclaredField("mGroupFlags").apply { isAccessible = true }
        } catch (_: NoSuchFieldException) {
            null
        } catch (_: SecurityException) {
            null
        }
    fun read(view: ViewGroup): Boolean {
        val field = groupFlags ?: return true
        return try {
            field.getInt(view) and FLAG_CLIP_TO_PADDING != 0
        } catch (_: IllegalAccessException) {
            true
        }
    }
}

@TargetApi(21)
private object Api21 {
    fun clipsPadding(view: ViewGroup) = view.clipToPadding

    fun tint(view: ImageView): ImageTint? = view.imageTintList?.let {
        val mode = if (Build.VERSION.SDK_INT >= 29) Api29.tintMode(view) else view.imageTintMode?.ordinal
        ImageTint(it, mode)
    }

    fun colorFilter(drawable: Drawable): ColorFilter? = drawable.colorFilter
}

@TargetApi(29)
private object Api29 {
    fun tintMode(view: ImageView) = view.imageTintBlendMode?.ordinal
}

private data class ImageTint(val colors: ColorStateList, val mode: Int?)

private class ImageAppearance(view: ImageView, drawable: Drawable) {
    private val width = view.width
    private val height = view.height
    private val paddingLeft = view.paddingLeft
    private val paddingTop = view.paddingTop
    private val paddingRight = view.paddingRight
    private val paddingBottom = view.paddingBottom
    private val imageAlpha = view.imageAlpha
    private val cropToPadding = view.cropToPadding
    private val matrix = Matrix(view.imageMatrix)
    private val bounds = drawable.copyBounds()
    private val state = drawable.state.clone()
    private val level = drawable.level
    private val alpha = drawable.alpha
    private val colorFilter = imageColorFilter(view, drawable)
    private val tint = imageTint(view)
    private val color = (drawable as? ColorDrawable)?.color
    private val bitmapGeneration = (drawable as? BitmapDrawable)?.bitmap?.generationId
    private val bitmap = (drawable as? BitmapDrawable)?.bitmap
    private val bitmapDensity = bitmap?.density
    private val bitmapAlpha = bitmap?.hasAlpha()
    private val bitmapPremultiplied = bitmap?.isPremultiplied
    private val bitmapMipMap = bitmap?.hasMipMap()
    private val paintFlags = (drawable as? BitmapDrawable)?.paint?.flags
    private val gravity = (drawable as? BitmapDrawable)?.gravity
    private val tileX = (drawable as? BitmapDrawable)?.tileModeX
    private val tileY = (drawable as? BitmapDrawable)?.tileModeY
    private val intrinsicWidth = drawable.intrinsicWidth
    private val intrinsicHeight = drawable.intrinsicHeight
    private val mirrored = drawable.isAutoMirrored
    private val direction = if (Build.VERSION.SDK_INT >= 23) Api23.direction(drawable) else 0
    // Opaque mutable filters/shaders retain polling. Plain Bitmap pixels use generationId,
    // including mutable Bitmap edits, and never need rasterization just to discover equality.
    val reusable = colorFilter == null && ((drawable as? BitmapDrawable)?.paint?.let {
        it.shader == null && it.colorFilter == null && it.maskFilter == null &&
            it.pathEffect == null && it.xfermode == null
    } ?: true)

    fun matches(view: ImageView, drawable: Drawable): Boolean =
        width == view.width && height == view.height &&
            paddingLeft == view.paddingLeft && paddingTop == view.paddingTop &&
            paddingRight == view.paddingRight && paddingBottom == view.paddingBottom &&
            imageAlpha == view.imageAlpha && cropToPadding == view.cropToPadding &&
            matrix == view.imageMatrix && bounds == drawable.bounds &&
            state.contentEquals(drawable.state) && level == drawable.level && alpha == drawable.alpha &&
            colorFilter == imageColorFilter(view, drawable) && tint == imageTint(view) &&
            color == (drawable as? ColorDrawable)?.color &&
            bitmapGeneration == (drawable as? BitmapDrawable)?.bitmap?.generationId &&
            bitmap === (drawable as? BitmapDrawable)?.bitmap &&
            bitmapDensity == bitmap?.density && bitmapAlpha == bitmap?.hasAlpha() &&
            bitmapPremultiplied == bitmap?.isPremultiplied && bitmapMipMap == bitmap?.hasMipMap() &&
            paintFlags == (drawable as? BitmapDrawable)?.paint?.flags &&
            gravity == (drawable as? BitmapDrawable)?.gravity &&
            tileX == (drawable as? BitmapDrawable)?.tileModeX && tileY == (drawable as? BitmapDrawable)?.tileModeY &&
            intrinsicWidth == drawable.intrinsicWidth && intrinsicHeight == drawable.intrinsicHeight &&
            mirrored == drawable.isAutoMirrored && direction == (if (Build.VERSION.SDK_INT >= 23) Api23.direction(drawable) else 0) &&
            (!reusable || (drawable as? BitmapDrawable)?.paint?.let {
                it.shader == null && it.colorFilter == null && it.maskFilter == null &&
                    it.pathEffect == null && it.xfermode == null
            } != false)
}

@TargetApi(23)
private object Api23 {
    fun direction(drawable: Drawable) = drawable.layoutDirection
    fun clipBounds(view: View, result: Rect) = view.getClipBounds(result)
}

private fun imageColorFilter(view: ImageView, drawable: Drawable): ColorFilter? =
    if (Build.VERSION.SDK_INT >= 21) Api21.colorFilter(drawable) else view.colorFilter

private fun imageTint(view: ImageView): ImageTint? =
    if (Build.VERSION.SDK_INT >= 21) Api21.tint(view) else null

private fun supported(drawable: Drawable): Boolean = when (drawable.javaClass) {
    ColorDrawable::class.java -> true
    BitmapDrawable::class.java -> {
        val bitmap = (drawable as BitmapDrawable).bitmap
        bitmap != null && !bitmap.isRecycled && (Build.VERSION.SDK_INT < 26 || !Api26.hardware(bitmap))
    }
    else -> false
}

@TargetApi(26)
private object Api26 {
    fun hardware(bitmap: Bitmap) = bitmap.config == Bitmap.Config.HARDWARE
}
