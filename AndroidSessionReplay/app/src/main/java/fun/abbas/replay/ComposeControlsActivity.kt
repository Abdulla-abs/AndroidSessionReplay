package `fun`.abbas.replay

import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import `fun`.abbas.replay.recorder.DefaultReplayRecorder
import `fun`.abbas.replay.recorder.DemoRecordingBridge
import `fun`.abbas.replay.recorder.api.ReplayComposeCaptureScope
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.api.ReplayRecorderConfig
import `fun`.abbas.replay.recorder.api.ReplayRecorderListener
import `fun`.abbas.replay.recorder.capture.compose.ReplayComposeCaptureHost
import java.io.File

/**
 * Demo / fixture host for Compose structured capture + privacy markers.
 */
class ComposeControlsActivity : AppCompatActivity() {
    private lateinit var recorder: DefaultReplayRecorder
    private lateinit var statusText: TextView
    private val captureScopeState = mutableStateOf<ReplayComposeCaptureScope?>(null)
    private val bumpTickState = mutableIntStateOf(0)

    private val recorderListener = ReplayRecorderListener { reason, result ->
        runOnUiThread {
            captureScopeState.value = null
            DemoRecordingBridge.active = null
            result.onSuccess { file ->
                statusText.text =
                    "Auto-stopped (${reason.name}) → ${file.file.absolutePath}"
            }.onFailure { error ->
                statusText.text = "Auto-stop failed (${reason.name}): ${error.message}"
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_compose_controls)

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
        val composeHost = findViewById<ComposeView>(R.id.composeHost)

        findViewById<Button>(R.id.btnBumpComposeText).setOnClickListener {
            bumpTickState.intValue += 1
        }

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
        findViewById<Button>(R.id.btnPause).setOnClickListener {
            recorder.pause().onSuccess { statusText.text = "Paused" }
                .onFailure { statusText.text = "Pause failed: ${it.message}" }
        }
        findViewById<Button>(R.id.btnResume).setOnClickListener {
            recorder.resume().onSuccess { statusText.text = "Recording" }
                .onFailure { statusText.text = "Resume failed: ${it.message}" }
        }
        findViewById<Button>(R.id.btnStop).setOnClickListener {
            statusText.text = "Stopping…"
            recorder.stop { result ->
                runOnUiThread {
                    captureScopeState.value = null
                    DemoRecordingBridge.active = null
                    result.onSuccess { file ->
                        statusText.text =
                            "Stopped → ${file.file.absolutePath}\n" +
                                "frames=${file.frameCount} events=${file.eventCount}"
                    }.onFailure { error ->
                        statusText.text = "Stop failed: ${error.message}"
                    }
                }
            }
        }

        composeHost.setContent {
            val scope = captureScopeState.value
            val bumpTick = bumpTickState.intValue
            val seedSecrets = intent.getBooleanExtra(EXTRA_SEED_SECRETS, false)
            var plain by remember {
                mutableStateOf(if (seedSecrets) ComposeDemoSecrets.EDIT_SECRET else "")
            }
            var password by remember {
                mutableStateOf(if (seedSecrets) ComposeDemoSecrets.PASSWORD_SECRET else "")
            }
            val listState = rememberLazyListState()
            val dynamicLabel = "${ComposeDemoSecrets.DYNAMIC_PREFIX} $bumpTick"

            if (scope != null) {
                ReplayComposeCaptureHost(scope) {
                    ComposeControlsDemo(
                        scope = scope,
                        plain = plain,
                        onPlainChange = { plain = it },
                        password = password,
                        onPasswordChange = { password = it },
                        dynamicLabel = dynamicLabel,
                        listState = listState,
                    )
                }
            } else {
                ComposeControlsDemo(
                    scope = null,
                    plain = plain,
                    onPlainChange = { plain = it },
                    password = password,
                    onPasswordChange = { password = it },
                    dynamicLabel = dynamicLabel,
                    listState = listState,
                )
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
        val subdir = intent.getStringExtra(EXTRA_REPLAY_SUBDIR) ?: "compose-controls"
        val fileName = intent.getStringExtra(EXTRA_REPLAY_FILE_NAME) ?: "compose-controls.replay"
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
        const val EXTRA_SEED_SECRETS = "seed_secrets"
    }
}
