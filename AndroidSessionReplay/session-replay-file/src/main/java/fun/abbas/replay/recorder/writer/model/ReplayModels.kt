package `fun`.abbas.replay.recorder.writer.model

import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.descriptors.element
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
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
    val nodes: List<ReplayNode>,
    val windowId: String? = null,
) : ReplayFrame

/**
 * Multi-window scene at a single timeline point (Format v2 additive frame).
 * Prefer this over emitting one [FullSnapshotFrame] per window.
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
@SerialName("diff")
data class DiffSnapshotFrame(
    override val timestampMs: Long,
    val operations: List<DiffOperation> = emptyList(),
) : ReplayFrame

@Serializable
@SerialName("windowDiff")
data class WindowDiffFrame(
    override val timestampMs: Long,
    val windowId: String,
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

/** Unknown Diff op: decode succeeds; protobuf mapping rejects encode. */
@Serializable(with = UnknownDiffOperationSerializer::class)
data class UnknownDiffOperation(
    val rawType: String,
) : DiffOperation

object DiffOperationSerializer : KSerializer<DiffOperation> {
    override val descriptor = buildClassSerialDescriptor("DiffOperation")

    override fun deserialize(decoder: Decoder): DiffOperation {
        val jsonDecoder = decoder as? JsonDecoder
            ?: error("DiffOperation only supports JSON")
        val element = jsonDecoder.decodeJsonElement()
        val type = element.jsonObject["type"]?.jsonPrimitive?.contentOrNull
        val deserializer: DeserializationStrategy<DiffOperation> = when (type) {
            "add" -> AddNode.serializer()
            "remove" -> RemoveNode.serializer()
            "update" -> UpdateNode.serializer()
            "setChildren" -> SetChildren.serializer()
            "setRootIds" -> SetRootIds.serializer()
            else -> UnknownDiffOperationSerializer
        }
        return jsonDecoder.json.decodeFromJsonElement(deserializer, element)
    }

    override fun serialize(encoder: Encoder, value: DiffOperation) {
        val jsonEncoder = encoder as? JsonEncoder
            ?: error("DiffOperation only supports JSON")
        val element = when (value) {
            is AddNode -> jsonEncoder.json.encodeToJsonElement(AddNode.serializer(), value)
            is RemoveNode -> jsonEncoder.json.encodeToJsonElement(RemoveNode.serializer(), value)
            is UpdateNode -> jsonEncoder.json.encodeToJsonElement(UpdateNode.serializer(), value)
            is SetChildren -> jsonEncoder.json.encodeToJsonElement(SetChildren.serializer(), value)
            is SetRootIds -> jsonEncoder.json.encodeToJsonElement(SetRootIds.serializer(), value)
            is UnknownDiffOperation -> jsonEncoder.json.encodeToJsonElement(
                UnknownDiffOperationSerializer,
                value,
            )
        }
        // Concrete serializers omit the class discriminator; Format v1 requires "type".
        val typed = when (value) {
            is UnknownDiffOperation -> element
            else -> {
                val type = when (value) {
                    is AddNode -> "add"
                    is RemoveNode -> "remove"
                    is UpdateNode -> "update"
                    is SetChildren -> "setChildren"
                    is SetRootIds -> "setRootIds"
                    is UnknownDiffOperation -> value.rawType
                }
                JsonObject(element.jsonObject + ("type" to JsonPrimitive(type)))
            }
        }
        jsonEncoder.encodeJsonElement(typed)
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
 * Clearing nullable values requires explicit clear* flags.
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
