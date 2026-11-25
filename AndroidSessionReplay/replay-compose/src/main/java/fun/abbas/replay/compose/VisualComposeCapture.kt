package `fun`.abbas.replay.compose

import android.os.Looper
import android.view.View
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.resolveDefaults
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import `fun`.abbas.replay.format.VisualElement
import `fun`.abbas.replay.format.VisualPaint
import `fun`.abbas.replay.format.VisualRect
import `fun`.abbas.replay.format.VisualSceneLimit
import `fun`.abbas.replay.recorder.api.ReplayPrivacyMode
import `fun`.abbas.replay.sdk.VisualViewAdapter

/** Explicit opt-in visual capture. Register the same instance in VisualReplayConfig.adapters.
 * All registry access and paint suppliers run on the UI thread, before the detached batch is queued.
 * One adapter supports 1023 attached markers and 32 primitives per marker. No history is retained.
 */
class VisualComposeCapture : VisualViewAdapter {
    private val nodes = LinkedHashSet<CaptureNode>()
    private var overflow = 0

    internal fun register(node: CaptureNode) {
        mainThread()
        if (nodes.size >= 1023) { node.slot = -1; overflow++; return }
        node.slot = (0 until 1023).first { candidate -> nodes.none { it.slot == candidate } }
        nodes += node
    }

    internal fun unregister(node: CaptureNode) {
        mainThread()
        if (node.slot < 0) overflow-- else nodes -= node
        node.slot = -1
    }

    override fun capture(view: View, inheritedPrivacy: ReplayPrivacyMode): List<VisualElement>? {
        mainThread()
        if (view !is AbstractComposeView) return null
        if (overflow > 0) throw VisualSceneLimit()
        val owned = nodes.filter { it.host === view && it.coordinates?.isAttached == true }
        val byKey = owned.associateBy { it.spec.key }
        require(byKey.size == owned.size) { "Duplicate Compose capture key within host" }
        val result = ArrayList<VisualElement>()
        val hostLocation = IntArray(2).also(view::getLocationOnScreen)
        val windowLocation = IntArray(2).also(view::getLocationInWindow)
        val dx = (hostLocation[0] - windowLocation[0]).toFloat()
        val dy = (hostLocation[1] - windowLocation[1]).toFloat()
        val children = owned.groupBy { it.spec.parentKey }
        val visiting = HashSet<CaptureNode>()

        fun visit(node: CaptureNode, inherited: ReplayPrivacyMode, parentAlpha: Float, clips: List<VisualRect>) {
            if (!visiting.add(node) || visiting.size > 64) throw VisualSceneLimit()
            val spec = node.spec
            val coordinates = node.coordinates ?: return
            val origin = coordinates.localToWindow(Offset.Zero)
            // The current format represents translation, not rotation/scale of text or arbitrary paths.
            val axis = coordinates.localToWindow(Offset(1f, 1f)) - origin
            require(kotlin.math.abs(axis.x - 1f) < .01f && kotlin.math.abs(axis.y - 1f) < .01f) {
                "Compose visual capture supports translation only"
            }
            val bounds = VisualRect(origin.x + dx, origin.y + dy,
                origin.x + dx + coordinates.size.width, origin.y + dy + coordinates.size.height)
            val clipped = coordinates.boundsInWindow()
            val chain = clips + VisualRect(clipped.left + dx, clipped.top + dy, clipped.right + dx, clipped.bottom + dy)
            val alpha = parentAlpha * spec.alpha
            val mode = if (spec.privacy == ReplayPrivacyMode.Default) inherited else spec.privacy
            val protected = spec.password || mode == ReplayPrivacyMode.Mask || mode == ReplayPrivacyMode.Block ||
                (spec.input && mode != ReplayPrivacyMode.Unmask)
            // Suppliers are deliberately evaluated only after privacy and visibility checks.
            val visible = alpha > 0f && chain.all { it.right > bounds.left && it.left < bounds.right && it.bottom > bounds.top && it.top < bounds.bottom }
            if (visible) {
                val paints = if (protected) listOf(VisualPaint.Redaction) else spec.paints()
                if (paints.size > 32) throw VisualSceneLimit()
                paints.forEachIndexed { index, paint ->
                    require(paint !is VisualPaint.Image) { "Compose image resources require a separate resource integration" }
                    result += VisualElement(2L + node.slot * 32L + index, bounds, alpha, chain, paint)
                }
            }
            if (mode != ReplayPrivacyMode.Block && !spec.password) {
                children[spec.key].orEmpty().sortedBy { it.spec.order }
                    .forEach { visit(it, mode, alpha, chain) }
            }
            visiting.remove(node)
        }
        owned.filter { it.spec.parentKey == null }.sortedBy { it.spec.order }
            .forEach { visit(it, inheritedPrivacy, 1f, emptyList()) }
        // A missing/cyclic parent must never turn a protected descendant into a public root.
        // Such markers are omitted, without evaluating their paint suppliers.
        return result
    }
}

/** Alpha and parentKey describe capture ancestry explicitly. Mark every sensitive container.
 * [paints] contains only local visual primitives, evaluated periodically after privacy checks.
 * Place this modifier at the same coordinate origin as the primitives it describes.
 */
fun Modifier.visualCapture(
    capture: VisualComposeCapture,
    key: String,
    parentKey: String? = null,
    privacy: ReplayPrivacyMode = ReplayPrivacyMode.Default,
    input: Boolean = false,
    password: Boolean = false,
    alpha: Float = 1f,
    order: Int = 0,
    paints: () -> List<VisualPaint> = { emptyList() },
): Modifier {
    require(key.isNotEmpty() && key.length <= 4096 && (parentKey?.length ?: 0) <= 4096)
    require(alpha.isFinite() && alpha in 0f..1f)
    return then(CaptureElement(capture, CaptureSpec(key, parentKey, privacy, input, password, alpha, order, paints)))
}

/** Converts an unstyled text layout without retaining a legacy tree or serializing Base64. */
fun visualText(layout: TextLayoutResult, argb: Int): List<VisualPaint> {
    val source = layout.layoutInput.text
    require(source.spanStyles.isEmpty() && source.paragraphStyles.isEmpty()) { "Styled Compose text requires a separate visual mapping" }
    if (source.length > 65_536 || layout.lineCount > 32) throw VisualSceneLimit()
    val style = resolveDefaults(layout.layoutInput.style, layout.layoutInput.layoutDirection)
    val size = with(layout.layoutInput.density) { style.fontSize.toPx() }
    return (0 until layout.lineCount).mapNotNull { line ->
        val start = layout.getLineStart(line)
        val end = layout.getLineEnd(line, visibleEnd = true)
        if (end <= start) null else VisualPaint.Text(
            source.text.substring(start, end) + if (layout.isLineEllipsized(line)) "…" else "",
            argb, size, layout.getLineBaseline(line), layout.getLineLeft(line),
            (style.fontWeight ?: FontWeight.Normal) >= FontWeight.SemiBold, style.fontStyle == FontStyle.Italic,
        )
    }
}

internal data class CaptureSpec(
    val key: String, val parentKey: String?, val privacy: ReplayPrivacyMode,
    val input: Boolean, val password: Boolean, val alpha: Float, val order: Int,
    val paints: () -> List<VisualPaint>,
)

private data class CaptureElement(val capture: VisualComposeCapture, val spec: CaptureSpec) : ModifierNodeElement<CaptureNode>() {
    override fun create() = CaptureNode(capture, spec)
    override fun update(node: CaptureNode) { node.update(capture, spec) }
    override fun InspectorInfo.inspectableProperties() { name = "visualCapture" }
}

internal class CaptureNode(var capture: VisualComposeCapture, var spec: CaptureSpec) : Modifier.Node(),
    GlobalPositionAwareModifierNode, CompositionLocalConsumerModifierNode {
    var host: View? = null
    var slot: Int = -1
    var coordinates: LayoutCoordinates? = null
    override fun onAttach() { capture.register(this) }
    override fun onDetach() { capture.unregister(this); host = null; coordinates = null }
    fun update(next: VisualComposeCapture, spec: CaptureSpec) {
        if (capture !== next && isAttached) { capture.unregister(this); next.register(this) }
        capture = next
        this.spec = spec
    }
    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        this.coordinates = coordinates
        var current: View? = currentValueOf(LocalView)
        var owner: View? = null
        while (current != null) {
            if (current is AbstractComposeView) owner = current
            current = current.parent as? View
        }
        host = owner
    }
}

private fun mainThread() { check(Looper.myLooper() === Looper.getMainLooper()) }
