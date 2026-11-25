package `fun`.abbas.replay.publishedfixture.encrypted

import android.app.Activity
import android.os.Bundle
import android.widget.TextView
import `fun`.abbas.replay.crypto.VisualAesGcm
import `fun`.abbas.replay.recorder.api.ReplayProtection
import `fun`.abbas.replay.sdk.VisualRecording
import `fun`.abbas.replay.sdk.VisualReplay
import `fun`.abbas.replay.sdk.VisualReplayConfig
import `fun`.abbas.replay.sdk.VisualStartResult
import java.security.SecureRandom

class MainActivity : Activity() {
    private var recording: VisualRecording? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply { text = "Published VSC3 encrypted fixture" })
        val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val config = VisualReplayConfig(protection = ReplayProtection.EncryptedPortable,
            encryption = VisualAesGcm { key.copyOf() })
        val started = VisualReplay.start(this, config) { key.fill(0) }
        if (started is VisualStartResult.Started) recording = started.recording.also { it.attach(window) }
        else key.fill(0)
    }
    override fun onDestroy() { recording?.stop(); super.onDestroy() }
}
