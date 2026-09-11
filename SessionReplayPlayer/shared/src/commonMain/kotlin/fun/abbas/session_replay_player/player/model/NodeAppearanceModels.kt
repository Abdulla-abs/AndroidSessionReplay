package `fun`.abbas.session_replay_player.player.model

import `fun`.abbas.session_replay_player.replay.model.ReplayNodeRef

/**
 * Inclusive span of timestamps where a [ReplayNodeRef] appears in reconstructed ReplayState.
 * Gaps between first and last are allowed if the node was removed and re-added.
 */
data class NodeAppearanceSpan(
    val firstMs: Long,
    val lastMs: Long,
)

/**
 * Load-time analysis of the timeline: frame-kind markers + per-node appearance spans.
 * Built in a single pass over [fun.abbas.session_replay_player.replay.timeline.FullSnapshotTimeline.frameTimestamps].
 */
data class TimelineAnalysis(
    val markers: List<TimelineFrameMarker>,
    val nodeAppearances: Map<ReplayNodeRef, NodeAppearanceSpan>,
)
