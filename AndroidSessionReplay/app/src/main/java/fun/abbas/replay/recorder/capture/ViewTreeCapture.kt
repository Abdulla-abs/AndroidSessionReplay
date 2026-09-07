package `fun`.abbas.replay.recorder.capture

import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import `fun`.abbas.replay.recorder.writer.model.ReplayNode

/**
 * Captures a Window decorView hierarchy into v1 Full Snapshot nodes.
 * Must be called on the main thread.
 */
class ViewTreeCapture(
    private val identityMap: ViewIdentityMap,
    private val privacyMask: PrivacyMask,
) {
    fun capture(root: View, screenId: String? = null): CapturedTree {
        identityMap.pruneDetached(root)
        val nodes = ArrayList<ReplayNode>()
        walk(view = root, parentId = null, nodes = nodes)
        return CapturedTree(screenId = screenId, nodes = nodes)
    }

    private fun walk(view: View, parentId: Long?, nodes: MutableList<ReplayNode>) {
        if (privacyMask.isBlocked(view)) return

        val id = identityMap.idOf(view)
        val childIds = ArrayList<Long>()
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val child = view.getChildAt(i)
                if (privacyMask.isBlocked(child)) continue
                childIds += identityMap.idOf(child)
            }
        }

        val location = IntArray(2)
        view.getLocationOnScreen(location)
        val left = location[0].toDouble()
        val top = location[1].toDouble()
        val right = left + view.width
        val bottom = top + view.height

        nodes += ReplayNode(
            id = id,
            parentId = parentId,
            type = nodeType(view),
            left = left,
            top = top,
            right = right,
            bottom = bottom,
            visibility = visibilityName(view.visibility),
            alpha = view.alpha.toDouble().coerceIn(0.0, 1.0),
            text = privacyMask.textFor(view),
            children = childIds,
            resourceId = null,
        )

        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                walk(view.getChildAt(i), parentId = id, nodes = nodes)
            }
        }
    }

    private fun nodeType(view: View): String = when (view) {
        is EditText -> "editText"
        is Button -> "button"
        is TextView -> "text"
        is ImageView -> "image"
        is RecyclerView -> "recyclerView"
        is ViewGroup -> "container"
        else -> "view"
    }

    private fun visibilityName(visibility: Int): String = when (visibility) {
        View.VISIBLE -> "visible"
        View.INVISIBLE -> "invisible"
        View.GONE -> "gone"
        else -> "visible"
    }
}

data class CapturedTree(
    val screenId: String?,
    val nodes: List<ReplayNode>,
)
