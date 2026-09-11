package `fun`.abbas.replay.recorder.writer

import `fun`.abbas.replay.recorder.writer.model.AddNode
import `fun`.abbas.replay.recorder.writer.model.DiffSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.FullSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayDocument
import `fun`.abbas.replay.recorder.writer.model.ReplayHeader
import `fun`.abbas.replay.recorder.writer.model.ReplayNode
import `fun`.abbas.replay.recorder.writer.model.ReplayResource
import `fun`.abbas.replay.recorder.writer.model.SceneSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.ScreenshotFrame
import `fun`.abbas.replay.recorder.writer.model.UpdateNode
import `fun`.abbas.replay.recorder.writer.model.WindowDiffFrame
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * Validates a document against replay format rules before finalizing a `.replay` file.
 *
 * Modern writers emit [VERSION] (Format v2). [VERSION_V1] remains accepted for
 * validation of legacy-shaped documents that must not contain scene/windowDiff.
 */
object ReplayWriterValidator {
    const val FORMAT = "android-session-replay"
    const val VERSION_V1 = 1
    const val VERSION_V2 = 2
    /** Current modern Recorder output version. */
    const val VERSION = VERSION_V2
    const val MAX_SINGLE_RESOURCE_BYTES = 32L * 1024L * 1024L
    const val MAX_TOTAL_RESOURCE_BYTES = 128L * 1024L * 1024L

    fun documentVersionFor(frames: List<`fun`.abbas.replay.recorder.writer.model.ReplayFrame>): Int =
        if (frames.any { it is SceneSnapshotFrame || it is WindowDiffFrame }) {
            VERSION_V2
        } else {
            VERSION_V1
        }

    fun validate(document: ReplayDocument, maxFileBytes: Long = Long.MAX_VALUE): String? {
        if (document.format != FORMAT) {
            return "format must be $FORMAT"
        }
        if (document.version != VERSION_V1 && document.version != VERSION_V2) {
            return "version must be $VERSION_V1 or $VERSION_V2"
        }
        val isV2 = document.version == VERSION_V2
        validateHeader(document.header)?.let { return it }
        validateResources(document.resources)?.let { return it }

        if (!isV2) {
            document.frames.forEachIndexed { index, frame ->
                when (frame) {
                    is SceneSnapshotFrame ->
                        return "frame[$index] scene requires version $VERSION_V2"
                    is WindowDiffFrame ->
                        return "frame[$index] windowDiff requires version $VERSION_V2"
                    else -> Unit
                }
            }
        }

        val hasRecoverySnapshot = document.frames.any {
            it is FullSnapshotFrame || (isV2 && it is SceneSnapshotFrame)
        }
        if (!hasRecoverySnapshot) {
            return if (isV2) {
                "document must contain at least one Full Snapshot or Scene Snapshot frame"
            } else {
                "document must contain at least one Full Snapshot frame"
            }
        }

        val resourcesById = document.resources.associateBy { it.id }
        val knownWindowIds = LinkedHashSet<String>()
        var hasRecoveryPoint = false

        var previousFrame = -1L
        document.frames.forEachIndexed { index, frame ->
            if (frame.timestampMs < 0) {
                return "frame[$index] timestampMs must be non-negative"
            }
            if (frame.timestampMs < previousFrame) {
                return "frame[$index] timestampMs must be non-decreasing"
            }
            previousFrame = frame.timestampMs
            when (frame) {
                is FullSnapshotFrame -> {
                    validateFullSnapshot(index, frame, resourcesById)?.let { return it }
                    hasRecoveryPoint = true
                    rememberFullWindows(frame, knownWindowIds)
                }
                is SceneSnapshotFrame -> {
                    if (!isV2) {
                        return "frame[$index] scene requires version $VERSION_V2"
                    }
                    validateSceneSnapshot(index, frame, resourcesById)?.let { return it }
                    hasRecoveryPoint = true
                    knownWindowIds.clear()
                    knownWindowIds.addAll(frame.windows.map { it.id })
                }
                is WindowDiffFrame -> {
                    if (!isV2) {
                        return "frame[$index] windowDiff requires version $VERSION_V2"
                    }
                    validateWindowDiff(
                        index,
                        frame,
                        resourcesById,
                        knownWindowIds,
                        hasRecoveryPoint,
                    )?.let { return it }
                }
                is DiffSnapshotFrame, is ScreenshotFrame -> {
                    // Deep Diff/Screenshot validation remains Player-side for now;
                    // protobuf mapping round-trips the fields as-is.
                }
            }
        }

        var previousEvent = -1L
        document.events.forEachIndexed { index, event ->
            if (event.timestampMs < 0) {
                return "event[$index] timestampMs must be non-negative"
            }
            if (event.timestampMs < previousEvent) {
                return "event[$index] timestampMs must be non-decreasing"
            }
            previousEvent = event.timestampMs
        }

        if (maxFileBytes < Long.MAX_VALUE) {
            // Soft pre-check: approximate via node/event counts; exact size checked by writer.
        }

        return null
    }

    private fun validateHeader(header: ReplayHeader): String? {
        if (header.createdAtMs < 0) return "createdAtMs must be non-negative"
        if (header.screenWidthPx <= 0) return "screenWidthPx must be > 0"
        if (header.screenHeightPx <= 0) return "screenHeightPx must be > 0"
        if (!header.density.isFinite() || header.density <= 0.0) return "density must be a finite value > 0"
        if (header.orientation.isBlank()) return "orientation must not be blank"
        if (header.recorderVersion.isBlank()) return "recorderVersion must not be blank"
        return null
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun validateResources(resources: List<ReplayResource>): String? {
        val seen = HashSet<String>(resources.size)
        var total = 0L
        for (resource in resources) {
            if (resource.id.isBlank()) return "resource id must not be blank"
            if (!seen.add(resource.id)) return "duplicate resource id ${resource.id}"
            if (resource.type.isBlank()) return "resource ${resource.id} type must not be blank"
            if (resource.mimeType.isBlank()) return "resource ${resource.id} mimeType must not be blank"
            if (resource.width <= 0 || resource.height <= 0) {
                return "resource ${resource.id} width/height must be > 0"
            }
            if (resource.byteSize < 0) return "resource ${resource.id} byteSize must be non-negative"
            if (resource.byteSize > MAX_SINGLE_RESOURCE_BYTES) {
                return "resource ${resource.id} exceeds max single resource size"
            }
            if (resource.byteSize > MAX_TOTAL_RESOURCE_BYTES - total) {
                return "resource total size exceeds limit"
            }
            total += resource.byteSize
            val data = resource.data
            if (data == null) {
                if (resource.byteSize > 0) {
                    return "resource ${resource.id} data is missing but byteSize > 0"
                }
                validateResourceSha256(resource.id, resource.sha256, ByteArray(0))?.let { return it }
            } else {
                val decoded = try {
                    Base64.decode(data)
                } catch (_: Exception) {
                    return "resource ${resource.id} data is not valid Base64"
                }
                if (decoded.size.toLong() != resource.byteSize) {
                    return "resource ${resource.id} byteSize does not match Base64 length"
                }
                validateResourceSha256(resource.id, resource.sha256, decoded)?.let { return it }
            }
        }
        return null
    }

    private fun validateResourceSha256(
        resourceId: String,
        expectedSha: String?,
        bytes: ByteArray,
    ): String? {
        if (expectedSha == null) return null
        if (!ReplaySha256.isValidHex(expectedSha)) {
            return "resource $resourceId sha256 must be 64 hex characters"
        }
        val actual = ReplaySha256.hex(bytes)
        if (!ReplaySha256.matches(expectedSha, actual)) {
            return "resource $resourceId sha256 mismatch"
        }
        return null
    }

    private fun validateFullSnapshot(
        frameIndex: Int,
        frame: FullSnapshotFrame,
        resourcesById: Map<String, ReplayResource>,
    ): String? {
        val nodesById = HashMap<Long, ReplayNode>(frame.nodes.size)
        for (node in frame.nodes) {
            if (node.id in nodesById) {
                return "frame[$frameIndex] duplicate node id ${node.id}"
            }
            validateNode(frameIndex, node, resourcesById)?.let { return it }
            nodesById[node.id] = node
        }
        validateParentChild(frameIndex, frame.nodes, nodesById)?.let { return it }
        validateTopology(frameIndex, frame.nodes, nodesById)?.let { return it }
        return null
    }

    private fun rememberFullWindows(
        frame: FullSnapshotFrame,
        knownWindowIds: MutableSet<String>,
    ) {
        val windowId = frame.windowId
        if (!windowId.isNullOrBlank()) {
            knownWindowIds.add(windowId)
        }
    }

    private fun validateWindowDiff(
        frameIndex: Int,
        frame: WindowDiffFrame,
        resourcesById: Map<String, ReplayResource>,
        knownWindowIds: Set<String>,
        hasRecoveryPoint: Boolean,
    ): String? {
        if (frame.windowId.isBlank()) {
            return "frame[$frameIndex] windowDiff windowId must not be blank"
        }
        if (!hasRecoveryPoint) {
            return "frame[$frameIndex] windowDiff requires a prior Full or Scene Snapshot recovery point"
        }
        if (frame.windowId !in knownWindowIds) {
            return "frame[$frameIndex] windowDiff target window '${frame.windowId}' does not exist"
        }
        frame.operations.forEachIndexed { operationIndex, operation ->
            when (operation) {
                is AddNode -> {
                    val resourceId = operation.node.resourceId
                    if (resourceId != null) {
                        if (resourceId.isBlank()) {
                            return "frame[$frameIndex] windowDiff op[$operationIndex] AddNode resourceId must not be blank"
                        }
                        if (resourceId !in resourcesById) {
                            return "frame[$frameIndex] windowDiff op[$operationIndex] AddNode resourceId '$resourceId' missing"
                        }
                    }
                }
                is UpdateNode -> {
                    val resourceId = operation.changes.resourceId
                    if (resourceId != null) {
                        if (resourceId.isBlank()) {
                            return "frame[$frameIndex] windowDiff op[$operationIndex] UpdateNode resourceId must not be blank"
                        }
                        if (resourceId !in resourcesById) {
                            return "frame[$frameIndex] windowDiff op[$operationIndex] UpdateNode resourceId '$resourceId' missing"
                        }
                    }
                }
                else -> Unit
            }
        }
        return null
    }

    private fun validateSceneSnapshot(
        frameIndex: Int,
        frame: SceneSnapshotFrame,
        resourcesById: Map<String, ReplayResource>,
    ): String? {
        val seenIds = HashSet<String>()
        for ((windowIndex, window) in frame.windows.withIndex()) {
            if (window.id.isBlank()) {
                return "frame[$frameIndex] windows[$windowIndex] id must not be blank"
            }
            if (!seenIds.add(window.id)) {
                return "frame[$frameIndex] duplicate window id ${window.id}"
            }
            val nodesById = HashMap<Long, ReplayNode>(window.nodes.size)
            for (node in window.nodes) {
                if (node.id in nodesById) {
                    return "frame[$frameIndex] window ${window.id} duplicate node id ${node.id}"
                }
                validateNode(frameIndex, node, resourcesById)?.let { return it }
                nodesById[node.id] = node
            }
            validateParentChild(frameIndex, window.nodes, nodesById)?.let { return it }
            validateTopology(frameIndex, window.nodes, nodesById)?.let { return it }
        }
        return null
    }

    private fun validateNode(
        frameIndex: Int,
        node: ReplayNode,
        resourcesById: Map<String, ReplayResource>,
    ): String? {
        if (node.type.isBlank()) return "frame[$frameIndex] node ${node.id} type must not be blank"
        if (node.visibility.isBlank()) {
            return "frame[$frameIndex] node ${node.id} visibility must not be blank"
        }
        if (!node.alpha.isFinite() || node.alpha < 0.0 || node.alpha > 1.0) {
            return "frame[$frameIndex] node ${node.id} alpha must be in [0.0, 1.0]"
        }
        val coords = listOf(node.left, node.top, node.right, node.bottom)
        if (coords.any { !it.isFinite() }) {
            return "frame[$frameIndex] node ${node.id} bounds must be finite"
        }
        if (node.right < node.left) {
            return "frame[$frameIndex] node ${node.id} requires right >= left"
        }
        if (node.bottom < node.top) {
            return "frame[$frameIndex] node ${node.id} requires bottom >= top"
        }
        val resourceId = node.resourceId
        if (resourceId != null) {
            if (resourceId.isBlank()) {
                return "frame[$frameIndex] node ${node.id} resourceId must not be blank"
            }
            if (resourceId !in resourcesById) {
                return "frame[$frameIndex] node ${node.id} resourceId '$resourceId' missing"
            }
        }
        return null
    }

    private fun validateParentChild(
        frameIndex: Int,
        nodes: List<ReplayNode>,
        nodesById: Map<Long, ReplayNode>,
    ): String? {
        val claimedByParent = HashMap<Long, Long>(nodes.size)
        for (node in nodes) {
            val seenChildren = HashSet<Long>(node.children.size)
            for (childId in node.children) {
                if (!seenChildren.add(childId)) {
                    return "frame[$frameIndex] node ${node.id} has duplicate child $childId"
                }
                val child = nodesById[childId]
                    ?: return "frame[$frameIndex] node ${node.id} children reference missing $childId"
                if (child.parentId != node.id) {
                    return "frame[$frameIndex] node $childId parentId mismatch with parent ${node.id}"
                }
                val previous = claimedByParent.put(childId, node.id)
                if (previous != null) {
                    return "frame[$frameIndex] node $childId claimed by multiple parents"
                }
            }
        }
        for (node in nodes) {
            val parentId = node.parentId
            if (parentId == null) {
                if (node.id in claimedByParent) {
                    return "frame[$frameIndex] root ${node.id} appears in another children list"
                }
            } else {
                val parent = nodesById[parentId]
                    ?: return "frame[$frameIndex] node ${node.id} parentId $parentId missing"
                if (node.id !in parent.children) {
                    return "frame[$frameIndex] node ${node.id} not listed in parent children"
                }
            }
        }
        return null
    }

    private fun validateTopology(
        frameIndex: Int,
        nodes: List<ReplayNode>,
        nodesById: Map<Long, ReplayNode>,
    ): String? {
        if (nodes.isEmpty()) return null
        val roots = nodes.filter { it.parentId == null }
        if (roots.isEmpty()) {
            return "frame[$frameIndex] Full Snapshot must contain at least one root"
        }
        val visiting = HashSet<Long>()
        val visited = HashSet<Long>()

        fun dfs(nodeId: Long): String? {
            if (nodeId in visiting) {
                return "frame[$frameIndex] cycle involving node $nodeId"
            }
            if (nodeId in visited) return null
            visiting.add(nodeId)
            for (childId in nodesById.getValue(nodeId).children) {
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
            return "frame[$frameIndex] not all nodes reachable from roots"
        }
        return null
    }
}
