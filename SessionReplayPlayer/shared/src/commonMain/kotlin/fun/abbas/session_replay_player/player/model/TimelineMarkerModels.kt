package `fun`.abbas.session_replay_player.player.model

import `fun`.abbas.session_replay_player.replay.model.ReplayFrameKind
import `fun`.abbas.session_replay_player.replay.timeline.FullSnapshotTimeline

/**
 * Frame-kind tick on the player timeline (distinct from interaction event dots).
 */
enum class TimelineMarkerKind {
    Full,
    Diff,
    Recovery,
    Screenshot,
}

data class TimelineFrameMarker(
    val timestampMs: Long,
    val kind: TimelineMarkerKind,
)

/**
 * One pass over frame timestamps: status-chip markers + node first/last appearance.
 */
fun FullSnapshotTimeline.buildTimelineAnalysis(): TimelineAnalysis {
    if (frameTimestamps.isEmpty()) {
        return TimelineAnalysis(markers = emptyList(), nodeAppearances = emptyMap())
    }
    val markers = ArrayList<TimelineFrameMarker>(frameTimestamps.size)
    val appearances = HashMap<Long, NodeAppearanceSpan>()
    for (timestampMs in frameTimestamps) {
        val resolved = resolveAt(timestampMs).getOrNull() ?: continue
        resolved.frameKind.toTimelineMarkerKind()?.let { kind ->
            markers += TimelineFrameMarker(timestampMs = timestampMs, kind = kind)
        }
        for (nodeId in resolved.state.nodes.keys) {
            val existing = appearances[nodeId]
            if (existing == null) {
                appearances[nodeId] = NodeAppearanceSpan(firstMs = timestampMs, lastMs = timestampMs)
            } else if (timestampMs > existing.lastMs) {
                appearances[nodeId] = existing.copy(lastMs = timestampMs)
            }
        }
    }
    return TimelineAnalysis(markers = markers, nodeAppearances = appearances)
}

fun FullSnapshotTimeline.buildTimelineFrameMarkers(): List<TimelineFrameMarker> =
    buildTimelineAnalysis().markers

fun FullSnapshotTimeline.buildNodeAppearanceIndex(): Map<Long, NodeAppearanceSpan> =
    buildTimelineAnalysis().nodeAppearances

fun ReplayFrameKind.toTimelineMarkerKind(): TimelineMarkerKind? =
    when (this) {
        ReplayFrameKind.Full -> TimelineMarkerKind.Full
        ReplayFrameKind.Diff -> TimelineMarkerKind.Diff
        ReplayFrameKind.Recovery -> TimelineMarkerKind.Recovery
        ReplayFrameKind.Screenshot -> TimelineMarkerKind.Screenshot
        ReplayFrameKind.None -> null
    }
