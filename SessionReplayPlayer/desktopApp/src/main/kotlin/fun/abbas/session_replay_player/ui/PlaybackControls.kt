package `fun`.abbas.session_replay_player.ui

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.unit.dp
import `fun`.abbas.session_replay_player.player.model.PlayerSettings
import `fun`.abbas.session_replay_player.player.model.PlayerUiState

@Composable
fun PlaybackControls(
    state: PlayerUiState,
    onOpen: () -> Unit,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onStop: () -> Unit,
    onSpeed: (Float) -> Unit,
    onToggleBounds: () -> Unit,
    onToggleEvents: () -> Unit,
    onToggleScreenshotBase: () -> Unit = {},
    onToggleStructuredOverlay: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var speedMenuOpen by remember { mutableStateOf(false) }
    val ready = state.isReady

    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Button(onClick = onOpen) {
            Text("Open")
        }

        if (state.isPlaying) {
            Button(onClick = onPause, enabled = ready) { Text("Pause") }
        } else {
            Button(onClick = onPlay, enabled = ready) {
                Text(if (state.isCompleted) "Replay" else "Play")
            }
        }

        OutlinedButton(onClick = onStop, enabled = ready) {
            Text("Stop")
        }

        TextButton(onClick = { speedMenuOpen = true }, enabled = ready) {
            Text("${formatSpeed(state.speed)} ▾")
        }
        DropdownMenu(expanded = speedMenuOpen, onDismissRequest = { speedMenuOpen = false }) {
            PlayerSettings.playbackSpeeds.forEach { speed ->
                DropdownMenuItem(
                    text = { Text(formatSpeed(speed)) },
                    onClick = {
                        onSpeed(speed)
                        speedMenuOpen = false
                    },
                )
            }
        }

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
            selected = state.showBounds,
            onClick = onToggleBounds,
            label = { Text("Bounds") },
            enabled = ready,
        )

        val sourceName =
            (state.loadState as? `fun`.abbas.session_replay_player.player.model.PlayerLoadState.Ready)
                ?.sourceName
        if (sourceName != null) {
            Text(
                text = sourceName,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    }
}

private fun formatSpeed(speed: Float): String =
    if (speed == speed.toLong().toFloat()) {
        "${speed.toLong()}x"
    } else {
        "${speed}x"
    }
