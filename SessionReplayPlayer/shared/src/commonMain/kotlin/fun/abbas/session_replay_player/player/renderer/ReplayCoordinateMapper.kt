package `fun`.abbas.session_replay_player.player.renderer

import `fun`.abbas.session_replay_player.replay.model.ReplayNode
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size

data class SourcePoint(val x: Double, val y: Double)

/**
 * Maps recorded screen coordinates into the player viewport with letterboxing.
 */
class ReplayCoordinateMapper(
    val sourceWidth: Float,
    val sourceHeight: Float,
    val viewportWidth: Float,
    val viewportHeight: Float,
) {
    val scale: Float
    val offsetX: Float
    val offsetY: Float
    val contentWidth: Float
    val contentHeight: Float

    init {
        if (sourceWidth <= 0f || sourceHeight <= 0f || viewportWidth <= 0f || viewportHeight <= 0f) {
            scale = 0f
            offsetX = 0f
            offsetY = 0f
            contentWidth = 0f
            contentHeight = 0f
        } else {
            scale = minOf(viewportWidth / sourceWidth, viewportHeight / sourceHeight)
            contentWidth = sourceWidth * scale
            contentHeight = sourceHeight * scale
            offsetX = (viewportWidth - contentWidth) / 2f
            offsetY = (viewportHeight - contentHeight) / 2f
        }
    }

    fun mapPoint(x: Double, y: Double): Offset =
        Offset(
            x = (x.toFloat() * scale) + offsetX,
            y = (y.toFloat() * scale) + offsetY,
        )

    fun mapRect(node: ReplayNode): Rect {
        val left = node.left.toFloat() * scale + offsetX
        val top = node.top.toFloat() * scale + offsetY
        val right = node.right.toFloat() * scale + offsetX
        val bottom = node.bottom.toFloat() * scale + offsetY
        return Rect(left, top, right, bottom)
    }

    fun mapSourceRect(left: Float, top: Float, right: Float, bottom: Float): Rect =
        Rect(
            left = left * scale + offsetX,
            top = top * scale + offsetY,
            right = right * scale + offsetX,
            bottom = bottom * scale + offsetY,
        )

    fun sourcePosition(position: Offset): SourcePoint {
        if (scale <= 0f) return SourcePoint(0.0, 0.0)
        return SourcePoint(
            x = ((position.x - offsetX) / scale).toDouble(),
            y = ((position.y - offsetY) / scale).toDouble(),
        )
    }

    fun containsSourcePoint(point: SourcePoint): Boolean =
        point.x >= 0.0 &&
            point.y >= 0.0 &&
            point.x <= sourceWidth &&
            point.y <= sourceHeight

    val screenRect: Rect
        get() = Rect(offset = Offset(offsetX, offsetY), size = Size(contentWidth, contentHeight))

    companion object {
        fun identity(): ReplayCoordinateMapper =
            ReplayCoordinateMapper(
                sourceWidth = 1f,
                sourceHeight = 1f,
                viewportWidth = 1f,
                viewportHeight = 1f,
            )
    }
}
