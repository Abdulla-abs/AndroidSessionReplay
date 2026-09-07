package `fun`.abbas.session_replay_player.replay.timeline

import `fun`.abbas.session_replay_player.replay.model.ReplayResolveResult
import `fun`.abbas.session_replay_player.replay.model.ReplayState

/**
 * Unified state recovery for Visual Replay. UI depends on this interface,
 * not on concrete frame types (Full / Diff / Screenshot).
 */
interface ReplayStateResolver {
    fun stateAt(positionMs: Long): Result<ReplayState>

    fun resolveAt(positionMs: Long): Result<ReplayResolveResult>
}
