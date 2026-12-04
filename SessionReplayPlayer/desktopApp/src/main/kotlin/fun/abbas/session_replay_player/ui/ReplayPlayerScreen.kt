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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import `fun`.abbas.replay.format.VisualRecordingReader
import `fun`.abbas.session_replay_player.file.DesktopReplayFilePicker
import `fun`.abbas.session_replay_player.player.model.PlayerAction
import `fun`.abbas.session_replay_player.player.model.PlayerEvent
import `fun`.abbas.session_replay_player.player.model.PlayerLoadState
import `fun`.abbas.session_replay_player.player.model.PlayerUiState
import `fun`.abbas.session_replay_player.player.model.ReplayFileProtection
import `fun`.abbas.session_replay_player.player.viewmodel.ReplayPlayerViewModel
import `fun`.abbas.session_replay_player.replay.ReplayCore
import `fun`.abbas.session_replay_player.replay.crypto.ReplayEnvelopeErrorMapper
import `fun`.abbas.session_replay_player.replay.crypto.ReplayPortableKey
import `fun`.abbas.session_replay_player.replay.decoder.JsonReplayDecoder
import `fun`.abbas.session_replay_player.replay.decoder.ReplayDecodeError
import `fun`.abbas.session_replay_player.replay.resource.createJvmReplayResourceLoader
import `fun`.abbas.session_replay_player.replay.source.ReplayContainerDetector
import `fun`.abbas.session_replay_player.replay.source.ReplayContainerKind
import `fun`.abbas.session_replay_player.replay.source.ReplaySource
import `fun`.abbas.session_replay_player.replay.source.fromFile
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class PendingEncryptedOpen(
    val name: String,
    val file: File,
    val visual: Boolean = false,
)

private data class VisualOpen(val file: File, val key: ReplayPortableKey? = null)

@Composable
fun ReplayPlayerScreen(
    viewModel: ReplayPlayerViewModel = viewModel {
        ReplayPlayerViewModel(resourceLoader = createJvmReplayResourceLoader())
    },
    pickReplayFile: () -> DesktopReplayFilePicker.PickedPath? = DesktopReplayFilePicker::pickReplayFile,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var pendingEncrypted by remember { mutableStateOf<PendingEncryptedOpen?>(null) }
    var visualFile by remember { mutableStateOf<VisualOpen?>(null) }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                PlayerEvent.RequestOpenFile -> {
                    // Open the modal on a later AWT event, outside Compose's input coroutine.
                    val picked = kotlinx.coroutines.suspendCancellableCoroutine<DesktopReplayFilePicker.PickedPath?> { continuation ->
                        java.awt.EventQueue.invokeLater {
                            val result = runCatching { pickReplayFile() }
                            if (continuation.isActive) continuation.resumeWith(result)
                        }
                    } ?: return@collect
                    if (withContext(Dispatchers.IO) { VisualRecordingReader.requiresKey(picked.file) }) {
                        pendingEncrypted = PendingEncryptedOpen(picked.name, picked.file, visual = true)
                        return@collect
                    }
                    if (withContext(Dispatchers.IO) { VisualRecordingReader.recognizes(picked.file) }) {
                        visualFile = VisualOpen(picked.file)
                        return@collect
                    }
                    when (val kind = ReplayContainerDetector.detect(picked.file)) {
                        ReplayContainerKind.EncryptedEnvelopeV1 -> {
                            pendingEncrypted = PendingEncryptedOpen(picked.name, picked.file)
                        }
                        ReplayContainerKind.PlaintextJson -> {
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
                                            protection = ReplayFileProtection.Unencrypted,
                                        ),
                                    )
                                },
                                onFailure = { error ->
                                    if (error is CancellationException) throw error
                                    val message = when (error) {
                                        is ReplayDecodeError -> ReplayCore.mapErrorMessage(error)
                                        else -> "Failed to read file: ${error.message ?: "unknown error"}"
                                    }
                                    viewModel.onAction(PlayerAction.LoadFailed(message = message))
                                },
                            )
                        }
                        ReplayContainerKind.PlaintextVisual, ReplayContainerKind.PlaintextProtobuf -> {
                            val documentResult = withContext(Dispatchers.IO) {
                                ReplayContainerDetector.decodeDocument(picked.file)
                            }
                            documentResult.fold(
                                onSuccess = { document ->
                                    viewModel.onAction(
                                        PlayerAction.DocumentSelected(
                                            sourceName = picked.name,
                                            document = document,
                                            protection = ReplayFileProtection.Unencrypted,
                                        ),
                                    )
                                },
                                onFailure = { error ->
                                    if (error is CancellationException) throw error
                                    val message = when (error) {
                                        is ReplayDecodeError -> ReplayCore.mapErrorMessage(error)
                                        else -> "Failed to read binary replay: ${error.message ?: "unknown error"}"
                                    }
                                    viewModel.onAction(PlayerAction.LoadFailed(message = message))
                                },
                            )
                        }
                        is ReplayContainerKind.Unknown -> {
                            viewModel.onAction(
                                PlayerAction.LoadFailed(
                                    message = "Unrecognized replay file: ${kind.reason}",
                                ),
                            )
                        }
                    }
                }
                is PlayerEvent.FrameJsonReady -> {
                    clipboard.setText(AnnotatedString(event.json))
                }
                is PlayerEvent.FrameJsonUnavailable -> Unit
            }
        }
    }

    pendingEncrypted?.let { pending ->
        PortableKeyDialog(
            fileName = pending.name,
            onDismiss = { pendingEncrypted = null },
            onConfirm = { keyText ->
                val keyResult = ReplayPortableKey.decodeBase64Url(keyText.toCharArray())
                keyResult.fold(
                    onSuccess = { key ->
                        val open = pending
                        pendingEncrypted = null
                        if (open.visual) {
                            visualFile = VisualOpen(open.file, key)
                            return@fold
                        }
                        // Parent composition scope — do not key a LaunchedEffect on a request
                        // that is cleared mid-flight (that cancels decrypt and surfaces as
                        // "The coroutine scope left the composition" / cancellation noise).
                        scope.launch {
                            try {
                                val documentResult = withContext(Dispatchers.IO) {
                                    ReplayContainerDetector.decodeDocument(
                                        file = open.file,
                                        portableKey = key,
                                    )
                                }
                                documentResult.fold(
                                    onSuccess = { document ->
                                        viewModel.onAction(
                                            PlayerAction.DocumentSelected(
                                                sourceName = open.name,
                                                document = document,
                                                protection = ReplayFileProtection.EncryptedAuthenticated,
                                            ),
                                        )
                                    },
                                    onFailure = { error ->
                                        if (error is CancellationException) throw error
                                        viewModel.onAction(
                                            PlayerAction.LoadFailed(
                                                message = ReplayEnvelopeErrorMapper.map(error),
                                            ),
                                        )
                                    },
                                )
                            } finally {
                                // Keep cleanup outside withContext so cancellation before the
                                // IO block starts cannot leave the decoded key in memory.
                                key.destroy()
                            }
                        }
                    },
                    onFailure = {
                        pendingEncrypted = null
                        viewModel.onAction(
                            PlayerAction.LoadFailed(message = "Invalid key or corrupt envelope"),
                        )
                    },
                )
            },
        )
    }

    val visual = visualFile
    if (visual != null) {
        VisualReplayPane(
            visual.file,
            visual.key,
            onClose = { visualFile = null },
            onRetryKey = {
                visualFile = null
                pendingEncrypted = PendingEncryptedOpen(visual.file.name, visual.file, visual = true)
            },
        )
    } else {
        ReplayPlayerContent(state = state, onAction = viewModel::onAction)
    }
}

/**
 * Pure UI tree driven by [PlayerUiState] — used by production screen and Compose UI tests.
 * Tests inject [PlayerAction.FileSelected] instead of driving the Swing file picker.
 */
@Composable
fun ReplayPlayerContent(
    state: PlayerUiState,
    onAction: (PlayerAction) -> Unit,
) {
    Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFF121212)) {
        Column(modifier = Modifier.fillMaxSize()) {
            PlaybackControls(
                state = state,
                onOpen = { onAction(PlayerAction.OpenFile) },
                onPlay = { onAction(PlayerAction.Play) },
                onPause = { onAction(PlayerAction.Pause) },
                onStop = { onAction(PlayerAction.Stop) },
                onPreviousFrame = { onAction(PlayerAction.PreviousFrame) },
                onNextFrame = { onAction(PlayerAction.NextFrame) },
                onSpeed = { onAction(PlayerAction.SetSpeed(it)) },
                onToggleBounds = { onAction(PlayerAction.ToggleBounds) },
                onToggleEvents = { onAction(PlayerAction.ToggleEvents) },
                onToggleScreenshotBase = { onAction(PlayerAction.ToggleScreenshotBase) },
                onToggleStructuredOverlay = { onAction(PlayerAction.ToggleStructuredOverlay) },
                onToggleAppBackgroundColor = { onAction(PlayerAction.ToggleAppBackgroundColor) },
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
                        .padding(horizontal = 8.dp)
                        .testTag(PlayerUiTags.RECOVERY_BANNER),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Diff recovery @ frame ${warning.frameIndex}: ${warning.reason}",
                        color = Color(0xFFFFCC80),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = { onAction(PlayerAction.DismissRecoveryWarning) },
                        modifier = Modifier.testTag(PlayerUiTags.RECOVERY_DISMISS),
                    ) {
                        Text("Dismiss")
                    }
                }
            }

            state.skippedInvalidSnapshotMessage?.let { message ->
                Text(
                    text = message,
                    color = Color(0xFFFFCC80),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 2.dp)
                        .background(Color(0x33FFC107))
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                        .testTag(PlayerUiTags.SKIPPED_INVALID_BANNER),
                )
            }

            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                ReplayCanvas(
                    state = state,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize()
                        .background(Color(0xFF1E1E1E)),
                    onSelectAtSource = { x, y ->
                        onAction(PlayerAction.SelectAtSource(x, y))
                    },
                )
                AnalysisPanel(
                    state = state,
                    onJumpToEvent = { index ->
                        onAction(PlayerAction.JumpToEvent(index))
                    },
                    onCopyFrameJson = { onAction(PlayerAction.CopyCurrentFrameJson) },
                )
            }

            TimelineBar(
                positionMs = state.positionMs,
                durationMs = state.durationMs,
                events = state.events,
                timelineMarkers = state.timelineMarkers,
                enabled = state.isReady,
                onSeekStarted = { onAction(PlayerAction.SeekStarted) },
                onSeek = { onAction(PlayerAction.SeekTo(it)) },
                onSeekEnded = { onAction(PlayerAction.SeekEnded) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
    }
}
