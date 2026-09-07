package `fun`.abbas.session_replay_player.player.model

import `fun`.abbas.session_replay_player.replay.model.DiffRecoveryWarning
import `fun`.abbas.session_replay_player.replay.model.ReplayNode
import `fun`.abbas.session_replay_player.replay.model.ReplayState
import `fun`.abbas.session_replay_player.replay.resource.ResourceLoadState

sealed interface PlayerLoadState {
    data object Empty : PlayerLoadState
    data object Loading : PlayerLoadState
    data class Ready(
        val durationMs: Long,
        val sourceName: String,
        val screenWidthPx: Int,
        val screenHeightPx: Int,
    ) : PlayerLoadState

    data class Failed(val message: String) : PlayerLoadState
}

data class PlayerUiState(
    val loadState: PlayerLoadState = PlayerLoadState.Empty,
    val positionMs: Long = 0,
    val isPlaying: Boolean = false,
    val isCompleted: Boolean = false,
    val speed: Float = 1f,
    val currentState: ReplayState? = null,
    val showBounds: Boolean = false,
    val showEvents: Boolean = true,
    val showScreenshotBase: Boolean = true,
    val showStructuredOverlay: Boolean = true,
    val selectedNodeId: Long? = null,
    val unreachableNodeIds: List<Long> = emptyList(),
    val resourceStates: Map<String, ResourceLoadState> = emptyMap(),
    val recoveryWarning: DiffRecoveryWarning? = null,
) {
    val selectedNode: ReplayNode?
        get() {
            val id = selectedNodeId ?: return null
            return currentState?.nodes?.get(id)
        }

    val durationMs: Long
        get() = (loadState as? PlayerLoadState.Ready)?.durationMs ?: 0L

    val isReady: Boolean
        get() = loadState is PlayerLoadState.Ready
}

sealed interface PlayerAction {
    data object OpenFile : PlayerAction
    data class FileSelected(val sourceName: String, val content: String) : PlayerAction
    data class LoadFailed(val message: String) : PlayerAction
    data object Play : PlayerAction
    data object Pause : PlayerAction
    data object Stop : PlayerAction
    data class SeekTo(val positionMs: Long) : PlayerAction
    data object SeekStarted : PlayerAction
    data object SeekEnded : PlayerAction
    data class SetSpeed(val speed: Float) : PlayerAction
    data object ToggleBounds : PlayerAction
    data object ToggleEvents : PlayerAction
    data object ToggleScreenshotBase : PlayerAction
    data object ToggleStructuredOverlay : PlayerAction
    data object DismissRecoveryWarning : PlayerAction
    data class SelectNode(val nodeId: Long?) : PlayerAction
    data class SelectAtSource(val x: Double, val y: Double) : PlayerAction
}

sealed interface PlayerEvent {
    data object RequestOpenFile : PlayerEvent
}
