package `fun`.abbas.session_replay_player.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import `fun`.abbas.session_replay_player.file.DesktopReplayFilePicker
import `fun`.abbas.session_replay_player.player.model.PlayerAction
import `fun`.abbas.session_replay_player.player.model.PlayerEvent
import `fun`.abbas.session_replay_player.player.model.PlayerLoadState
import `fun`.abbas.session_replay_player.player.viewmodel.ReplayPlayerViewModel
import `fun`.abbas.session_replay_player.replay.ReplayCore
import `fun`.abbas.session_replay_player.replay.decoder.JsonReplayDecoder
import `fun`.abbas.session_replay_player.replay.decoder.ReplayDecodeError
import `fun`.abbas.session_replay_player.replay.resource.createJvmReplayResourceLoader
import `fun`.abbas.session_replay_player.replay.source.ReplaySource
import `fun`.abbas.session_replay_player.replay.source.fromFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun ReplayPlayerScreen(
    viewModel: ReplayPlayerViewModel = viewModel {
        ReplayPlayerViewModel(resourceLoader = createJvmReplayResourceLoader())
    },
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                PlayerEvent.RequestOpenFile -> {
                    val picked = DesktopReplayFilePicker.pickReplayFile() ?: return@collect
                    val contentResult = runCatching {
                        withContext(Dispatchers.IO) {
                            ReplaySource.fromFile(
                                file = picked.file,
                                maxFileBytes = JsonReplayDecoder.DEFAULT_MAX_FILE_BYTES,
                            ).readText()
                        }
                    }
                    contentResult.fold(
                        onSuccess = { content ->
                            viewModel.onAction(
                                PlayerAction.FileSelected(
                                    sourceName = picked.name,
                                    content = content,
                                ),
                            )
                        },
                        onFailure = { error ->
                            val message = when (error) {
                                is ReplayDecodeError -> ReplayCore.mapErrorMessage(error)
                                else -> "Failed to read file: ${error.message ?: "unknown error"}"
                            }
                            viewModel.onAction(PlayerAction.LoadFailed(message = message))
                        },
                    )
                }
            }
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFF121212)) {
        Column(modifier = Modifier.fillMaxSize()) {
            PlaybackControls(
                state = state,
                onOpen = { viewModel.onAction(PlayerAction.OpenFile) },
                onPlay = { viewModel.onAction(PlayerAction.Play) },
                onPause = { viewModel.onAction(PlayerAction.Pause) },
                onStop = { viewModel.onAction(PlayerAction.Stop) },
                onSpeed = { viewModel.onAction(PlayerAction.SetSpeed(it)) },
                onToggleBounds = { viewModel.onAction(PlayerAction.ToggleBounds) },
                onToggleEvents = { viewModel.onAction(PlayerAction.ToggleEvents) },
                onToggleScreenshotBase = { viewModel.onAction(PlayerAction.ToggleScreenshotBase) },
                onToggleStructuredOverlay = {
                    viewModel.onAction(PlayerAction.ToggleStructuredOverlay)
                },
            )

            when (val load = state.loadState) {
                is PlayerLoadState.Failed -> {
                    Text(
                        text = load.message,
                        color = Color(0xFFFF8A80),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
                else -> Unit
            }

            state.recoveryWarning?.let { warning ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 2.dp)
                        .background(Color(0x33FF9800))
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Diff recovery @ frame ${warning.frameIndex}: ${warning.reason}",
                        color = Color(0xFFFFCC80),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = { viewModel.onAction(PlayerAction.DismissRecoveryWarning) },
                    ) {
                        Text("Dismiss")
                    }
                }
            }

            ReplayCanvas(
                state = state,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(Color(0xFF1E1E1E)),
                onSelectAtSource = { x, y ->
                    viewModel.onAction(PlayerAction.SelectAtSource(x, y))
                },
            )

            TimelineBar(
                positionMs = state.positionMs,
                durationMs = state.durationMs,
                events = state.currentState?.visibleEvents.orEmpty(),
                enabled = state.isReady,
                onSeekStarted = { viewModel.onAction(PlayerAction.SeekStarted) },
                onSeek = { viewModel.onAction(PlayerAction.SeekTo(it)) },
                onSeekEnded = { viewModel.onAction(PlayerAction.SeekEnded) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
    }
}
