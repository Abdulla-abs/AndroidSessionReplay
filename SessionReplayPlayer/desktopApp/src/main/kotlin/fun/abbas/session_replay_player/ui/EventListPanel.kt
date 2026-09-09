package `fun`.abbas.session_replay_player.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import `fun`.abbas.session_replay_player.player.model.EventListItem
import `fun`.abbas.session_replay_player.player.model.PlayerUiState
import `fun`.abbas.session_replay_player.player.model.SelectedNodeInfo
import `fun`.abbas.session_replay_player.replay.model.ReplayFrameKind

@Composable
fun AnalysisPanel(
    state: PlayerUiState,
    onJumpToEvent: (eventIndex: Int) -> Unit,
    onCopyFrameJson: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxHeight()
            .width(300.dp)
            .background(Color(0xFF1A1A1A))
            .padding(horizontal = 8.dp, vertical = 8.dp)
            .testTag(PlayerUiTags.ANALYSIS_PANEL),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Inspector",
                style = MaterialTheme.typography.titleSmall,
                color = Color(0xFFE0E0E0),
            )
            TextButton(
                onClick = onCopyFrameJson,
                enabled = state.isReady && state.currentState != null,
                modifier = Modifier.testTag(PlayerUiTags.COPY_FRAME_JSON),
            ) {
                Text("Copy JSON")
            }
        }
        NodeInspectorPanel(
            info = state.selectedNodeInfo,
            frameKind = state.frameKind,
            modifier = Modifier
                .fillMaxWidth()
                .height(200.dp)
                .testTag(PlayerUiTags.INSPECTOR),
        )

        Spacer(modifier = Modifier.height(12.dp))
        HorizontalDivider(color = Color(0xFF2A2A2A))
        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = "Events",
            style = MaterialTheme.typography.titleSmall,
            color = Color(0xFFE0E0E0),
            modifier = Modifier.padding(bottom = 8.dp),
        )
        EventListPanel(
            state = state,
            onJumpToEvent = onJumpToEvent,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .testTag(PlayerUiTags.EVENT_LIST),
        )
    }
}

@Composable
fun NodeInspectorPanel(
    info: SelectedNodeInfo?,
    frameKind: ReplayFrameKind,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .background(Color(0xFF222222))
            .padding(10.dp)
            .verticalScroll(rememberScrollState()),
    ) {
        if (info == null) {
            Text(
                text = "Click a node on the canvas to inspect it.",
                color = Color(0xFF90A4AE),
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(modifier = Modifier.height(8.dp))
            InspectorRow(
                label = "Frame",
                value = frameKindLabel(frameKind),
                valueTag = PlayerUiTags.INSPECTOR_FRAME,
            )
            return
        }

        InspectorRow(label = "id", value = info.id.toString(), valueTag = PlayerUiTags.INSPECTOR_ID)
        if (info.type.equals("blocked", ignoreCase = true)) {
            InspectorRow(
                label = "type",
                value = "Blocked content",
                valueTag = PlayerUiTags.INSPECTOR_TYPE,
            )
            InspectorRow(
                label = "text",
                value = "—",
                valueTag = PlayerUiTags.INSPECTOR_TEXT,
            )
            InspectorRow(
                label = "bounds",
                value = "[${info.bounds.left.toInt()}, ${info.bounds.top.toInt()}, " +
                    "${info.bounds.right.toInt()}, ${info.bounds.bottom.toInt()}]",
            )
            InspectorRow(label = "visibility", value = info.visibility)
            InspectorRow(label = "alpha", value = info.alpha.toString())
            InspectorRow(label = "parentId", value = info.parentId?.toString() ?: "—")
            InspectorRow(
                label = "frame",
                value = frameKindLabel(info.frameKind),
                valueTag = PlayerUiTags.INSPECTOR_FRAME,
            )
            return
        }

        InspectorRow(label = "type", value = info.type, valueTag = PlayerUiTags.INSPECTOR_TYPE)
        InspectorRow(label = "text", value = info.text ?: "—", valueTag = PlayerUiTags.INSPECTOR_TEXT)
        InspectorRow(
            label = "first",
            value = info.firstAppearanceMs?.let { formatReplayTime(it) } ?: "—",
            valueTag = PlayerUiTags.INSPECTOR_FIRST_SEEN,
        )
        InspectorRow(
            label = "last",
            value = info.lastAppearanceMs?.let { formatReplayTime(it) } ?: "—",
            valueTag = PlayerUiTags.INSPECTOR_LAST_SEEN,
        )
        InspectorRow(
            label = "bounds",
            value = "[${info.bounds.left.toInt()}, ${info.bounds.top.toInt()}, " +
                "${info.bounds.right.toInt()}, ${info.bounds.bottom.toInt()}]",
        )
        InspectorRow(label = "visibility", value = info.visibility)
        InspectorRow(label = "alpha", value = info.alpha.toString())
        InspectorRow(label = "parentId", value = info.parentId?.toString() ?: "—")
        InspectorRow(label = "children", value = info.childCount.toString())
        InspectorRow(
            label = "frame",
            value = frameKindLabel(info.frameKind),
            valueTag = PlayerUiTags.INSPECTOR_FRAME,
        )
    }
}

@Composable
private fun InspectorRow(
    label: String,
    value: String,
    valueTag: String? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = label,
            color = Color(0xFF90A4AE),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.width(72.dp),
        )
        Text(
            text = value,
            color = Color(0xFFECEFF1),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier
                .weight(1f)
                .then(if (valueTag != null) Modifier.testTag(valueTag) else Modifier),
        )
    }
}

private fun frameKindLabel(kind: ReplayFrameKind): String =
    when (kind) {
        ReplayFrameKind.None -> "None"
        ReplayFrameKind.Full -> "Full"
        ReplayFrameKind.Diff -> "Diff"
        ReplayFrameKind.Recovery -> "Recovery"
        ReplayFrameKind.Screenshot -> "Screenshot"
    }

@Composable
fun EventListPanel(
    state: PlayerUiState,
    onJumpToEvent: (eventIndex: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    when {
        !state.isReady -> {
            EmptyEventState(
                message = "Open a .replay file to inspect events.",
                modifier = modifier,
            )
        }
        state.events.isEmpty() -> {
            EmptyEventState(
                message = "No events in this session.",
                modifier = modifier,
            )
        }
        else -> {
            val items = state.eventListItems
            val listState = rememberLazyListState()
            val selectedIndex = state.selectedEventIndex
            LaunchedEffect(selectedIndex, state.positionMs) {
                val scrollTo = selectedIndex
                    ?: items.indexOfFirst { it.isNearPosition }.takeIf { it >= 0 }
                if (scrollTo != null && scrollTo in items.indices) {
                    listState.animateScrollToItem(scrollTo)
                }
            }
            Row(modifier = modifier.fillMaxSize()) {
                LazyColumn(state = listState, modifier = Modifier.weight(1f).fillMaxHeight(), contentPadding = PaddingValues(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    items(items, key = { it.index }) { item ->
                        EventListRow(item = item, onClick = { onJumpToEvent(item.index) })
                    }
                }
                VerticalScrollbar(adapter = rememberScrollbarAdapter(listState), modifier = Modifier.fillMaxHeight().padding(start = 4.dp))
            }
        }
    }
}

@Composable
private fun EventListRow(
    item: EventListItem,
    onClick: () -> Unit,
) {
    val background = when {
        item.isSelected -> Color(0xFF37474F)
        item.isNearPosition -> Color(0xFF263238)
        else -> Color.Transparent
    }
    val typeColor = eventTypeColor(item.type)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(background)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .testTag(PlayerUiTags.eventRow(item.index)),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = item.type,
                color = typeColor,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (item.isSelected || item.isNearPosition) {
                    FontWeight.SemiBold
                } else {
                    FontWeight.Normal
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = formatReplayTime(item.timestampMs),
                color = Color(0xFFB0BEC5),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
    HorizontalDivider(color = Color(0xFF2A2A2A), thickness = 0.5.dp)
}

@Composable
private fun EmptyEventState(
    message: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxSize().padding(12.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = message,
            color = Color(0xFF90A4AE),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

private fun eventTypeColor(type: String): Color =
    when (type.lowercase()) {
        "click" -> Color(0xFFFFB74D)
        "scroll" -> Color(0xFFFFD54F)
        "touchdown", "touch_down" -> Color(0xFF81C784)
        "touchup", "touch_up" -> Color(0xFF64B5F6)
        else -> Color(0xFFCFD8DC)
    }
