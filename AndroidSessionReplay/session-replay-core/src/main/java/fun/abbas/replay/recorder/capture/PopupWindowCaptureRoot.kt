package `fun`.abbas.replay.recorder.capture

import android.view.View
import android.widget.PopupWindow

/**
 * Adapter for PopupWindow, which has no public Window instance.
 * The recorder should use [root] as the capture root and [bounds] for scene layout.
 */
internal class PopupWindowCaptureRoot(
    val popup: PopupWindow,
    val name: String,
) {
    val root: View
        get() = requireNotNull(popup.contentView) { "PopupWindow.contentView is required" }

    val isShowing: Boolean
        get() = popup.isShowing

    fun bounds(): Bounds {
        val location = IntArray(2)
        root.getLocationOnScreen(location)
        return Bounds(
            left = location[0].toDouble(),
            top = location[1].toDouble(),
            right = (location[0] + root.width).toDouble(),
            bottom = (location[1] + root.height).toDouble(),
        )
    }

    data class Bounds(
        val left: Double,
        val top: Double,
        val right: Double,
        val bottom: Double,
    )
}
