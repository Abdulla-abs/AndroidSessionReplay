package `fun`.abbas.replay.recorder.capture.image

import `fun`.abbas.replay.recorder.writer.model.NodeChanges
import `fun`.abbas.replay.recorder.writer.model.ReplayWindowSnapshot
import `fun`.abbas.replay.recorder.writer.model.UpdateNode
import `fun`.abbas.replay.recorder.writer.model.WindowDiffFrame

/**
 * Emits an image delta only when it can reproduce the whole scene update in one frame.
 * Changes to layout, window metadata or multiple windows use a scene snapshot.
 */
internal fun imageOnlyWindowDiff(
    timestampMs: Long,
    previous: List<ReplayWindowSnapshot>,
    current: List<ReplayWindowSnapshot>,
): WindowDiffFrame? {
    if (previous.size != current.size) return null
    var diff: WindowDiffFrame? = null
    for (index in current.indices) {
        val before = previous[index]
        val after = current[index]
        if (before == after) continue
        if (diff != null || before.nodes.size != after.nodes.size || before.copy(nodes = after.nodes) != after) {
            return null
        }

        val operations = ArrayList<UpdateNode>()
        for (nodeIndex in after.nodes.indices) {
            val oldNode = before.nodes[nodeIndex]
            val newNode = after.nodes[nodeIndex]
            if (oldNode == newNode) continue
            if (oldNode.type != "image" || oldNode.copy(resourceId = newNode.resourceId) != newNode) {
                return null
            }
            operations += UpdateNode(
                nodeId = newNode.id,
                changes = NodeChanges(
                    resourceId = newNode.resourceId,
                    clearResourceId = newNode.resourceId == null,
                ),
            )
        }
        if (operations.isEmpty()) return null
        diff = WindowDiffFrame(timestampMs, after.id, operations)
    }
    return diff
}
