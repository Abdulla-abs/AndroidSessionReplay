package `fun`.abbas.session_replay_player.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import `fun`.abbas.session_replay_player.player.model.TimelineFrameMarker
import `fun`.abbas.session_replay_player.player.model.TimelineMarkerKind
import `fun`.abbas.session_replay_player.replay.model.ReplayEvent

@Composable
fun TimelineBar(
    positionMs: Long,
    durationMs: Long,
    events: List<ReplayEvent>,
    timelineMarkers: List<TimelineFrameMarker>,
    enabled: Boolean,
    onSeekStarted: () -> Unit,
    onSeek: (Long) -> Unit,
    onSeekEnded: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val progress = if (durationMs <= 0L) 0f else (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
    var seeking by remember { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxWidth().testTag(PlayerUiTags.TIMELINE)) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth().height(28.dp)) {
            val trackWidth = maxWidth
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .fillMaxWidth()
                    .height(4.dp)
                    .background(Color(0xFF444444)),
            )
            if (durationMs > 0L) {
                timelineMarkers.forEach { marker ->
                    val fraction = (marker.timestampMs.toFloat() / durationMs).coerceIn(0f, 1f)
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .offset(x = trackWidth * fraction - 1.5.dp)
                            .width(3.dp)
                            .height(14.dp)
                            .background(frameMarkerColor(marker.kind), RoundedCornerShape(1.dp)),
                    )
                }
                events.forEach { event ->
                    val fraction = (event.timestampMs.toFloat() / durationMs).coerceIn(0f, 1f)
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .offset(x = trackWidth * fraction - 2.dp)
                            .size(4.dp)
                            .background(eventMarkerColor(event.type), CircleShape),
                    )
                }
            }
            Slider(
                value = progress,
                onValueChange = { value ->
                    if (!seeking) {
                        seeking = true
                        onSeekStarted()
                    }
                    onSeek((value * durationMs).toLong())
                },
                onValueChangeFinished = {
                    seeking = false
                    onSeekEnded()
                },
                enabled = enabled && durationMs > 0L,
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.Center),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = formatReplayTime(positionMs),
                style = MaterialTheme.typography.labelMedium,
                color = Color(0xFFDDDDDD),
                modifier = Modifier.testTag(PlayerUiTags.TIMELINE_POSITION),
            )
            Text(
                text = formatReplayTime(durationMs),
                style = MaterialTheme.typography.labelMedium,
                color = Color(0xFFAAAAAA),
                modifier = Modifier.testTag(PlayerUiTags.TIMELINE_DURATION),
            )
        }

        if (enabled) {
            TimelineLegend(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, start = 4.dp, end = 4.dp)
                    .testTag(PlayerUiTags.TIMELINE_LEGEND),
            )
        }
    }
}

@Composable
private fun TimelineLegend(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LegendFrameSwatch(kind = TimelineMarkerKind.Full, label = "Full")
        LegendFrameSwatch(kind = TimelineMarkerKind.Diff, label = "Diff")
        LegendFrameSwatch(kind = TimelineMarkerKind.Recovery, label = "Recovery")
        LegendFrameSwatch(kind = TimelineMarkerKind.Screenshot, label = "Screenshot")
        LegendEventDot(color = eventMarkerColor("click"), label = "Click")
        LegendEventDot(color = eventMarkerColor("scroll"), label = "Scroll")
    }
}

@Composable
private fun LegendFrameSwatch(kind: TimelineMarkerKind, label: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .width(8.dp)
                .height(10.dp)
                .background(frameMarkerColor(kind), RoundedCornerShape(1.dp)),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = Color(0xFFB0BEC5),
        )
    }
}

@Composable
private fun LegendEventDot(color: Color, label: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .background(color, CircleShape),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = Color(0xFFB0BEC5),
        )
    }
}

internal fun frameMarkerColor(kind: TimelineMarkerKind): Color =
    when (kind) {
        TimelineMarkerKind.Full -> Color(0xFF42A5F5)
        TimelineMarkerKind.Diff -> Color(0xFF66BB6A)
        TimelineMarkerKind.Recovery -> Color(0xFFFFA726)
        TimelineMarkerKind.Screenshot -> Color(0xFFAB47BC)
    }

private fun eventMarkerColor(type: String): Color = when (type.lowercase()) {
    "click" -> Color(0xFFFF5722)
    "scroll" -> Color(0xFFFFC107)
    else -> Color(0xFF64B5F6)
}
