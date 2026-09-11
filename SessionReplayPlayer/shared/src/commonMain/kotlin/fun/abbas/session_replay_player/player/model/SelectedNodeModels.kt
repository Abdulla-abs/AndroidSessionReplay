package `fun`.abbas.session_replay_player.player.model

import `fun`.abbas.session_replay_player.replay.model.ReplayFrameKind
import `fun`.abbas.session_replay_player.replay.model.ReplayNode

/** Axis-aligned bounds in source (device) coordinates. */
data class NodeBounds(
    val left: Double,
    val top: Double,
    val right: Double,
    val bottom: Double,
)

/**
 * Inspector row model derived from the current [ReplayNode] + resolve frame kind.
 * Not stored in ViewModel — rebuild from [PlayerUiState.selectedNode] whenever needed.
 */
data class SelectedNodeInfo(
    val id: Long,
    val type: String,
    val text: String?,
    val bounds: NodeBounds,
    val visibility: String,
    val alpha: Double,
    val parentId: Long?,
    val childCount: Int,
    val frameKind: ReplayFrameKind,
    val firstAppearanceMs: Long? = null,
    val lastAppearanceMs: Long? = null,
    val windowId: String? = null,
)

fun ReplayNode.toSelectedNodeInfo(
    frameKind: ReplayFrameKind,
    appearance: NodeAppearanceSpan? = null,
    windowId: String? = null,
): SelectedNodeInfo =
    SelectedNodeInfo(
        id = id,
        type = type,
        text = text,
        bounds = NodeBounds(left = left, top = top, right = right, bottom = bottom),
        visibility = visibility,
        alpha = alpha,
        parentId = parentId,
        childCount = children.size,
        frameKind = frameKind,
        firstAppearanceMs = appearance?.firstMs,
        lastAppearanceMs = appearance?.lastMs,
        windowId = windowId,
    )
