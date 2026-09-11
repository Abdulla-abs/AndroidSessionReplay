package `fun`.abbas.session_replay_player.replay.decoder

import `fun`.abbas.session_replay_player.replay.model.AddNode
import `fun`.abbas.session_replay_player.replay.model.DiffFrame
import `fun`.abbas.session_replay_player.replay.model.FullSnapshotFrame
import `fun`.abbas.session_replay_player.replay.model.ReplayDocument
import `fun`.abbas.session_replay_player.replay.model.ReplayHeader
import `fun`.abbas.session_replay_player.replay.model.ReplayNode
import `fun`.abbas.session_replay_player.replay.model.ReplayResource
import `fun`.abbas.session_replay_player.replay.model.ScreenshotFrame
import `fun`.abbas.session_replay_player.replay.model.UpdateNode
import `fun`.abbas.session_replay_player.replay.resource.ReplayResourceLimits

internal object ReplayValidator {
    const val SUPPORTED_FORMAT = "android-session-replay"
    const val VERSION_V1 = 1
    const val VERSION_V2 = 2
    /** @deprecated Prefer [VERSION_V1] / [VERSION_V2]; kept for call sites that mean “legacy default”. */
    const val SUPPORTED_VERSION = VERSION_V1

    private val defaultResourceLimits = ReplayResourceLimits()

    fun isSupportedVersion(version: Int): Boolean =
        version == VERSION_V1 || version == VERSION_V2

    /** Logical JSON Format version for a frame list (PB has no JSON version field). */
    fun documentVersionFor(frames: List<`fun`.abbas.session_replay_player.replay.model.ReplayFrame>): Int =
        if (frames.any {
                it is `fun`.abbas.session_replay_player.replay.model.SceneSnapshotFrame ||
                    it is `fun`.abbas.session_replay_player.replay.model.WindowDiffFrame
            }
        ) {
            VERSION_V2
        } else {
            VERSION_V1
        }

    fun validate(document: ReplayDocument): ReplayDecodeError? {
        if (document.format != SUPPORTED_FORMAT) {
            return ReplayDecodeError.UnsupportedFormat(document.format)
        }
        if (!isSupportedVersion(document.version)) {
            return ReplayDecodeError.UnsupportedVersion(document.version)
        }
        val isV2 = document.version == VERSION_V2

        validateHeader(document.header)?.let { return it }
        validateResources(document.resources)?.let { return it }
        val resourcesById = document.resources.associateBy { it.id }
        val knownWindowIds = LinkedHashSet<String>()
        var hasRecoveryPoint = false

        var previousTimestamp = -1L
        document.frames.forEachIndexed { index, frame ->
            if (frame.timestampMs < 0) {
                return ReplayDecodeError.InvalidFrame(index, "timestampMs must be non-negative")
            }
            if (frame.timestampMs < previousTimestamp) {
                return ReplayDecodeError.InvalidFrame(
                    index,
                    "timestampMs must be non-decreasing (previous=$previousTimestamp, current=${frame.timestampMs})",
                )
            }
            previousTimestamp = frame.timestampMs

            when (frame) {
                is FullSnapshotFrame -> {
                    validateFullSnapshot(index, frame, resourcesById)?.let { return it }
                    hasRecoveryPoint = true
                    rememberFullWindows(frame, knownWindowIds)
                }
                is `fun`.abbas.session_replay_player.replay.model.SceneSnapshotFrame -> {
                    if (!isV2) {
                        return ReplayDecodeError.InvalidFrame(
                            index,
                            "scene requires format version $VERSION_V2",
                        )
                    }
                    validateSceneSnapshot(index, frame, resourcesById)?.let { return it }
                    hasRecoveryPoint = true
                    knownWindowIds.clear()
                    knownWindowIds.addAll(frame.windows.map { it.id })
                }
                is DiffFrame ->
                    validateDiffFrame(index, frame, resourcesById)?.let { return it }
                is ScreenshotFrame ->
                    validateScreenshotFrame(index, frame, resourcesById)?.let { return it }
                is `fun`.abbas.session_replay_player.replay.model.WindowDiffFrame -> {
                    if (!isV2) {
                        return ReplayDecodeError.InvalidFrame(
                            index,
                            "windowDiff requires format version $VERSION_V2",
                        )
                    }
                    validateWindowDiffFrame(
                        index,
                        frame,
                        resourcesById,
                        knownWindowIds,
                        hasRecoveryPoint,
                    )?.let { return it }
                }
            }
        }

        var previousEventTimestamp = -1L
        document.events.forEachIndexed { index, event ->
            if (event.timestampMs < 0) {
                return ReplayDecodeError.InvalidJson(
                    "event at index $index: timestampMs must be non-negative",
                )
            }
            if (event.timestampMs < previousEventTimestamp) {
                return ReplayDecodeError.InvalidJson(
                    "event at index $index: timestampMs must be non-decreasing " +
                        "(previous=$previousEventTimestamp, current=${event.timestampMs})",
                )
            }
            previousEventTimestamp = event.timestampMs
        }

        return null
    }

    private fun validateResources(resources: List<ReplayResource>): ReplayDecodeError? {
        val seen = HashSet<String>(resources.size)
        var declaredTotal = 0L
        for (resource in resources) {
            if (resource.id.isBlank()) {
                return ReplayDecodeError.InvalidJson("resource id must not be blank")
            }
            if (!seen.add(resource.id)) {
                return ReplayDecodeError.InvalidJson("duplicate resource id ${resource.id}")
            }
            if (resource.type.isBlank()) {
                return ReplayDecodeError.InvalidJson("resource ${resource.id} type must not be blank")
            }
            if (resource.mimeType.isBlank()) {
                return ReplayDecodeError.InvalidJson(
                    "resource ${resource.id} mimeType must not be blank",
                )
            }
            if (resource.width <= 0 || resource.height <= 0) {
                return ReplayDecodeError.InvalidJson(
                    "resource ${resource.id} width/height must be > 0",
                )
            }
            if (resource.byteSize < 0) {
                return ReplayDecodeError.InvalidJson(
                    "resource ${resource.id} byteSize must be non-negative",
                )
            }
            if (resource.byteSize > defaultResourceLimits.maxSingleResourceBytes) {
                return ReplayDecodeError.InvalidJson(
                    "resource ${resource.id} byteSize exceeds maxSingleResourceBytes",
                )
            }
            val maxTotal = defaultResourceLimits.maxTotalResourceBytes
            if (resource.byteSize > maxTotal - declaredTotal) {
                return ReplayDecodeError.InvalidJson(
                    "declared resource byteSize sum exceeds maxTotalResourceBytes",
                )
            }
            declaredTotal += resource.byteSize
        }
        return null
    }

    private fun validateHeader(header: ReplayHeader): ReplayDecodeError? {
        if (header.screenWidthPx <= 0) {
            return ReplayDecodeError.InvalidHeader("screenWidthPx must be > 0")
        }
        if (header.screenHeightPx <= 0) {
            return ReplayDecodeError.InvalidHeader("screenHeightPx must be > 0")
        }
        if (!header.density.isFinite() || header.density <= 0.0) {
            return ReplayDecodeError.InvalidHeader("density must be a finite value > 0")
        }
        if (header.createdAtMs < 0) {
            return ReplayDecodeError.InvalidHeader("createdAtMs must be non-negative")
        }
        if (header.orientation.isBlank()) {
            return ReplayDecodeError.InvalidHeader("orientation must not be blank")
        }
        if (header.recorderVersion.isBlank()) {
            return ReplayDecodeError.InvalidHeader("recorderVersion must not be blank")
        }
        return null
    }

    private fun rememberFullWindows(
        frame: FullSnapshotFrame,
        knownWindowIds: MutableSet<String>,
    ) {
        if (frame.windows.isNotEmpty()) {
            knownWindowIds.clear()
            knownWindowIds.addAll(frame.windows.map { it.id })
            return
        }
        val windowId = frame.windowId
        if (!windowId.isNullOrBlank()) {
            knownWindowIds.add(windowId)
        }
    }

    private fun validateWindowDiffFrame(
        frameIndex: Int,
        frame: `fun`.abbas.session_replay_player.replay.model.WindowDiffFrame,
        resourcesById: Map<String, ReplayResource>,
        knownWindowIds: Set<String>,
        hasRecoveryPoint: Boolean,
    ): ReplayDecodeError? {
        if (frame.windowId.isBlank()) {
            return ReplayDecodeError.InvalidFrame(frameIndex, "windowDiff windowId must not be blank")
        }
        if (!hasRecoveryPoint) {
            return ReplayDecodeError.InvalidFrame(
                frameIndex,
                "windowDiff requires a prior Full or Scene Snapshot recovery point",
            )
        }
        if (frame.windowId !in knownWindowIds) {
            return ReplayDecodeError.InvalidFrame(
                frameIndex,
                "windowDiff target window '${frame.windowId}' does not exist",
            )
        }
        frame.operations.forEachIndexed { operationIndex, operation ->
            when (operation) {
                is AddNode -> {
                    validateNodeResourceRef(
                        frameIndex,
                        operation.node,
                        resourcesById,
                        "windowDiff operation $operationIndex AddNode",
                    )?.let { return it }
                }
                is UpdateNode -> {
                    val resourceId = operation.changes.resourceId
                    if (resourceId != null) {
                        validateResourceExists(
                            frameIndex,
                            resourceId,
                            resourcesById,
                            "windowDiff operation $operationIndex UpdateNode",
                        )?.let { return it }
                    }
                }
                else -> Unit
            }
        }
        return null
    }

    private fun validateDiffFrame(
        frameIndex: Int,
        frame: DiffFrame,
        resourcesById: Map<String, ReplayResource>,
    ): ReplayDecodeError? {
        frame.operations.forEachIndexed { operationIndex, operation ->
            when (operation) {
                is AddNode -> {
                    validateNodeResourceRef(
                        frameIndex,
                        operation.node,
                        resourcesById,
                        "Diff operation $operationIndex AddNode",
                    )?.let { return it }
                }
                is UpdateNode -> {
                    val resourceId = operation.changes.resourceId
                    if (resourceId != null) {
                        validateResourceExists(
                            frameIndex,
                            resourceId,
                            resourcesById,
                            "Diff operation $operationIndex UpdateNode",
                        )?.let { return it }
                    }
                }
                else -> Unit
            }
        }
        return null
    }

    private fun validateScreenshotFrame(
        frameIndex: Int,
        frame: ScreenshotFrame,
        resourcesById: Map<String, ReplayResource>,
    ): ReplayDecodeError? {
        if (frame.resourceId.isBlank()) {
            return ReplayDecodeError.InvalidFrame(frameIndex, "screenshot resourceId must not be blank")
        }
        if (frame.sourceWidthPx <= 0 || frame.sourceHeightPx <= 0) {
            return ReplayDecodeError.InvalidFrame(
                frameIndex,
                "screenshot sourceWidthPx/sourceHeightPx must be > 0",
            )
        }
        val resource = resourcesById[frame.resourceId]
            ?: return ReplayDecodeError.InvalidFrame(
                frameIndex,
                "screenshot resourceId '${frame.resourceId}' does not exist",
            )
        if (!isImageResource(resource)) {
            return ReplayDecodeError.InvalidFrame(
                frameIndex,
                "screenshot resource '${frame.resourceId}' must be an image " +
                    "(type=${resource.type}, mimeType=${resource.mimeType})",
            )
        }
        if (resource.width != frame.sourceWidthPx || resource.height != frame.sourceHeightPx) {
            return ReplayDecodeError.InvalidFrame(
                frameIndex,
                "screenshot source size ${frame.sourceWidthPx}x${frame.sourceHeightPx} " +
                    "does not match resource ${resource.id} ${resource.width}x${resource.height}",
            )
        }
        return null
    }

    private fun validateFullSnapshot(
        frameIndex: Int,
        frame: FullSnapshotFrame,
        resourcesById: Map<String, ReplayResource>,
    ): ReplayDecodeError? {
        val windowIds = HashSet<String>(frame.windows.size)
        for (window in frame.windows) {
            if (!windowIds.add(window.id) || window.id.isBlank()) {
                return ReplayDecodeError.InvalidFrame(frameIndex, "duplicate or blank window id")
            }
            if (window.right < window.left || window.bottom < window.top ||
                listOf(window.left, window.top, window.right, window.bottom).any { !it.isFinite() }) {
                return ReplayDecodeError.InvalidFrame(frameIndex, "invalid bounds for window ${window.id}")
            }
            if (window.dimAmount !in 0.0..1.0 || !window.dimAmount.isFinite()) {
                return ReplayDecodeError.InvalidFrame(frameIndex, "invalid dimAmount for window ${window.id}")
            }
        }
        val nodesById = HashMap<Long, ReplayNode>(frame.nodes.size)

        for (node in frame.nodes) {
            if (node.id in nodesById) {
                return ReplayDecodeError.InvalidFrame(
                    frameIndex,
                    "duplicate node id ${node.id}",
                )
            }
            validateNodeBounds(frameIndex, node)?.let { return it }
            if (node.alpha < 0.0 || node.alpha > 1.0 || !node.alpha.isFinite()) {
                return ReplayDecodeError.InvalidFrame(
                    frameIndex,
                    "node ${node.id} alpha must be in [0.0, 1.0]",
                )
            }
            if (node.visibility.isBlank()) {
                return ReplayDecodeError.InvalidFrame(
                    frameIndex,
                    "node ${node.id} visibility must not be blank",
                )
            }
            if (node.type.isBlank()) {
                return ReplayDecodeError.InvalidFrame(
                    frameIndex,
                    "node ${node.id} type must not be blank",
                )
            }
            validateNodeResourceRef(frameIndex, node, resourcesById)?.let { return it }
            nodesById[node.id] = node
        }

        validateParentChildConsistency(frameIndex, frame.nodes, nodesById)?.let { return it }
        validateTreeTopology(frameIndex, frame.nodes, nodesById)?.let { return it }
        return null
    }

    private fun validateSceneSnapshot(
        frameIndex: Int,
        frame: `fun`.abbas.session_replay_player.replay.model.SceneSnapshotFrame,
        resourcesById: Map<String, ReplayResource>,
    ): ReplayDecodeError? {
        val windowIds = HashSet<String>(frame.windows.size)
        for (window in frame.windows) {
            if (!windowIds.add(window.id) || window.id.isBlank()) {
                return ReplayDecodeError.InvalidFrame(frameIndex, "duplicate or blank window id")
            }
            if (window.right < window.left || window.bottom < window.top ||
                listOf(window.left, window.top, window.right, window.bottom).any { !it.isFinite() }
            ) {
                return ReplayDecodeError.InvalidFrame(frameIndex, "invalid bounds for window ${window.id}")
            }
            if (window.dimAmount !in 0.0..1.0 || !window.dimAmount.isFinite()) {
                return ReplayDecodeError.InvalidFrame(frameIndex, "invalid dimAmount for window ${window.id}")
            }
            val nodesById = HashMap<Long, ReplayNode>(window.nodes.size)
            for (node in window.nodes) {
                if (node.id in nodesById) {
                    return ReplayDecodeError.InvalidFrame(frameIndex, "duplicate node id ${node.id}")
                }
                validateNodeBounds(frameIndex, node)?.let { return it }
                if (node.alpha < 0.0 || node.alpha > 1.0 || !node.alpha.isFinite()) {
                    return ReplayDecodeError.InvalidFrame(
                        frameIndex,
                        "node ${node.id} alpha must be in [0.0, 1.0]",
                    )
                }
                if (node.visibility.isBlank() || node.type.isBlank()) {
                    return ReplayDecodeError.InvalidFrame(
                        frameIndex,
                        "node ${node.id} type/visibility must not be blank",
                    )
                }
                validateNodeResourceRef(frameIndex, node, resourcesById)?.let { return it }
                nodesById[node.id] = node
            }
            validateParentChildConsistency(frameIndex, window.nodes, nodesById)?.let { return it }
            validateTreeTopology(frameIndex, window.nodes, nodesById)?.let { return it }
        }
        return null
    }

    private fun validateNodeResourceRef(
        frameIndex: Int,
        node: ReplayNode,
        resourcesById: Map<String, ReplayResource>,
        context: String = "node ${node.id}",
    ): ReplayDecodeError? {
        val resourceId = node.resourceId ?: return null
        return validateResourceExists(frameIndex, resourceId, resourcesById, context)
    }

    private fun validateResourceExists(
        frameIndex: Int,
        resourceId: String,
        resourcesById: Map<String, ReplayResource>,
        context: String,
    ): ReplayDecodeError? {
        if (resourceId.isBlank()) {
            return ReplayDecodeError.InvalidFrame(frameIndex, "$context resourceId must not be blank")
        }
        if (resourceId !in resourcesById) {
            return ReplayDecodeError.InvalidFrame(
                frameIndex,
                "$context resourceId '$resourceId' does not exist",
            )
        }
        return null
    }

    private fun isImageResource(resource: ReplayResource): Boolean =
        resource.type.equals("image", ignoreCase = true) ||
            resource.mimeType.startsWith("image/", ignoreCase = true)

    private fun validateParentChildConsistency(
        frameIndex: Int,
        nodes: List<ReplayNode>,
        nodesById: Map<Long, ReplayNode>,
    ): ReplayDecodeError? {
        val claimedByParent = HashMap<Long, Long>(nodes.size)

        for (node in nodes) {
            val seenChildren = HashSet<Long>(node.children.size)
            for (childId in node.children) {
                if (!seenChildren.add(childId)) {
                    return ReplayDecodeError.InvalidFrame(
                        frameIndex,
                        "node ${node.id} children contains duplicate id $childId",
                    )
                }
                if (childId !in nodesById) {
                    return ReplayDecodeError.InvalidFrame(
                        frameIndex,
                        "node ${node.id} children reference missing id $childId",
                    )
                }
                val child = nodesById.getValue(childId)
                if (child.parentId != node.id) {
                    return ReplayDecodeError.InvalidFrame(
                        frameIndex,
                        "node $childId parentId does not match parent ${node.id} children list",
                    )
                }
                val previousParent = claimedByParent.put(childId, node.id)
                if (previousParent != null) {
                    return ReplayDecodeError.InvalidFrame(
                        frameIndex,
                        "node $childId is referenced by multiple parents " +
                            "($previousParent and ${node.id})",
                    )
                }
            }
        }

        for (node in nodes) {
            val parentId = node.parentId
            if (parentId == null) {
                val claimingParent = claimedByParent[node.id]
                if (claimingParent != null) {
                    return ReplayDecodeError.InvalidFrame(
                        frameIndex,
                        "root node ${node.id} appears in children of $claimingParent",
                    )
                }
            } else {
                if (parentId !in nodesById) {
                    return ReplayDecodeError.InvalidFrame(
                        frameIndex,
                        "node ${node.id} parentId $parentId does not exist",
                    )
                }
                val parent = nodesById.getValue(parentId)
                if (node.id !in parent.children) {
                    return ReplayDecodeError.InvalidFrame(
                        frameIndex,
                        "node ${node.id} parentId=$parentId but is not listed in parent children",
                    )
                }
            }
        }

        return null
    }

    private fun validateTreeTopology(
        frameIndex: Int,
        nodes: List<ReplayNode>,
        nodesById: Map<Long, ReplayNode>,
    ): ReplayDecodeError? {
        if (nodes.isEmpty()) return null

        val roots = nodes.filter { it.parentId == null }
        if (roots.isEmpty()) {
            return ReplayDecodeError.InvalidFrame(
                frameIndex,
                "Full Snapshot must contain at least one root node",
            )
        }

        val visiting = HashSet<Long>()
        val visited = HashSet<Long>()

        fun dfs(nodeId: Long): ReplayDecodeError? {
            if (nodeId in visiting) {
                return ReplayDecodeError.InvalidFrame(
                    frameIndex,
                    "node tree contains a cycle involving node $nodeId",
                )
            }
            if (nodeId in visited) return null

            visiting.add(nodeId)
            val node = nodesById.getValue(nodeId)
            for (childId in node.children) {
                dfs(childId)?.let { return it }
            }
            visiting.remove(nodeId)
            visited.add(nodeId)
            return null
        }

        for (root in roots) {
            dfs(root.id)?.let { return it }
        }

        if (visited.size != nodes.size) {
            return ReplayDecodeError.InvalidFrame(
                frameIndex,
                "not all nodes are reachable from roots " +
                    "(visited=${visited.size}, total=${nodes.size})",
            )
        }

        return null
    }

    private fun validateNodeBounds(
        frameIndex: Int,
        node: ReplayNode,
    ): ReplayDecodeError? {
        val coords = listOf(node.left, node.top, node.right, node.bottom)
        if (coords.any { !it.isFinite() }) {
            return ReplayDecodeError.InvalidFrame(
                frameIndex,
                "node ${node.id} bounds must be finite",
            )
        }
        if (node.right < node.left) {
            return ReplayDecodeError.InvalidFrame(
                frameIndex,
                "node ${node.id} bounds require right >= left",
            )
        }
        if (node.bottom < node.top) {
            return ReplayDecodeError.InvalidFrame(
                frameIndex,
                "node ${node.id} bounds require bottom >= top",
            )
        }
        return null
    }
}
