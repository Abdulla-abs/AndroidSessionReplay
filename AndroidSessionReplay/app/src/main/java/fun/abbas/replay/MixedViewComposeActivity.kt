package `fun`.abbas.replay

import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import `fun`.abbas.replay.recorder.DefaultReplayRecorder
import `fun`.abbas.replay.recorder.DemoRecordingBridge
import `fun`.abbas.replay.recorder.api.ReplayComposeCaptureScope
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.api.ReplayPrivacyMode
import `fun`.abbas.replay.recorder.api.ReplayRecorderConfig
import `fun`.abbas.replay.recorder.api.ReplayRecorderListener
import `fun`.abbas.replay.recorder.api.setReplayPrivacy
import `fun`.abbas.replay.recorder.capture.compose.ReplayComposeCaptureHost
import java.io.File

/**
 * Mixed traditional View + ComposeView demo for fixture `mixed-view-compose`.
 */
class MixedViewComposeActivity : AppCompatActivity() {
    private lateinit var recorder: DefaultReplayRecorder
    private lateinit var statusText: TextView
    private val captureScopeState = mutableStateOf<ReplayComposeCaptureScope?>(null)

    private val recorderListener = ReplayRecorderListener { reason, result ->
        runOnUiThread {
            captureScopeState.value = null
            DemoRecordingBridge.active = null
            result.onSuccess { file ->
                statusText.text = "Auto-stopped (${reason.name}) → ${file.file.absolutePath}"
            }.onFailure { error ->
                statusText.text = "Auto-stop failed (${reason.name}): ${error.message}"
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_mixed_view_compose)

        recorder = DefaultReplayRecorder(
            activity = this,
            config = ReplayRecorderConfig(
                sampleIntervalMs = 100L,
                fullSnapshotIntervalMs = 1_000L,
            ),
            listener = recorderListener,
        )
        recorder.scheduleRecoverPending(resolveReplayOutput().directory)

        statusText = findViewById(R.id.statusText)
        findViewById<TextView>(R.id.viewSidePublic).setReplayPrivacy(ReplayPrivacyMode.Unmask)

        findViewById<Button>(R.id.btnStart).setOnClickListener {
            statusText.text = "Preparing…"
            recorder.start(resolveReplayOutput()) { result ->
                result.onSuccess {
                    DemoRecordingBridge.active = recorder
                    captureScopeState.value = recorder.composeCaptureScope()
                    statusText.text = "Recording"
                }.onFailure { error ->
                    statusText.text = "Start failed: ${error.message}"
                    toast(error.message ?: "start failed")
                }
            }
        }
        findViewById<Button>(R.id.btnStop).setOnClickListener {
            statusText.text = "Stopping…"
            recorder.stop { result ->
                runOnUiThread {
                    captureScopeState.value = null
                    DemoRecordingBridge.active = null
                    result.onSuccess { file ->
                        statusText.text =
                            "Stopped → ${file.file.absolutePath}\nframes=${file.frameCount}"
                    }.onFailure { error ->
                        statusText.text = "Stop failed: ${error.message}"
                    }
                }
            }
        }

        findViewById<ComposeView>(R.id.composeHost).setContent {
            val scope = captureScopeState.value
            if (scope != null) {
                ReplayComposeCaptureHost(scope) {
                    MixedComposeSection(scope = scope)
                }
            } else {
                MixedComposeSection(scope = null)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (DemoRecordingBridge.active === recorder) {
            recorder.reattach(this)
            captureScopeState.value = recorder.composeCaptureScope()
        }
    }

    override fun onDestroy() {
        if (DemoRecordingBridge.active === recorder) {
            DemoRecordingBridge.active = null
        }
        recorder.release()
        super.onDestroy()
    }

    private fun resolveReplayOutput(): ReplayOutput {
        val useExternal = intent.getBooleanExtra(EXTRA_USE_EXTERNAL_FILES, false)
        val subdir = intent.getStringExtra(EXTRA_REPLAY_SUBDIR) ?: "mixed-view-compose"
        val fileName = intent.getStringExtra(EXTRA_REPLAY_FILE_NAME) ?: "mixed-view-compose.replay"
        val root = if (useExternal) {
            getExternalFilesDir(null) ?: filesDir
        } else {
            filesDir
        }
        val dir = File(root, subdir).also { it.mkdirs() }
        return ReplayOutput(dir, fileName)
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    companion object {
        const val EXTRA_USE_EXTERNAL_FILES = "use_external_files"
        const val EXTRA_REPLAY_SUBDIR = "replay_subdir"
        const val EXTRA_REPLAY_FILE_NAME = "replay_file_name"
    }
}
