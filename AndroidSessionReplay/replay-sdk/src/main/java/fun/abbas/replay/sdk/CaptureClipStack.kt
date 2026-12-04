package `fun`.abbas.replay.sdk

import `fun`.abbas.replay.format.VisualRect

/** Main-thread scratch space. Only immutable snapshots may escape into a scene. */
internal class CaptureClipStack {
    private val clips = ArrayList<VisualRect>(16)
    // Two root clips and up to three clips per View, with a maximum View depth of 64.
    private val left = FloatArray(194)
    private val top = FloatArray(194)
    private val right = FloatArray(194)
    private val bottom = FloatArray(194)
    private var snapshot: List<VisualRect>? = null
    val size get() = clips.size

    fun push(clip: VisualRect) {
        val index = clips.size
        if (index == 0) {
            left[index] = clip.left; top[index] = clip.top
            right[index] = clip.right; bottom[index] = clip.bottom
        } else {
            left[index] = maxOf(left[index - 1], clip.left)
            top[index] = maxOf(top[index - 1], clip.top)
            right[index] = minOf(right[index - 1], clip.right)
            bottom[index] = minOf(bottom[index - 1], clip.bottom)
        }
        clips.add(clip)
        snapshot = null
    }

    fun restore(size: Int) {
        if (size == clips.size) return
        while (clips.size > size) clips.removeAt(clips.lastIndex)
        snapshot = null
    }

    fun intersects(bounds: VisualRect): Boolean {
        if (clips.isEmpty()) return bounds.right > bounds.left && bounds.bottom > bounds.top
        val index = clips.lastIndex
        return minOf(right[index], bounds.right) > maxOf(left[index], bounds.left) &&
            minOf(bottom[index], bounds.bottom) > maxOf(top[index], bounds.top)
    }

    fun snapshot(): List<VisualRect> = snapshot ?: clips.toList().also { snapshot = it }
}
