package `fun`.abbas.session_replay_player.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.dp
import `fun`.abbas.replay.crypto.VisualAesGcm
import `fun`.abbas.replay.format.VisualAuthenticationFailed
import `fun`.abbas.replay.format.VisualCompletion
import `fun`.abbas.replay.format.VisualEndReason
import `fun`.abbas.session_replay_player.replay.crypto.ReplayPortableKey
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext

@Composable
internal fun VisualReplayPane(
    file: File,
    key: ReplayPortableKey?,
    onClose: () -> Unit,
    onRetryKey: () -> Unit,
) {
    var duration by remember(file, key) { mutableStateOf<Long?>(null) }
    var completion by remember(file, key) { mutableStateOf<VisualCompletion?>(null) }
    var position by remember(file, key) { mutableStateOf(0L) }
    var playing by remember(file, key) { mutableStateOf(false) }
    var frame by remember(file, key) { mutableStateOf<ImageBitmap?>(null) }
    var failure by remember(file, key) { mutableStateOf<Exception?>(null) }
    var encrypted by remember(file, key) { mutableStateOf(false) }

    DisposableEffect(key) {
        onDispose { key?.destroy() }
    }

    LaunchedEffect(file, key) {
        try {
            withContext(Dispatchers.IO) {
                val opened = try {
                    val provider = key?.let {
                        VisualAesGcm {
                            try {
                                it.copyBytes()
                            } finally {
                                it.destroy()
                            }
                        }
                    }
                    VisualDesktopSession(file, provider)
                } finally {
                    key?.destroy()
                }
                opened.use { session ->
                    withContext(Dispatchers.Main) {
                        duration = session.durationMs
                        completion = session.completion
                        encrypted = session.isEncrypted
                        snapshotFlow { position }.conflate().collect { time ->
                            frame = withContext(Dispatchers.IO) { session.renderAt(time) }
                        }
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            failure = error
            playing = false
        }
    }

    LaunchedEffect(playing, file, key) {
        if (!playing) return@LaunchedEffect
        val end = duration ?: return@LaunchedEffect
        var previous = System.nanoTime()
        while (position < end) {
            delay(40)
            val now = System.nanoTime()
            position = minOf(position + (now - previous) / 1_000_000, end)
            previous = now
        }
        playing = false
    }

    Surface(modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onClose) { Text("Close replay") }
                Text(file.name)
                if (encrypted) Text("Encrypted", Modifier.padding(start = 12.dp))
                completion?.statusText()?.let { Text(it, Modifier.padding(start = 12.dp)) }
            }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                val image = frame
                val error = failure
                when {
                    error != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(error.message ?: "Unable to read visual replay")
                        if (key != null && error is VisualAuthenticationFailed) {
                            TextButton(onClick = onRetryKey) { Text("Try another key") }
                        }
                    }
                    duration == null -> Text("Reading replay…")
                    image == null -> Text("No visual scene at this time")
                    else -> Image(image, contentDescription = "Recorded visual scene", modifier = Modifier.fillMaxSize())
                }
            }
            val end = duration
            if (end != null && failure == null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        enabled = end > 0,
                        onClick = {
                            if (!playing && position >= end) position = 0
                            playing = !playing
                        },
                    ) { Text(if (playing) "Pause" else "Play") }
                    Slider(
                        value = if (end == 0L) 0f else position.toFloat() / end,
                        onValueChange = { position = (it * end).toLong() },
                        enabled = end > 0,
                        modifier = Modifier.weight(1f),
                    )
                    Text("${position} ms / ${end} ms", Modifier.padding(start = 12.dp))
                }
            }
        }
    }
}

private fun VisualCompletion.statusText(): String? = when (this) {
    VisualCompletion.RecoveredPartial -> "Recovered partial recording"
    is VisualCompletion.Finished -> when (reason) {
        VisualEndReason.Stopped -> null
        VisualEndReason.LimitReached -> "File size limit reached"
        VisualEndReason.QueueOverflow -> "Capture queue limit reached"
        VisualEndReason.SceneLimit -> "Scene capacity reached"
    }
}
