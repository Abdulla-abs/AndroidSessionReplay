package `fun`.abbas.replay.publishedfixture.base

import android.app.Activity
import android.os.Bundle
import android.widget.TextView
import `fun`.abbas.replay.sdk.VisualRecording
import `fun`.abbas.replay.sdk.VisualReplay
import `fun`.abbas.replay.sdk.VisualStartResult

class MainActivity : Activity() {
    private var recording: VisualRecording? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply { text = "Published VSC3 API 19 fixture" })
        recording = (VisualReplay.start(this) { } as VisualStartResult.Started).recording.also { it.attach(window) }
    }
    override fun onDestroy() { recording?.stop(); super.onDestroy() }
}
