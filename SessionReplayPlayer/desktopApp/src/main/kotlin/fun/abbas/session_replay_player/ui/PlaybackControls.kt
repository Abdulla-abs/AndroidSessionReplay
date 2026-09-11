package `fun`.abbas.session_replay_player.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import `fun`.abbas.session_replay_player.player.model.PlayerLoadState
import `fun`.abbas.session_replay_player.player.model.PlayerSettings
import `fun`.abbas.session_replay_player.player.model.PlayerUiState
import `fun`.abbas.session_replay_player.player.model.ReplayFileProtection
import `fun`.abbas.session_replay_player.replay.model.ReplayFrameKind

@Composable
fun PlaybackControls(
    state: PlayerUiState,
    onOpen: () -> Unit,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onStop: () -> Unit,
    onPreviousFrame: () -> Unit,
    onNextFrame: () -> Unit,
    onSpeed: (Float) -> Unit,
    onToggleBounds: () -> Unit,
    onToggleEvents: () -> Unit,
    onToggleScreenshotBase: () -> Unit = {},
    onToggleStructuredOverlay: () -> Unit = {},
    onToggleAppBackgroundColor: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var speedMenuOpen by remember { mutableStateOf(false) }
    val ready = state.isReady

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = onOpen,
                modifier = Modifier.testTag(PlayerUiTags.OPEN),
            ) {
                Text("Open")
            }

            OutlinedButton(
                onClick = onPreviousFrame,
                enabled = ready && state.canGoPreviousFrame,
                modifier = Modifier.testTag(PlayerUiTags.PREV_FRAME),
            ) {
                Text("◀ Frame")
            }

            if (state.isPlaying) {
                Button(
                    onClick = onPause,
                    enabled = ready,
                    modifier = Modifier.testTag(PlayerUiTags.PAUSE),
                ) { Text("Pause") }
            } else {
                Button(
                    onClick = onPlay,
                    enabled = ready,
                    modifier = Modifier.testTag(PlayerUiTags.PLAY),
                ) {
                    Text(if (state.isCompleted) "Replay" else "Play")
                }
            }

            OutlinedButton(
                onClick = onNextFrame,
                enabled = ready && state.canGoNextFrame,
                modifier = Modifier.testTag(PlayerUiTags.NEXT_FRAME),
            ) {
                Text("Frame ▶")
            }

            OutlinedButton(
                onClick = onStop,
                enabled = ready,
                modifier = Modifier.testTag(PlayerUiTags.STOP),
            ) {
                Text("Stop")
            }

            Box {
                TextButton(
                    onClick = { speedMenuOpen = true },
                    enabled = ready,
                    modifier = Modifier.testTag(PlayerUiTags.SPEED),
                ) {
                    Text("${formatSpeed(state.speed)} ▾")
                }
                DropdownMenu(
                    expanded = speedMenuOpen,
                    onDismissRequest = { speedMenuOpen = false },
                ) {
                    PlayerSettings.playbackSpeeds.forEach { speed ->
                        DropdownMenuItem(
                            text = { Text(formatSpeed(speed)) },
                            onClick = {
                                onSpeed(speed)
                                speedMenuOpen = false
                            },
                            modifier = Modifier.testTag(PlayerUiTags.speedOption(speed)),
                        )
                    }
                }
            }

            FrameStatusLabel(state = state)
        }

        // Separate wrapping row so option chips (incl. App background) are not clipped.
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            FilterChip(
                selected = state.showEvents,
                onClick = onToggleEvents,
                label = { Text("Events") },
                enabled = ready,
            )
            FilterChip(
                selected = state.showScreenshotBase,
                onClick = onToggleScreenshotBase,
                label = { Text("Screenshot") },
                enabled = ready,
            )
            FilterChip(
                selected = state.showStructuredOverlay,
                onClick = onToggleStructuredOverlay,
                label = { Text("Nodes") },
                enabled = ready,
            )
            FilterChip(
                selected = state.useAppBackgroundColor,
                onClick = onToggleAppBackgroundColor,
                label = { Text("App background") },
                enabled = ready,
                modifier = Modifier.testTag(PlayerUiTags.APP_BACKGROUND),
            )
            FilterChip(
                selected = state.showBounds,
                onClick = onToggleBounds,
                label = { Text("Bounds") },
                enabled = ready,
            )

            val readyState = state.loadState as? PlayerLoadState.Ready
            val sourceName = readyState?.sourceName
            if (sourceName != null) {
                Text(
                    text = sourceName,
                    modifier = Modifier
                        .padding(start = 8.dp)
                        .testTag(PlayerUiTags.SOURCE_NAME),
                )
            }
            when (readyState?.protection) {
                ReplayFileProtection.EncryptedAuthenticated -> {
                    Text(
                        text = "Encrypted / authenticated",
                        color = Color(0xFF81C784),
                        modifier = Modifier
                            .padding(start = 8.dp)
                            .testTag(PlayerUiTags.PROTECTION_STATUS),
                    )
                }
                ReplayFileProtection.Unencrypted -> {
                    if (sourceName != null) {
                        Text(
                            text = "Unencrypted replay",
                            color = Color(0xFFFFB74D),
                            modifier = Modifier
                                .padding(start = 8.dp)
                                .testTag(PlayerUiTags.PROTECTION_STATUS),
                        )
                    }
                }
                null -> Unit
            }
        }
    }
}

@Composable
private fun FrameStatusLabel(state: PlayerUiState) {
    if (!state.isReady) return
    val label = when (state.frameKind) {
        ReplayFrameKind.None -> "Before first frame"
        ReplayFrameKind.Full -> {
            val fullTs = state.activeFullSnapshotTimestampMs ?: return
            "Full @ ${formatReplayTime(fullTs)}"
        }
        ReplayFrameKind.Diff -> {
            val fullTs = state.activeFullSnapshotTimestampMs
            val rev = state.structureRevisionMs
            if (fullTs != null && rev != null) {
                "Diff @ ${formatReplayTime(rev)} (Full @ ${formatReplayTime(fullTs)})"
            } else {
                "Diff"
            }
        }
        ReplayFrameKind.Recovery -> {
            val fullTs = state.activeFullSnapshotTimestampMs
            if (fullTs != null) {
                "Recovery (holding Full @ ${formatReplayTime(fullTs)})"
            } else {
                "Recovery"
            }
        }
        ReplayFrameKind.Screenshot -> {
            val fullTs = state.activeFullSnapshotTimestampMs
            if (fullTs != null) {
                "Screenshot @ ${formatReplayTime(state.positionMs)} (Full @ ${formatReplayTime(fullTs)})"
            } else {
                "Screenshot @ ${formatReplayTime(state.positionMs)}"
            }
        }
    }
    Text(
        text = label,
        color = when (state.frameKind) {
            ReplayFrameKind.Recovery -> Color(0xFFFFCC80)
            else -> Color(0xFFB0BEC5)
        },
        modifier = Modifier
            .padding(horizontal = 4.dp)
            .testTag(PlayerUiTags.FRAME_STATUS)
            .semantics { contentDescription = "frameKind:${state.frameKind.name}" },
    )
}

private fun formatSpeed(speed: Float): String =
    if (speed == speed.toLong().toFloat()) {
        "${speed.toLong()}x"
    } else {
        "${speed}x"
    }

