package `fun`.abbas.replay.recorder.writer.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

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
    val nodes: List<ReplayNode>,
) : ReplayFrame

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
    /** Optional solid ARGB fill; null for gradients / drawables / unknown. */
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
