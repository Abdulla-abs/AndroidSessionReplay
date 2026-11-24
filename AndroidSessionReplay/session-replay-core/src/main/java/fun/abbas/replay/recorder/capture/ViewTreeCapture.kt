package `fun`.abbas.replay.recorder.capture

import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import `fun`.abbas.replay.recorder.capture.image.CapturedImages
import `fun`.abbas.replay.recorder.capture.image.ImageCaptureBudget
import `fun`.abbas.replay.recorder.api.ReplayPrivacyMode
import `fun`.abbas.replay.recorder.capture.compose.ReplayComposeRegistry
import `fun`.abbas.replay.recorder.writer.model.ReplayNode

/**
 * Captures a Window decorView hierarchy into v1 Full Snapshot nodes.
 * Must be called on the main thread.
 *
 * Privacy is applied before any node enters the output list: Block emits a
 * placeholder with empty children; Mask/password never write raw text.
 * Explicitly marked Compose nodes are merged under their host ComposeView.
 */
class ViewTreeCapture(
    private val identityMap: ViewIdentityMap,
    private val privacy: PrivacySanitizer,
    private val composeRegistry: ReplayComposeRegistry? = null,
) {
    internal var imageObservationEnabled: Boolean = false
    internal var imageBudget: ImageCaptureBudget? = null

    fun capture(root: View, screenId: String? = null): CapturedTree =
        capture(root, screenId, null)

    internal fun capture(
        root: View,
        screenId: String?,
        imageCandidate: ((ImageView, Long) -> Unit)?,
    ): CapturedTree {
        identityMap.pruneDetached(root)
        val nodes = ArrayList<ReplayNode>()
        val decorLocation = IntArray(2)
        root.getLocationOnScreen(decorLocation)
        walk(
            view = root,
            parentId = null,
            inherited = ReplayPrivacyMode.Default,
            nodes = nodes,
            imageCandidate = imageCandidate,
            decorOriginX = decorLocation[0].toDouble(),
            decorOriginY = decorLocation[1].toDouble(),
        )
        return CapturedTree(screenId = screenId, nodes = nodes)
    }

    private fun walk(
        view: View,
        parentId: Long?,
        inherited: ReplayPrivacyMode,
        nodes: MutableList<ReplayNode>,
        imageCandidate: ((ImageView, Long) -> Unit)?,
        decorOriginX: Double,
        decorOriginY: Double,
    ) {
        val resolved = privacy.resolve(view, inherited)
        val content = privacy.sanitize(view, resolved)
        val id = identityMap.idOf(view)

        val location = IntArray(2)
        view.getLocationOnScreen(location)
        val left = location[0].toDouble()
        val top = location[1].toDouble()
        val right = left + view.width
        val bottom = top + view.height
        val backgroundColorArgb = if (isAppearanceProtected(resolved)) {
            null
        } else {
            view.backgroundColorArgbOrNull()
        }

        if (!content.traverseChildren) {
            nodes += ReplayNode(
                id = id,
                parentId = parentId,
                type = content.type,
                left = left,
                top = top,
                right = right,
                bottom = bottom,
                visibility = visibilityName(view.visibility),
                alpha = view.alpha.toDouble().coerceIn(0.0, 1.0),
                text = null,
                children = emptyList(),
                resourceId = null,
                backgroundColorArgb = null,
            )
            return
        }

        if (imageCandidate != null && view is ImageView && !isAppearanceProtected(resolved)) {
            imageCandidate(view, id)
        }
        val childIds = ArrayList<Long>()
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                childIds += identityMap.idOf(view.getChildAt(i))
            }
        }

        val composeNodes = composeRegistry
            ?.takeIf { it.hasNodesForHost(view) }
            ?.captureUnderHost(
                host = view,
                hostNodeId = id,
                decorOriginX = decorOriginX,
                decorOriginY = decorOriginY,
            )
            .orEmpty()

        for (composeNode in composeNodes) {
            if (composeNode.parentId == id) {
                childIds += composeNode.id
            }
        }

        nodes += ReplayNode(
            id = id,
            parentId = parentId,
            type = content.type,
            left = left,
            top = top,
            right = right,
            bottom = bottom,
            visibility = visibilityName(view.visibility),
            alpha = view.alpha.toDouble().coerceIn(0.0, 1.0),
            text = content.text,
            children = childIds,
            resourceId = content.resourceId,
            backgroundColorArgb = backgroundColorArgb,
        )

        if (view is ViewGroup) {
            val childInherited = PrivacyPolicyResolver.childInherited(resolved)
            for (i in 0 until view.childCount) {
                walk(
                    view = view.getChildAt(i),
                    parentId = id,
                    inherited = childInherited,
                    nodes = nodes,
                    imageCandidate = imageCandidate,
                    decorOriginX = decorOriginX,
                    decorOriginY = decorOriginY,
                )
            }
        }

        nodes += composeNodes
    }

    private fun visibilityName(visibility: Int): String = when (visibility) {
        View.VISIBLE -> "visible"
        View.INVISIBLE -> "invisible"
        View.GONE -> "gone"
        else -> "visible"
    }

    /** Block / Mask / password nodes must not leak source appearance attributes. */
    private fun isAppearanceProtected(resolved: ResolvedPrivacy): Boolean =
        resolved.mode == ReplayPrivacyMode.Block ||
            resolved.mode == ReplayPrivacyMode.Mask ||
            resolved.isPassword
}

/** Only solid [ColorDrawable] backgrounds are recorded; gradients / ripples stay null. */
private fun View.backgroundColorArgbOrNull(): Long? =
    (background as? ColorDrawable)
        ?.color
        ?.toLong()
        ?.and(0xFFFF_FFFFL)

data class CapturedTree(
    val screenId: String?,
    val nodes: List<ReplayNode>,
    val windowId: String? = null,
    val windowName: String? = null,
    val windowType: String = "other",
    val zIndex: Int = 0,
    val visible: Boolean = true,
    val left: Double = 0.0,
    val top: Double = 0.0,
    val right: Double = 0.0,
    val bottom: Double = 0.0,
    val dimAmount: Double = 0.0,
) {
    internal var images: CapturedImages? = null
    // Writer-thread-only caches. Geometry is immutable and shared by image-update tasks.
    internal var resolvedSnapshot: `fun`.abbas.replay.recorder.writer.model.ReplayWindowSnapshot? = null
    internal var imageNodeIndices: Map<Long, Int>? = null
}
