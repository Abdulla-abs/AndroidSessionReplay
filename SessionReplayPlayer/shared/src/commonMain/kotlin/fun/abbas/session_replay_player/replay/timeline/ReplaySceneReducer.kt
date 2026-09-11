package `fun`.abbas.session_replay_player.replay.timeline

import `fun`.abbas.session_replay_player.replay.model.ReplayNode
import `fun`.abbas.session_replay_player.replay.model.ReplayWindowSnapshot

/** Deterministic reducer for a stack of independent replay windows. */
class ReplaySceneReducer {
    private val windows = LinkedHashMap<String, ReplayWindowSnapshot>()

    fun clear() = windows.clear()

    fun applyFull(snapshot: List<ReplayWindowSnapshot>) {
        windows.clear()
        snapshot.forEach { windows[it.id] = it }
    }

    fun attach(window: ReplayWindowSnapshot) { windows[window.id] = window }

    fun detach(id: String) { windows.remove(id) }

    fun update(
        id: String,
        visible: Boolean? = null,
        zIndex: Int? = null,
        bounds: WindowBounds? = null,
        nodes: List<ReplayNode>? = null,
    ): Boolean {
        val old = windows[id] ?: return false
        windows[id] = old.copy(
            visible = visible ?: old.visible,
            zIndex = zIndex ?: old.zIndex,
            left = bounds?.left ?: old.left,
            top = bounds?.top ?: old.top,
            right = bounds?.right ?: old.right,
            bottom = bounds?.bottom ?: old.bottom,
            nodes = nodes ?: old.nodes,
        )
        return true
    }

    fun snapshot(): List<ReplayWindowSnapshot> =
        windows.values.sortedWith(compareBy<ReplayWindowSnapshot> { it.zIndex }.thenBy { it.id })
}

data class WindowBounds(val left: Double, val top: Double, val right: Double, val bottom: Double)
