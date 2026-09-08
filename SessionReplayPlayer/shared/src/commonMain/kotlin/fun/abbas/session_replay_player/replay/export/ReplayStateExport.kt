package `fun`.abbas.session_replay_player.replay.export

import `fun`.abbas.session_replay_player.replay.decoder.JsonReplayDecoder
import `fun`.abbas.session_replay_player.replay.model.ReplayEvent
import `fun`.abbas.session_replay_player.replay.model.ReplayFrameKind
import `fun`.abbas.session_replay_player.replay.model.ReplayNode
import `fun`.abbas.session_replay_player.replay.model.ReplayState
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

/**
 * Stable, serializable snapshot of the reconstructed frame for clipboard / debug export.
 * Deliberately not the runtime [ReplayState] type.
 */
@Serializable
data class ReplayStateExport(
    val timestampMs: Long,
    val screenId: String? = null,
    val frameKind: String,
    val rootIds: List<Long>,
    val nodes: List<ReplayNode>,
    val screenshotResourceId: String? = null,
    val visibleEvents: List<ReplayEvent> = emptyList(),
)

fun ReplayState.toExport(frameKind: ReplayFrameKind): ReplayStateExport =
    ReplayStateExport(
        timestampMs = timestampMs,
        screenId = screenId,
        frameKind = frameKind.name,
        rootIds = rootIds,
        nodes = nodes.values.sortedBy { it.id },
        screenshotResourceId = screenshotResourceId,
        visibleEvents = visibleEvents,
    )

fun ReplayState.toPrettyJson(frameKind: ReplayFrameKind): String {
    val export = toExport(frameKind)
    return prettyJson.encodeToString(ReplayStateExport.serializer(), export)
}

private val prettyJson = kotlinx.serialization.json.Json(JsonReplayDecoder.defaultJson) {
    prettyPrint = true
}
