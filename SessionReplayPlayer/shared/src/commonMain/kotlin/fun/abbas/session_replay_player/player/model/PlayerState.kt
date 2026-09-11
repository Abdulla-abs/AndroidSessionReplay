package `fun`.abbas.session_replay_player.player.model

import `fun`.abbas.session_replay_player.replay.model.DiffRecoveryWarning
import `fun`.abbas.session_replay_player.replay.model.ReplayDocument
import `fun`.abbas.session_replay_player.replay.model.ReplayEvent
import `fun`.abbas.session_replay_player.replay.model.ReplayFrameKind
import `fun`.abbas.session_replay_player.replay.model.ReplayNode
import `fun`.abbas.session_replay_player.replay.model.ReplayNodeRef
import `fun`.abbas.session_replay_player.replay.model.ReplayState
import `fun`.abbas.session_replay_player.replay.model.findNode
import `fun`.abbas.session_replay_player.replay.resource.ResourceLoadState
sealed interface PlayerLoadState {
    data object Empty : PlayerLoadState
    data object Loading : PlayerLoadState
    data class Ready(
        val durationMs: Long,
        val sourceName: String,
        val screenWidthPx: Int,
        val screenHeightPx: Int,
        val protection: ReplayFileProtection = ReplayFileProtection.Unencrypted,
    ) : PlayerLoadState

    data class Failed(val message: String) : PlayerLoadState
}

enum class ReplayFileProtection {
    Unencrypted,
    EncryptedAuthenticated,
}

data class PlayerUiState(
    val loadState: PlayerLoadState = PlayerLoadState.Empty,
    val positionMs: Long = 0,
    val isPlaying: Boolean = false,
    val isCompleted: Boolean = false,
    val speed: Float = 1f,
    val currentState: ReplayState? = null,
    val frameKind: ReplayFrameKind = ReplayFrameKind.None,
    val activeFullSnapshotTimestampMs: Long? = null,
    val structureRevisionMs: Long? = null,
    val canGoPreviousFrame: Boolean = false,
    val canGoNextFrame: Boolean = false,
    /** Full session events from the loaded document (not position-filtered). */
    val events: List<ReplayEvent> = emptyList(),
    /** Frame-kind ticks for the timeline legend (Full / Diff / Recovery / Screenshot). */
    val timelineMarkers: List<TimelineFrameMarker> = emptyList(),
    /** Per-node first/last appearance across reconstructed frame timestamps. */
    val nodeAppearances: Map<ReplayNodeRef, NodeAppearanceSpan> = emptyMap(),
    /** Index into [events] last jumped to from the event list, if any. */
    val selectedEventIndex: Int? = null,
    val showBounds: Boolean = false,
    val showEvents: Boolean = true,
    val showScreenshotBase: Boolean = true,
    val showStructuredOverlay: Boolean = true,
    /** Whether captured solid node backgrounds should be drawn instead of the white replay base. */
    val useAppBackgroundColor: Boolean = false,
    val selectedNode: ReplayNodeRef? = null,
    val unreachableNodeRefs: List<ReplayNodeRef> = emptyList(),
    val resourceStates: Map<String, ResourceLoadState> = emptyMap(),
    val recoveryWarning: DiffRecoveryWarning? = null,
    /** Non-blocking note when a historical invalid Full Snapshot was skipped. */
    val skippedInvalidSnapshotMessage: String? = null,
) {
    val selectedReplayNode: ReplayNode?
        get() {
            val ref = selectedNode ?: return null
            return currentState?.findNode(ref)
        }

    /** Inspector snapshot derived from [selectedReplayNode] and current frame kind. */
    val selectedNodeInfo: SelectedNodeInfo?
        get() {
            val ref = selectedNode ?: return null
            val node = selectedReplayNode ?: return null
            return node.toSelectedNodeInfo(
                frameKind = frameKind,
                appearance = nodeAppearances[ref],
                windowId = ref.windowId,
            )
        }

    val durationMs: Long
        get() = (loadState as? PlayerLoadState.Ready)?.durationMs ?: 0L

    val isReady: Boolean
        get() = loadState is PlayerLoadState.Ready

    val eventListItems: List<EventListItem>
        get() = buildEventListItems(
            events = events,
            positionMs = positionMs,
            selectedEventIndex = selectedEventIndex,
        )
}

sealed interface PlayerAction {
    data object OpenFile : PlayerAction
    data class FileSelected(
        val sourceName: String,
        val content: String,
        val protection: ReplayFileProtection = ReplayFileProtection.Unencrypted,
    ) : PlayerAction
    /** Pre-decoded Format v1 document (e.g. from ASRP / `.replay.pb`). */
    data class DocumentSelected(
        val sourceName: String,
        val document: ReplayDocument,
        val protection: ReplayFileProtection = ReplayFileProtection.Unencrypted,
    ) : PlayerAction
    data class LoadFailed(val message: String) : PlayerAction
    data object Play : PlayerAction
    data object Pause : PlayerAction
    data object Stop : PlayerAction
    data object PreviousFrame : PlayerAction
    data object NextFrame : PlayerAction
    data class SeekTo(val positionMs: Long) : PlayerAction
    data object SeekStarted : PlayerAction
    data object SeekEnded : PlayerAction
    /** Pause and seek to [events][[eventIndex]].timestampMs. */
    data class JumpToEvent(val eventIndex: Int) : PlayerAction
    data class SetSpeed(val speed: Float) : PlayerAction
    data object ToggleBounds : PlayerAction
    data object ToggleEvents : PlayerAction
    data object ToggleScreenshotBase : PlayerAction
    data object ToggleStructuredOverlay : PlayerAction
    data object ToggleAppBackgroundColor : PlayerAction
    data object DismissRecoveryWarning : PlayerAction
    data class SelectNode(val node: ReplayNodeRef?) : PlayerAction
    data class SelectAtSource(val x: Double, val y: Double) : PlayerAction
    /** Request clipboard export of the current reconstructed frame as pretty JSON. */
    data object CopyCurrentFrameJson : PlayerAction
}

sealed interface PlayerEvent {
    data object RequestOpenFile : PlayerEvent
    data class FrameJsonReady(val json: String) : PlayerEvent
    data class FrameJsonUnavailable(val reason: String) : PlayerEvent
}
