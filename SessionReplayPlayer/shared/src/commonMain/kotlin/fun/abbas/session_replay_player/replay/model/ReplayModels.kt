package `fun`.abbas.session_replay_player.replay.model

import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.descriptors.element
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonContentPolymorphicSerializer
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

@Serializable
data class ReplayDocument(
    val format: String,
    val version: Int,
    val header: ReplayHeader,
    val frames: List<ReplayFrame>,
    val events: List<ReplayEvent> = emptyList(),
    val resources: List<ReplayResource> = emptyList(),
)

@Serializable
data class ReplayHeader(
    val createdAtMs: Long,
    val screenWidthPx: Int,
    val screenHeightPx: Int,
    val density: Double,
    val orientation: String,
    val recorderVersion: String,
)

@Serializable
sealed interface ReplayFrame {
    val timestampMs: Long
}

@Serializable
@SerialName("full")
data class FullSnapshotFrame(
    override val timestampMs: Long,
    val screenId: String? = null,
    val nodes: List<ReplayNode> = emptyList(),
    val windowId: String? = null,
    /** Optional multi-window snapshots. Empty preserves Format v1 semantics. */
    val windows: List<ReplayWindowSnapshot> = emptyList(),
) : ReplayFrame

/**
 * Multi-window scene at one timeline point. Prefer this over per-window Full frames.
 */
@Serializable
@SerialName("scene")
data class SceneSnapshotFrame(
    override val timestampMs: Long,
    val windows: List<ReplayWindowSnapshot>,
) : ReplayFrame

@Serializable
data class ReplayWindowSnapshot(
    val id: String,
    val name: String = id,
    val windowType: String = "other",
    val zIndex: Int = 0,
    val visible: Boolean = true,
    val left: Double = 0.0,
    val top: Double = 0.0,
    val right: Double = 0.0,
    val bottom: Double = 0.0,
    val dimAmount: Double = 0.0,
    val nodes: List<ReplayNode> = emptyList(),
)

@Serializable
@SerialName("windowDiff")
data class WindowDiffFrame(
    override val timestampMs: Long,
    val windowId: String,
    val operations: List<DiffOperation> = emptyList(),
) : ReplayFrame

data class ReplaySceneState(
    val timestampMs: Long,
    val windows: List<ReplayWindowSnapshot>,
    val visibleEvents: List<ReplayEvent>,
)

@Serializable
@SerialName("diff")
data class DiffFrame(
    override val timestampMs: Long,
    val operations: List<DiffOperation> = emptyList(),
) : ReplayFrame

@Serializable
@SerialName("screenshot")
data class ScreenshotFrame(
    override val timestampMs: Long,
    val resourceId: String,
    val sourceWidthPx: Int,
    val sourceHeightPx: Int,
) : ReplayFrame

@Serializable(with = DiffOperationSerializer::class)
sealed interface DiffOperation

@Serializable
@SerialName("add")
data class AddNode(
    val node: ReplayNode,
) : DiffOperation

@Serializable
@SerialName("remove")
data class RemoveNode(
    val nodeId: Long,
) : DiffOperation

@Serializable
@SerialName("update")
data class UpdateNode(
    val nodeId: Long,
    val changes: NodeChanges,
) : DiffOperation

@Serializable
@SerialName("setChildren")
data class SetChildren(
    val nodeId: Long,
    val children: List<Long>,
) : DiffOperation

@Serializable
@SerialName("setRootIds")
data class SetRootIds(
    val rootIds: List<Long>,
) : DiffOperation

/** Unknown Diff op: decode succeeds so the segment can fail at apply time, not the whole file. */
@Serializable(with = UnknownDiffOperationSerializer::class)
data class UnknownDiffOperation(
    val rawType: String,
) : DiffOperation

object DiffOperationSerializer : JsonContentPolymorphicSerializer<DiffOperation>(DiffOperation::class) {
    override fun selectDeserializer(element: JsonElement): DeserializationStrategy<DiffOperation> {
        val type = element.jsonObject["type"]?.jsonPrimitive?.contentOrNull
        return when (type) {
            "add" -> AddNode.serializer()
            "remove" -> RemoveNode.serializer()
            "update" -> UpdateNode.serializer()
            "setChildren" -> SetChildren.serializer()
            "setRootIds" -> SetRootIds.serializer()
            else -> UnknownDiffOperationSerializer
        }
    }
}

object UnknownDiffOperationSerializer : KSerializer<UnknownDiffOperation> {
    override val descriptor = buildClassSerialDescriptor("UnknownDiffOperation") {
        element<String>("type")
    }

    override fun deserialize(decoder: Decoder): UnknownDiffOperation {
        val jsonDecoder = decoder as? JsonDecoder
            ?: error("UnknownDiffOperation only supports JSON")
        val type = jsonDecoder.decodeJsonElement().jsonObject["type"]
            ?.jsonPrimitive
            ?.contentOrNull
            ?: "unknown"
        return UnknownDiffOperation(type)
    }

    override fun serialize(encoder: Encoder, value: UnknownDiffOperation) {
        val jsonEncoder = encoder as? JsonEncoder
            ?: error("UnknownDiffOperation only supports JSON")
        jsonEncoder.encodeJsonElement(
            JsonObject(mapOf("type" to JsonPrimitive(value.rawType))),
        )
    }
}

/**
 * Partial node update. Null fields mean "unchanged".
 * Clearing [text] (or other nullable values) requires an explicit clear/unset field in a future format.
 */
@Serializable
data class NodeChanges(
    val parentId: Long? = null,
    val type: String? = null,
    val left: Double? = null,
    val top: Double? = null,
    val right: Double? = null,
    val bottom: Double? = null,
    val visibility: String? = null,
    val alpha: Double? = null,
    val text: String? = null,
    val children: List<Long>? = null,
    val resourceId: String? = null,
    val clearParentId: Boolean = false,
    val clearText: Boolean = false,
    val clearResourceId: Boolean = false,
)

@Serializable
data class ReplayNode(
    val id: Long,
    val parentId: Long? = null,
    val type: String,
    val left: Double,
    val top: Double,
    val right: Double,
    val bottom: Double,
    val visibility: String,
    val alpha: Double,
    val text: String? = null,
    val children: List<Long> = emptyList(),
    val resourceId: String? = null,
    /** Optional solid ARGB fill captured by the recorder; null means transparent / unknown. */
    val backgroundColorArgb: Long? = null,
)

@Serializable
data class ReplayResource(
    val id: String,
    val type: String,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val byteSize: Long,
    val sha256: String? = null,
    val data: String? = null,
)

@Serializable
data class ReplayEvent(
    val type: String,
    val timestampMs: Long,
    val payload: JsonElement? = null,
)

/**
 * Window-scoped node identity. [windowId] is null for legacy single-window replays
 * that only populate [ReplayState.nodes].
 */
data class ReplayNodeRef(
    val windowId: String?,
    val nodeId: Long,
)

data class ReplayHit(
    val ref: ReplayNodeRef,
    val node: ReplayNode,
)

data class ReplayState(
    val timestampMs: Long,
    val screenId: String?,
    val nodes: Map<Long, ReplayNode>,
    val rootIds: List<Long>,
    val visibleEvents: List<ReplayEvent>,
    val screenshotResourceId: String? = null,
    val windows: List<ReplayWindowSnapshot> = emptyList(),
    /**
     * When set, the canvas should map coordinates with this size instead of the
     * document header (legacy files whose header used displayMetrics while the
     * decor root was a different size).
     */
    val renderViewportWidth: Int? = null,
    val renderViewportHeight: Int? = null,
) {
    companion object {
        fun empty(positionMs: Long): ReplayState = ReplayState(
            timestampMs = positionMs,
            screenId = null,
            nodes = emptyMap(),
            rootIds = emptyList(),
            visibleEvents = emptyList(),
            screenshotResourceId = null,
            windows = emptyList(),
        )
    }
}

/** Flattened window-aware node walk for resources, analysis, and selection. */
fun ReplayState.allNodeRefs(): Sequence<Pair<ReplayNodeRef, ReplayNode>> = sequence {
    if (windows.isEmpty()) {
        nodes.forEach { (id, node) -> yield(ReplayNodeRef(null, id) to node) }
    } else {
        windows.forEach { window ->
            window.nodes.forEach { node ->
                yield(ReplayNodeRef(window.id, node.id) to node)
            }
        }
    }
}

fun ReplayState.findNode(ref: ReplayNodeRef): ReplayNode? {
    val windowId = ref.windowId
    return if (windowId == null) {
        nodes[ref.nodeId]
    } else {
        windows.firstOrNull { it.id == windowId }?.nodes?.firstOrNull { it.id == ref.nodeId }
    }
}

data class DiffRecoveryWarning(
    val frameIndex: Int,
    val operationIndex: Int,
    val reason: String,
    val recoveredToFullSnapshotTimestampMs: Long?,
)

data class ReplayResolveResult(
    val state: ReplayState,
    val recoveryWarning: DiffRecoveryWarning? = null,
    val activeFullSnapshotTimestampMs: Long? = null,
    /**
     * Changes whenever the node tree for this position may change
     * (Full Snapshot boundary, applied Diff, or recovery jump).
     */
    val structureRevisionMs: Long? = null,
    /**
     * Display kind for the player status chip.
     * Priority: Recovery → Screenshot-only → Diff → Full → None.
     */
    val frameKind: ReplayFrameKind = ReplayFrameKind.None,
    /**
     * Non-blocking note when a historical zero-sized Full Snapshot was skipped
     * in favor of the previous renderable Full (e.g. "Skipped invalid zero-sized snapshot @ 00:40.204").
     * [ReplayState.screenId] still adopts the skipped frame's screenId when present.
     */
    val skippedInvalidSnapshotMessage: String? = null,
)

/**
 * Kind shown in the player status chip for the resolved position.
 *
 * Frame stepping may land on Full, Diff, or Screenshot timestamps. Screenshot is
 * reported only when a Screenshot frame exists at the exact position and no
 * Full/Diff frame shares that timestamp (structure label otherwise wins).
 */
enum class ReplayFrameKind {
    /** Before the first Full Snapshot, or empty timeline. */
    None,
    Full,
    Diff,
    /** Diff apply failed; UI holds last valid tree and shows [DiffRecoveryWarning]. */
    Recovery,
    /** Exact position is a Screenshot frame with no co-timed Full/Diff. */
    Screenshot,
}

/**
 * Classifies the status-chip kind for a resolve position.
 *
 * Priority:
 * 1. [recoveryWarning] present → [ReplayFrameKind.Recovery]
 * 2. Screenshot-only at exact position → [ReplayFrameKind.Screenshot]
 * 3. Applied Diff (revision ≠ full) → [ReplayFrameKind.Diff]
 * 4. Active Full → [ReplayFrameKind.Full]
 * 5. Else → [ReplayFrameKind.None]
 */
fun classifyReplayFrameKind(
    recoveryWarning: DiffRecoveryWarning?,
    activeFullSnapshotTimestampMs: Long?,
    structureRevisionMs: Long?,
    screenshotOnlyAtPosition: Boolean,
): ReplayFrameKind {
    if (recoveryWarning != null) return ReplayFrameKind.Recovery
    if (screenshotOnlyAtPosition) return ReplayFrameKind.Screenshot
    val fullTs = activeFullSnapshotTimestampMs ?: return ReplayFrameKind.None
    val revision = structureRevisionMs ?: return ReplayFrameKind.None
    return if (revision == fullTs) ReplayFrameKind.Full else ReplayFrameKind.Diff
}
