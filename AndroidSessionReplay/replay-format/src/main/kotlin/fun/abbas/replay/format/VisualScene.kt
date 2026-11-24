package `fun`.abbas.replay.format

data class VisualRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    init {
        require(left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite())
        require(left <= right && top <= bottom)
    }
}

data class VisualScene(val width: Int, val height: Int, val windows: List<VisualWindow>)

data class VisualWindow(
    val id: Long,
    val generation: Long,
    val bounds: VisualRect,
    val elements: List<VisualElement>,
)

data class VisualElement(
    val id: Long,
    val bounds: VisualRect,
    val alpha: Float,
    val clips: List<VisualRect>,
    val paint: VisualPaint,
)

sealed interface VisualPaint {
    data class Fill(val argb: Int) : VisualPaint
    data class Text(
        val text: String,
        val argb: Int,
        val size: Float,
        val baseline: Float,
        val x: Float,
        val bold: Boolean,
        val italic: Boolean,
    ) : VisualPaint

    /** Null is an image placeholder. An offset identifies an independent PNG block. */
    data class Image(val resource: Long?) : VisualPaint
    data object Redaction : VisualPaint
}

data class VisualEvent(val timeMs: Long, val name: String, val payloadJson: String? = null)

enum class VisualEndReason(internal val wireId: Int) {
    Stopped(1),
    LimitReached(2),
    QueueOverflow(3),
    SceneLimit(4),
}

sealed interface VisualCompletion {
    data class Finished(val reason: VisualEndReason) : VisualCompletion
    data object RecoveredPartial : VisualCompletion
}
