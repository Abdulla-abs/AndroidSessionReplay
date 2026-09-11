package `fun`.abbas.session_replay_player.replay.timeline

import `fun`.abbas.session_replay_player.replay.decoder.ReplayDecodeError
import `fun`.abbas.session_replay_player.replay.model.AddNode
import `fun`.abbas.session_replay_player.replay.model.DiffFrame
import `fun`.abbas.session_replay_player.replay.model.DiffOperation
import `fun`.abbas.session_replay_player.replay.model.FullSnapshotFrame
import `fun`.abbas.session_replay_player.replay.model.NodeChanges
import `fun`.abbas.session_replay_player.replay.model.RemoveNode
import `fun`.abbas.session_replay_player.replay.model.ReplayEvent
import `fun`.abbas.session_replay_player.replay.model.ReplayNode
import `fun`.abbas.session_replay_player.replay.model.ReplayState
import `fun`.abbas.session_replay_player.replay.model.ReplayWindowSnapshot
import `fun`.abbas.session_replay_player.replay.model.SetChildren
import `fun`.abbas.session_replay_player.replay.model.SetRootIds
import `fun`.abbas.session_replay_player.replay.model.UnknownDiffOperation
import `fun`.abbas.session_replay_player.replay.model.UpdateNode

/**
 * Applies Full Snapshot / Diff operations onto a temporary mutable tree,
 * then freezes an immutable [ReplayState].
 */
object ReplayStateReducer {

    fun fromFullSnapshot(
        frame: FullSnapshotFrame,
        positionMs: Long,
        visibleEvents: List<ReplayEvent>,
        screenshotResourceId: String? = null,
    ): ReplayState {
        val working = MutableReplayState.fromFull(frame)
        val windows = if (frame.windows.isNotEmpty()) frame.windows else frame.windowId?.let {
            listOf(ReplayWindowSnapshot(id = it, name = frame.screenId ?: it, nodes = frame.nodes))
        }.orEmpty()
        return working.toReplayState(positionMs, visibleEvents, screenshotResourceId, windows)
    }

    fun applyDiff(
        base: MutableReplayState,
        frame: DiffFrame,
        frameIndex: Int,
    ): Result<Unit> {
        frame.operations.forEachIndexed { operationIndex, operation ->
            val error = base.applyOperation(operation, frameIndex, operationIndex)
            if (error != null) {
                return Result.failure(error)
            }
        }
        val topologyError = base.validateTopology(frameIndex)
        return if (topologyError != null) {
            Result.failure(topologyError)
        } else {
            Result.success(Unit)
        }
    }

    class MutableReplayState private constructor(
        private val nodes: LinkedHashMap<Long, ReplayNode>,
        private var rootIds: ArrayList<Long>,
        var screenId: String?,
    ) {
        fun copy(): MutableReplayState = MutableReplayState(
            nodes = LinkedHashMap(nodes.mapValues { (_, node) ->
                node.copy(children = node.children.toList())
            }),
            rootIds = ArrayList(rootIds),
            screenId = screenId,
        )

        fun toReplayState(
            positionMs: Long,
            visibleEvents: List<ReplayEvent>,
            screenshotResourceId: String? = null,
            windows: List<ReplayWindowSnapshot> = emptyList(),
        ): ReplayState = ReplayState(
            timestampMs = positionMs,
            screenId = screenId,
            nodes = LinkedHashMap(nodes.mapValues { (_, node) ->
                node.copy(children = node.children.toList())
            }),
            rootIds = rootIds.toList(),
            visibleEvents = visibleEvents,
            screenshotResourceId = screenshotResourceId,
            windows = windows,
        )

        fun applyOperation(
            operation: DiffOperation,
            frameIndex: Int,
            operationIndex: Int,
        ): ReplayDecodeError.DiffApplyError? = when (operation) {
            is AddNode -> addNode(operation, frameIndex, operationIndex)
            is RemoveNode -> removeNode(operation, frameIndex, operationIndex)
            is UpdateNode -> updateNode(operation, frameIndex, operationIndex)
            is SetChildren -> setChildren(operation, frameIndex, operationIndex)
            is SetRootIds -> setRootIds(operation, frameIndex, operationIndex)
            is UnknownDiffOperation -> diffError(
                frameIndex,
                operationIndex,
                "unknown Diff operation type '${operation.rawType}'",
            )
        }

        fun validateTopology(frameIndex: Int): ReplayDecodeError.DiffApplyError? {
            val claimedByParent = HashMap<Long, Long>(nodes.size)
            for (node in nodes.values) {
                val seen = HashSet<Long>(node.children.size)
                for (childId in node.children) {
                    if (!seen.add(childId)) {
                        return diffError(
                            frameIndex,
                            -1,
                            "node ${node.id} children contains duplicate id $childId",
                        )
                    }
                    if (childId !in nodes) {
                        return diffError(
                            frameIndex,
                            -1,
                            "node ${node.id} children reference missing id $childId",
                        )
                    }
                    val child = nodes.getValue(childId)
                    if (child.parentId != node.id) {
                        return diffError(
                            frameIndex,
                            -1,
                            "node $childId parentId does not match parent ${node.id}",
                        )
                    }
                    val previous = claimedByParent.put(childId, node.id)
                    if (previous != null) {
                        return diffError(
                            frameIndex,
                            -1,
                            "node $childId is referenced by multiple parents",
                        )
                    }
                }
            }

            for (node in nodes.values) {
                val parentId = node.parentId
                if (parentId == null) {
                    if (node.id !in rootIds) {
                        return diffError(
                            frameIndex,
                            -1,
                            "root node ${node.id} is not listed in rootIds",
                        )
                    }
                    if (claimedByParent.containsKey(node.id)) {
                        return diffError(
                            frameIndex,
                            -1,
                            "root node ${node.id} appears in another node's children",
                        )
                    }
                } else {
                    if (parentId !in nodes) {
                        return diffError(
                            frameIndex,
                            -1,
                            "node ${node.id} parentId $parentId does not exist",
                        )
                    }
                    val parent = nodes.getValue(parentId)
                    if (node.id !in parent.children) {
                        return diffError(
                            frameIndex,
                            -1,
                            "node ${node.id} parentId=$parentId but is not listed in parent children",
                        )
                    }
                    if (node.id in rootIds) {
                        return diffError(
                            frameIndex,
                            -1,
                            "non-root node ${node.id} is listed in rootIds",
                        )
                    }
                }
            }

            for (rootId in rootIds) {
                if (rootId !in nodes) {
                    return diffError(frameIndex, -1, "rootIds references missing id $rootId")
                }
                if (nodes.getValue(rootId).parentId != null) {
                    return diffError(
                        frameIndex,
                        -1,
                        "rootIds entry $rootId has a non-null parentId",
                    )
                }
            }
            if (rootIds.toSet().size != rootIds.size) {
                return diffError(frameIndex, -1, "rootIds contains duplicates")
            }

            if (nodes.isEmpty()) {
                return if (rootIds.isEmpty()) {
                    null
                } else {
                    diffError(frameIndex, -1, "rootIds is non-empty but nodes are empty")
                }
            }

            if (rootIds.isEmpty()) {
                return diffError(frameIndex, -1, "state must contain at least one root")
            }

            val visiting = HashSet<Long>()
            val visited = HashSet<Long>()

            fun dfs(nodeId: Long): ReplayDecodeError.DiffApplyError? {
                if (nodeId in visiting) {
                    return diffError(frameIndex, -1, "node tree contains a cycle involving $nodeId")
                }
                if (nodeId in visited) return null
                visiting.add(nodeId)
                for (childId in nodes.getValue(nodeId).children) {
                    dfs(childId)?.let { return it }
                }
                visiting.remove(nodeId)
                visited.add(nodeId)
                return null
            }

            for (rootId in rootIds) {
                dfs(rootId)?.let { return it }
            }
            if (visited.size != nodes.size) {
                return diffError(
                    frameIndex,
                    -1,
                    "not all nodes are reachable from roots " +
                        "(visited=${visited.size}, total=${nodes.size})",
                )
            }
            return null
        }

        private fun addNode(
            op: AddNode,
            frameIndex: Int,
            operationIndex: Int,
        ): ReplayDecodeError.DiffApplyError? {
            val node = op.node
            if (node.id in nodes) {
                return diffError(frameIndex, operationIndex, "AddNode id ${node.id} already exists")
            }
            validateNodeFields(node, frameIndex, operationIndex)?.let { return it }
            nodes[node.id] = node.copy(children = node.children.toList())
            return null
        }

        private fun removeNode(
            op: RemoveNode,
            frameIndex: Int,
            operationIndex: Int,
        ): ReplayDecodeError.DiffApplyError? {
            val nodeId = op.nodeId
            if (nodeId !in nodes) {
                return diffError(frameIndex, operationIndex, "RemoveNode id $nodeId does not exist")
            }
            if (nodeId in rootIds) {
                return diffError(
                    frameIndex,
                    operationIndex,
                    "RemoveNode id $nodeId is still listed in rootIds",
                )
            }
            for (node in nodes.values) {
                if (nodeId in node.children) {
                    return diffError(
                        frameIndex,
                        operationIndex,
                        "RemoveNode id $nodeId is still referenced by node ${node.id}",
                    )
                }
            }
            nodes.remove(nodeId)
            return null
        }

        private fun updateNode(
            op: UpdateNode,
            frameIndex: Int,
            operationIndex: Int,
        ): ReplayDecodeError.DiffApplyError? {
            val existing = nodes[op.nodeId]
                ?: return diffError(
                    frameIndex,
                    operationIndex,
                    "UpdateNode id ${op.nodeId} does not exist",
                )
            val updated = applyChanges(existing, op.changes)
            validateNodeFields(updated, frameIndex, operationIndex)?.let { return it }
            if (op.changes.children != null) {
                val seen = HashSet<Long>(updated.children.size)
                for (childId in updated.children) {
                    if (!seen.add(childId)) {
                        return diffError(
                            frameIndex,
                            operationIndex,
                            "UpdateNode children contains duplicate id $childId",
                        )
                    }
                    if (childId !in nodes && childId != updated.id) {
                        return diffError(
                            frameIndex,
                            operationIndex,
                            "UpdateNode children reference missing id $childId",
                        )
                    }
                }
            }
            nodes[op.nodeId] = updated
            return null
        }

        private fun setChildren(
            op: SetChildren,
            frameIndex: Int,
            operationIndex: Int,
        ): ReplayDecodeError.DiffApplyError? {
            val parent = nodes[op.nodeId]
                ?: return diffError(
                    frameIndex,
                    operationIndex,
                    "SetChildren id ${op.nodeId} does not exist",
                )
            val seen = HashSet<Long>(op.children.size)
            for (childId in op.children) {
                if (!seen.add(childId)) {
                    return diffError(
                        frameIndex,
                        operationIndex,
                        "SetChildren children contains duplicate id $childId",
                    )
                }
                if (childId !in nodes) {
                    return diffError(
                        frameIndex,
                        operationIndex,
                        "SetChildren children reference missing id $childId",
                    )
                }
            }

            // Detach previous children that are no longer listed.
            for (oldChildId in parent.children) {
                if (oldChildId !in op.children) {
                    val oldChild = nodes[oldChildId] ?: continue
                    if (oldChild.parentId == parent.id) {
                        nodes[oldChildId] = oldChild.copy(parentId = null)
                    }
                }
            }

            for (childId in op.children) {
                val child = nodes.getValue(childId)
                nodes[childId] = child.copy(parentId = parent.id)
            }
            nodes[op.nodeId] = parent.copy(children = op.children.toList())
            return null
        }

        private fun setRootIds(
            op: SetRootIds,
            frameIndex: Int,
            operationIndex: Int,
        ): ReplayDecodeError.DiffApplyError? {
            val seen = HashSet<Long>(op.rootIds.size)
            for (rootId in op.rootIds) {
                if (!seen.add(rootId)) {
                    return diffError(
                        frameIndex,
                        operationIndex,
                        "SetRootIds contains duplicate id $rootId",
                    )
                }
                if (rootId !in nodes) {
                    return diffError(
                        frameIndex,
                        operationIndex,
                        "SetRootIds references missing id $rootId",
                    )
                }
            }
            for (rootId in op.rootIds) {
                val node = nodes.getValue(rootId)
                nodes[rootId] = node.copy(parentId = null)
            }
            rootIds = ArrayList(op.rootIds)
            return null
        }

        private fun applyChanges(node: ReplayNode, changes: NodeChanges): ReplayNode {
            val parentId = when {
                changes.clearParentId -> null
                changes.parentId != null -> changes.parentId
                else -> node.parentId
            }
            val text = when {
                changes.clearText -> null
                changes.text != null -> changes.text
                else -> node.text
            }
            val resourceId = when {
                changes.clearResourceId -> null
                changes.resourceId != null -> changes.resourceId
                else -> node.resourceId
            }
            return node.copy(
                parentId = parentId,
                type = changes.type ?: node.type,
                left = changes.left ?: node.left,
                top = changes.top ?: node.top,
                right = changes.right ?: node.right,
                bottom = changes.bottom ?: node.bottom,
                visibility = changes.visibility ?: node.visibility,
                alpha = changes.alpha ?: node.alpha,
                text = text,
                children = changes.children?.toList() ?: node.children,
                resourceId = resourceId,
            )
        }

        private fun validateNodeFields(
            node: ReplayNode,
            frameIndex: Int,
            operationIndex: Int,
        ): ReplayDecodeError.DiffApplyError? {
            val coords = listOf(node.left, node.top, node.right, node.bottom)
            if (coords.any { !it.isFinite() }) {
                return diffError(frameIndex, operationIndex, "node ${node.id} bounds must be finite")
            }
            if (node.right < node.left) {
                return diffError(
                    frameIndex,
                    operationIndex,
                    "node ${node.id} bounds require right >= left",
                )
            }
            if (node.bottom < node.top) {
                return diffError(
                    frameIndex,
                    operationIndex,
                    "node ${node.id} bounds require bottom >= top",
                )
            }
            if (node.alpha < 0.0 || node.alpha > 1.0 || !node.alpha.isFinite()) {
                return diffError(
                    frameIndex,
                    operationIndex,
                    "node ${node.id} alpha must be in [0.0, 1.0]",
                )
            }
            if (node.visibility.isBlank()) {
                return diffError(
                    frameIndex,
                    operationIndex,
                    "node ${node.id} visibility must not be blank",
                )
            }
            if (node.type.isBlank()) {
                return diffError(
                    frameIndex,
                    operationIndex,
                    "node ${node.id} type must not be blank",
                )
            }
            return null
        }

        private fun diffError(
            frameIndex: Int,
            operationIndex: Int,
            reason: String,
        ) = ReplayDecodeError.DiffApplyError(frameIndex, operationIndex, reason)

        companion object {
            fun fromFull(frame: FullSnapshotFrame): MutableReplayState {
                val nodes = LinkedHashMap<Long, ReplayNode>(frame.nodes.size)
                for (node in frame.nodes) {
                    nodes[node.id] = node.copy(children = node.children.toList())
                }
                val rootIds = frame.nodes
                    .asSequence()
                    .filter { it.parentId == null }
                    .map { it.id }
                    .toCollection(ArrayList())
                return MutableReplayState(nodes, rootIds, frame.screenId)
            }
        }
    }
}
