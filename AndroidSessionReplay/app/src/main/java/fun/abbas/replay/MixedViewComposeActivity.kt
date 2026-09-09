package `fun`.abbas.replay

import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import `fun`.abbas.replay.recorder.DefaultReplayRecorder
import `fun`.abbas.replay.recorder.DemoRecordingBridge
import `fun`.abbas.replay.recorder.DemoReplayDestination
import `fun`.abbas.replay.recorder.DemoReplayDestinations
import `fun`.abbas.replay.recorder.api.ReplayComposeCaptureScope
import `fun`.abbas.replay.recorder.api.ReplayFile
import `fun`.abbas.replay.recorder.api.ReplayPrivacyMode
import `fun`.abbas.replay.recorder.api.ReplayProtection
import `fun`.abbas.replay.recorder.api.ReplayRecorderConfig
import `fun`.abbas.replay.recorder.api.ReplayRecorderListener
import `fun`.abbas.replay.recorder.api.setReplayPrivacy
import `fun`.abbas.replay.recorder.capture.compose.ReplayComposeCaptureHost
import `fun`.abbas.replay.recorder.writer.PendingReplayResult
import java.io.File

/**
 * Mixed traditional View + ComposeView demo for fixture `mixed-view-compose`.
 * Default recording path is encrypted; fixtures opt into plaintext via Intent extras.
 */
class MixedViewComposeActivity : AppCompatActivity() {
    private lateinit var recorder: DefaultReplayRecorder
    private lateinit var statusText: TextView
    private lateinit var btnExportPak: Button
    private val keySession get() = demoPortableKeySession()
    private lateinit var replayExport: DemoReplayExportHost
    private val captureScopeState = mutableStateOf<ReplayComposeCaptureScope?>(null)
    private var lastRecordingEncrypted = false

    private val recorderListener = ReplayRecorderListener { reason, result ->
        runOnUiThread {
            captureScopeState.value = null
            DemoRecordingBridge.active = null
            result.onSuccess { file ->
                statusText.text = formatStopped("Auto-stopped (${reason.name})", file)
                btnExportPak.isEnabled = lastRecordingEncrypted && keySession.hasKey()
                replayExport.onFinished(file)
            }.onFailure { error ->
                statusText.text = "Auto-stop failed (${reason.name}): ${error.message}"
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        replayExport = DemoReplayExportHost(this) { toast(it) }
        setContentView(R.layout.activity_mixed_view_compose)

        recorder = DefaultReplayRecorder(
            activity = this,
            config = ReplayRecorderConfig(
                sampleIntervalMs = 100L,
                fullSnapshotIntervalMs = 1_000L,
            ),
            listener = recorderListener,
        )
        recorder.scheduleRecoverPending(
            directory = resolveOutputDirectory(),
            onComplete = { results -> runOnUiThread { reportPendingRecovery(results) } },
        )

        statusText = findViewById(R.id.statusText)
        btnExportPak = findViewById(R.id.btnExportPak)
        btnExportPak.isEnabled = keySession.hasKey()
        replayExport.bind(findViewById(R.id.btnExportReplay))
        findViewById<TextView>(R.id.viewSidePublic).setReplayPrivacy(ReplayPrivacyMode.Unmask)

        btnExportPak.setOnClickListener {
            if (keySession.copyEncodedToClipboard(this)) {
                toast("PAK copied to clipboard. Paste into a safe channel now; do not leave it there.")
            } else {
                toast("No portable key available")
            }
        }

        findViewById<Button>(R.id.btnStart).setOnClickListener {
            val destination = resolveDestination()
            statusText.text = "Preparing…"
            btnExportPak.isEnabled = false
            replayExport.onRecordingStarted()
            when (destination) {
                is DemoReplayDestination.Encrypted -> {
                    lastRecordingEncrypted = true
                    recorder.startEncrypted(destination.output) { result ->
                        result.onSuccess {
                            DemoRecordingBridge.active = recorder
                            captureScopeState.value = recorder.composeCaptureScope()
                            statusText.text = "Encrypted · Recording"
                        }.onFailure { error ->
                            keySession.destroy()
                            lastRecordingEncrypted = false
                            statusText.text = "Start failed: ${error.message}"
                            toast(error.message ?: "start failed")
                        }
                    }
                }
                is DemoReplayDestination.Plaintext -> {
                    lastRecordingEncrypted = false
                    keySession.destroy()
                    recorder.start(destination.output) { result ->
                        result.onSuccess {
                            DemoRecordingBridge.active = recorder
                            captureScopeState.value = recorder.composeCaptureScope()
                            statusText.text = "Unencrypted · Recording"
                        }.onFailure { error ->
                            statusText.text = "Start failed: ${error.message}"
                            toast(error.message ?: "start failed")
                        }
                    }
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
                        statusText.text = formatStopped("Stopped", file)
                        btnExportPak.isEnabled = lastRecordingEncrypted && keySession.hasKey()
                        replayExport.onFinished(file)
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

    private fun resolveOutputDirectory(): File {
        val useExternal = intent.getBooleanExtra(EXTRA_USE_EXTERNAL_FILES, false)
        val subdir = intent.getStringExtra(EXTRA_REPLAY_SUBDIR) ?: "mixed-view-compose"
        val root = if (useExternal) {
            getExternalFilesDir(null) ?: filesDir
        } else {
            filesDir
        }
        return File(root, subdir).also { it.mkdirs() }
    }

    private fun resolveDestination(): DemoReplayDestination =
        DemoReplayDestinations.resolve(
            intent = intent,
            directory = resolveOutputDirectory(),
            defaultEncryptedFileName = "mixed-view-compose.replay.enc",
            defaultPlaintextFileName = "mixed-view-compose.replay",
            keySession = keySession,
            fileNameExtra = EXTRA_REPLAY_FILE_NAME,
        )

    private fun formatStopped(prefix: String, file: ReplayFile): String {
        val protection = when (file.protection) {
            ReplayProtection.EncryptedPortable -> "Encrypted"
            ReplayProtection.Plaintext -> "Unencrypted"
        }
        return "$prefix · $protection → ${file.file.absolutePath}\nframes=${file.frameCount}"
    }

    private fun reportPendingRecovery(results: List<PendingReplayResult>) {
        val needsKey = results.filterIsInstance<PendingReplayResult.NeedsPortableKey>()
        if (needsKey.isEmpty()) return
        statusText.text =
            "NeedsPortableKey: ${needsKey.size} encrypted pending file(s) — no plaintext fallback"
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    companion object {
        const val EXTRA_USE_EXTERNAL_FILES = "use_external_files"
        const val EXTRA_REPLAY_SUBDIR = "replay_subdir"
        const val EXTRA_REPLAY_FILE_NAME = "replay_file_name"
        const val EXTRA_PLAINTEXT_RECORDING = DemoReplayDestinations.EXTRA_PLAINTEXT_RECORDING
    }
}
