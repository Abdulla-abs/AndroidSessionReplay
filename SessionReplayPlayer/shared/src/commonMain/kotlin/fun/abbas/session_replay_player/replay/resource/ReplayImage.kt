package `fun`.abbas.session_replay_player.replay.resource

/**
 * Platform-agnostic decoded image bytes for Visual Replay.
 * UI layers convert this to platform bitmaps (e.g. ImageBitmap).
 */
data class ReplayImage(
    val width: Int,
    val height: Int,
    val argb8888: IntArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other == null || this::class != other::class) return false
        other as ReplayImage
        return width == other.width &&
            height == other.height &&
            argb8888.contentEquals(other.argb8888)
    }

    override fun hashCode(): Int {
        var result = width
        result = 31 * result + height
        result = 31 * result + argb8888.contentHashCode()
        return result
    }
}

sealed interface ResourceLoadState {
    data object Idle : ResourceLoadState
    data object Loading : ResourceLoadState
    data class Ready(val image: ReplayImage) : ResourceLoadState
    data class Failed(val reason: String) : ResourceLoadState
}
