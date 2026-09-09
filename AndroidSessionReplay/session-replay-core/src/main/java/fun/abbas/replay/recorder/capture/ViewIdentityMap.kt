package `fun`.abbas.replay.recorder.capture

import android.view.View
import java.util.IdentityHashMap

/**
 * Stable node ids for Views within a single recording. Ids are not recycled within a session.
 */
class ViewIdentityMap {
    private val ids = IdentityHashMap<View, Long>()
    private var nextId = 1L

    fun idOf(view: View): Long {
        return ids.getOrPut(view) { nextId++ }
    }

    /** Allocates a stable id for non-View nodes (e.g. Compose keys) in the same session space. */
    fun allocateId(): Long = nextId++

    fun pruneDetached(root: View) {
        if (ids.isEmpty()) return
        val live = IdentityHashMap<View, Boolean>()
        fun walk(view: View) {
            live[view] = true
            if (view is android.view.ViewGroup) {
                for (i in 0 until view.childCount) {
                    walk(view.getChildAt(i))
                }
            }
        }
        walk(root)
        val iterator = ids.keys.iterator()
        while (iterator.hasNext()) {
            if (iterator.next() !in live) {
                iterator.remove()
            }
        }
    }

    fun clear() {
        ids.clear()
        nextId = 1L
    }

    fun size(): Int = ids.size
}
