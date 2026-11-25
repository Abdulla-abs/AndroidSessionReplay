package `fun`.abbas.replay.publishedfixture.compose

import androidx.activity.ComponentActivity
import android.os.Bundle
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.TextLayoutResult
import `fun`.abbas.replay.compose.VisualComposeCapture
import `fun`.abbas.replay.compose.visualCapture
import `fun`.abbas.replay.compose.visualText
import `fun`.abbas.replay.sdk.VisualRecording
import `fun`.abbas.replay.sdk.VisualReplay
import `fun`.abbas.replay.sdk.VisualReplayConfig
import `fun`.abbas.replay.sdk.VisualStartResult

class MainActivity : ComponentActivity() {
    private var recording: VisualRecording? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val capture = VisualComposeCapture()
        setContentView(ComposeView(this).apply { setContent {
            var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
            BasicText("Published VSC3 Compose fixture", onTextLayout = { layout = it },
                modifier = Modifier.visualCapture(capture, "text") {
                    layout?.let { visualText(it, android.graphics.Color.BLACK) }.orEmpty()
                })
        } })
        val started = VisualReplay.start(this, VisualReplayConfig(adapters = listOf(capture))) { }
        recording = (started as VisualStartResult.Started).recording.also { it.attach(window) }
    }
    override fun onDestroy() { recording?.stop(); super.onDestroy() }
}
