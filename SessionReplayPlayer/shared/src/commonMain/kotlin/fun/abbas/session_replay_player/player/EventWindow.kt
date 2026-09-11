package `fun`.abbas.session_replay_player.player

import `fun`.abbas.session_replay_player.player.model.PlayerSettings
import `fun`.abbas.session_replay_player.player.renderer.SourcePoint
import `fun`.abbas.session_replay_player.replay.model.ReplayEvent
import `fun`.abbas.session_replay_player.replay.model.ReplayHit
import `fun`.abbas.session_replay_player.replay.model.ReplayNode
import `fun`.abbas.session_replay_player.replay.model.ReplayNodeRef
import `fun`.abbas.session_replay_player.replay.model.ReplayState
import kotlin.math.max
import kotlin.math.min
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

object EventWindow {
    fun filterVisible(
        events: List<ReplayEvent>,
        positionMs: Long,
        lookbackMs: Long = PlayerSettings.EVENT_LOOKBACK_MS,
    ): List<ReplayEvent> {
        val minTs = positionMs - lookbackMs
        return events.filter { it.timestampMs in minTs..positionMs }
    }

    /** True when [timestampMs] falls in the overlay lookback window ending at [positionMs]. */
    fun isNearPosition(
        timestampMs: Long,
        positionMs: Long,
        lookbackMs: Long = PlayerSettings.EVENT_LOOKBACK_MS,
    ): Boolean {
        val minTs = positionMs - lookbackMs
        return timestampMs in minTs..positionMs
    }
}

fun ReplayEvent.sourcePointOrNull(): SourcePoint? {
    val payload = payload ?: return null
    val obj = runCatching { payload.jsonObject }.getOrNull() ?: return null
    val x = obj.double("x") ?: return null
    val y = obj.double("y") ?: return null
    return SourcePoint(x, y)
}

fun ReplayEvent.scrollDeltaOrNull(): SourcePoint? {
    val payload = payload ?: return null
    val obj = runCatching { payload.jsonObject }.getOrNull() ?: return null
    val dx = obj.double("dx") ?: obj.double("deltaX") ?: 0.0
    val dy = obj.double("dy") ?: obj.double("deltaY") ?: 0.0
    if (dx == 0.0 && dy == 0.0) return null
    return SourcePoint(dx, dy)
}

private fun JsonObject.double(key: String): Double? =
    this[key]?.jsonPrimitive?.doubleOrNull

fun ReplayState.reachableNodeIds(): Set<Long> =
    reachableInTree(nodes, rootIds)

fun ReplayState.unreachableNodeIds(): List<Long> {
    val reachable = reachableNodeIds()
    return nodes.keys.filterNot { it in reachable }
}

fun ReplayState.unreachableNodeRefs(): List<ReplayNodeRef> {
    if (windows.isEmpty()) {
        return unreachableNodeIds().map { ReplayNodeRef(null, it) }
    }
    return windows.flatMap { window ->
        val tree = window.nodes.associateBy { it.id }
        val roots = window.nodes.filter { it.parentId == null }.map { it.id }
        val reachable = reachableInTree(tree, roots)
        window.nodes
            .asSequence()
            .map { it.id }
            .filterNot { it in reachable }
            .map { ReplayNodeRef(window.id, it) }
            .toList()
    }
}

private fun reachableInTree(
    nodes: Map<Long, ReplayNode>,
    rootIds: List<Long>,
): Set<Long> {
    val visited = LinkedHashSet<Long>()
    val stack = ArrayDeque<Long>()
    rootIds.forEach { stack.add(it) }
    while (stack.isNotEmpty()) {
        val id = stack.removeLast()
        if (!visited.add(id)) continue
        val node = nodes[id] ?: continue
        node.children.forEach { stack.add(it) }
    }
    return visited
}

/**
 * Top-most visible node at [x],[y]. Multi-window: top zIndex first, then child-first within a window.
 * Legacy single-window: uses [ReplayState.rootIds] / [ReplayState.nodes].
 */
fun ReplayState.hitTest(x: Double, y: Double): ReplayHit? {
    if (windows.isEmpty()) {
        return hitTestSingleWindow(nodes, rootIds, x, y)
            ?.let { ReplayHit(ReplayNodeRef(null, it.id), it) }
    }

    for (window in windows
        .asSequence()
        .filter { it.visible }
        .sortedByDescending { it.zIndex }
    ) {
        val tree = window.nodes.associateBy { it.id }
        val roots = window.nodes.filter { it.parentId == null }.map { it.id }
        hitTestSingleWindow(tree, roots, x, y)?.let { node ->
            return ReplayHit(ReplayNodeRef(window.id, node.id), node)
        }
    }
    return null
}

private fun hitTestSingleWindow(
    nodes: Map<Long, ReplayNode>,
    rootIds: List<Long>,
    x: Double,
    y: Double,
): ReplayNode? {
    for (rootId in rootIds.asReversed()) {
        val hit = hitTestNode(
            nodes = nodes,
            id = rootId,
            x = x,
            y = y,
            ancestorVisible = true,
            ancestorAlpha = 1.0,
            clipLeft = Double.NEGATIVE_INFINITY,
            clipTop = Double.NEGATIVE_INFINITY,
            clipRight = Double.POSITIVE_INFINITY,
            clipBottom = Double.POSITIVE_INFINITY,
            depth = 0,
            visited = HashSet(),
        )
        if (hit != null) return hit
    }
    return null
}

private fun hitTestNode(
    nodes: Map<Long, ReplayNode>,
    id: Long,
    x: Double,
    y: Double,
    ancestorVisible: Boolean,
    ancestorAlpha: Double,
    clipLeft: Double,
    clipTop: Double,
    clipRight: Double,
    clipBottom: Double,
    depth: Int,
    visited: MutableSet<Long>,
): ReplayNode? {
    if (depth > MAX_HIT_TEST_DEPTH) return null
    if (!visited.add(id)) return null
    val node = nodes[id] ?: return null

    val visible = ancestorVisible && node.visibility.equals("visible", ignoreCase = true)
    val alpha = ancestorAlpha * node.alpha
    if (!visible || alpha <= 0.0) return null

    val left = max(node.left, clipLeft)
    val top = max(node.top, clipTop)
    val right = min(node.right, clipRight)
    val bottom = min(node.bottom, clipBottom)
    if (right < left || bottom < top) return null

    // Front-to-back: later siblings are drawn above earlier ones.
    for (childId in node.children.asReversed()) {
        val childHit = hitTestNode(
            nodes = nodes,
            id = childId,
            x = x,
            y = y,
            ancestorVisible = visible,
            ancestorAlpha = alpha,
            clipLeft = left,
            clipTop = top,
            clipRight = right,
            clipBottom = bottom,
            depth = depth + 1,
            visited = visited,
        )
        if (childHit != null) return childHit
    }

    val inside = x >= left && x <= right && y >= top && y <= bottom
    return if (inside) node else null
}

private const val MAX_HIT_TEST_DEPTH = 256
