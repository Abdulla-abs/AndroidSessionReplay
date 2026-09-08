package `fun`.abbas.session_replay_player.player.model

import `fun`.abbas.session_replay_player.player.EventWindow
import `fun`.abbas.session_replay_player.replay.model.ReplayEvent

/**
 * Row model for the analysis-panel event list.
 * Built from the session event list + current playback position; not stored separately.
 */
data class EventListItem(
    val index: Int,
    val type: String,
    val timestampMs: Long,
    val isNearPosition: Boolean,
    val isSelected: Boolean,
)

fun buildEventListItems(
    events: List<ReplayEvent>,
    positionMs: Long,
    selectedEventIndex: Int?,
    lookbackMs: Long = PlayerSettings.EVENT_LOOKBACK_MS,
): List<EventListItem> =
    events.mapIndexed { index, event ->
        EventListItem(
            index = index,
            type = event.type,
            timestampMs = event.timestampMs,
            isNearPosition = EventWindow.isNearPosition(
                timestampMs = event.timestampMs,
                positionMs = positionMs,
                lookbackMs = lookbackMs,
            ),
            isSelected = selectedEventIndex == index,
        )
    }
