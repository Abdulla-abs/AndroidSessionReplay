package `fun`.abbas.replay

import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import `fun`.abbas.replay.recorder.DemoReplayDestination
import `fun`.abbas.replay.recorder.DemoReplayDestinations
import `fun`.abbas.replay.recorder.api.PendingReplayRecoveryResult
import `fun`.abbas.replay.recorder.api.ReplayComposeCaptureScope
import `fun`.abbas.replay.recorder.api.ReplayFile
import `fun`.abbas.replay.recorder.api.ReplayPrivacyMode
import `fun`.abbas.replay.recorder.api.ReplayProtection
import `fun`.abbas.replay.recorder.api.ReplaySession
import `fun`.abbas.replay.recorder.api.ReplayStartResult
import `fun`.abbas.replay.recorder.api.ReplayStopResult
import `fun`.abbas.replay.recorder.api.SessionReplay
import `fun`.abbas.replay.recorder.api.setReplayPrivacy
import `fun`.abbas.replay.recorder.capture.compose.ReplayComposeCaptureHost
import java.io.File

/**
 * Mixed traditional View + ComposeView demo for fixture `mixed-view-compose`.
 * Uses process-scoped [SessionReplay]; default recording path is encrypted.
 */
class LegacyMixedViewComposeActivity : AppCompatActivity() {
    private lateinit var statusText: TextView
    private lateinit var btnExportPak: Button
    private val keySession get() = demoPortableKeySession()
    private lateinit var replayExport: DemoReplayExportHost
    private val captureScopeState = mutableStateOf<ReplayComposeCaptureScope?>(null)
    private var lastRecordingEncrypted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        replayExport = DemoReplayExportHost(this) { toast(it) }
        setContentView(R.layout.activity_legacy_mixed_view_compose)

        SessionReplay.setAutoStopListener { reason, result ->
            runOnUiThread {
                captureScopeState.value = null
                result.onSuccess { file ->
                    statusText.text = formatStopped("Auto-stopped (${reason.name})", file)
                    btnExportPak.isEnabled = lastRecordingEncrypted && keySession.hasKey()
                    replayExport.onFinished(file)
                }.onFailure { error ->
                    statusText.text = "Auto-stop failed (${reason.name}): ${error.message}"
                }
            }
        }
        SessionReplay.scheduleRecoverPending(resolveOutputDirectory()) { results ->
            runOnUiThread { reportPendingRecovery(results) }
        }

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
            SessionReplay.setScreen("MixedViewComposeActivity")
            when (destination) {
                is DemoReplayDestination.Encrypted -> {
                    lastRecordingEncrypted = true
                    SessionReplay.startEncrypted(
                        output = destination.output,
                        session = ReplaySession(
                            screenName = "MixedViewComposeActivity",
                            fileName = destination.output.fileName,
                        ),
                    ) { result ->
                        when (result) {
                            is ReplayStartResult.Success -> {
                                captureScopeState.value = SessionReplay.composeCaptureScope()
                                statusText.text = "Encrypted · Recording"
                            }
                            is ReplayStartResult.Failure -> {
                                keySession.destroy()
                                lastRecordingEncrypted = false
                                statusText.text = "Start failed: ${result.error.message}"
                                toast(result.error.message)
                            }
                        }
                    }
                }
                is DemoReplayDestination.Plaintext -> {
                    lastRecordingEncrypted = false
                    keySession.destroy()
                    SessionReplay.start(
                        output = destination.output,
                        session = ReplaySession(
                            screenName = "MixedViewComposeActivity",
                            fileName = destination.output.fileName,
                        ),
                    ) { result ->
                        when (result) {
                            is ReplayStartResult.Success -> {
                                captureScopeState.value = SessionReplay.composeCaptureScope()
                                statusText.text = "Unencrypted · Recording"
                            }
                            is ReplayStartResult.Failure -> {
                                statusText.text = "Start failed: ${result.error.message}"
                                toast(result.error.message)
                            }
                        }
                    }
                }
            }
        }
        findViewById<Button>(R.id.btnStop).setOnClickListener {
            statusText.text = "Stopping…"
            SessionReplay.stop { result ->
                captureScopeState.value = null
                when (result) {
                    is ReplayStopResult.Success -> {
                        statusText.text = formatStopped("Stopped", result.file)
                        btnExportPak.isEnabled = lastRecordingEncrypted && keySession.hasKey()
                        replayExport.onFinished(result.file)
                    }
                    is ReplayStopResult.Failure -> {
                        statusText.text = "Stop failed: ${result.error.message}"
                    }
                }
            }
        }

        findViewById<ComposeView>(R.id.composeHost).setContent {
            val scope = captureScopeState.value
            if (scope != null) {
                ReplayComposeCaptureHost(scope) {
                    LegacyMixedComposeSection(scope = scope)
                }
            } else {
                LegacyMixedComposeSection(scope = null)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        SessionReplay.setScreen("MixedViewComposeActivity")
        captureScopeState.value = SessionReplay.composeCaptureScope()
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
            defaultPlaintextFileName = "mixed-view-compose.replay.pb",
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

    private fun reportPendingRecovery(results: List<PendingReplayRecoveryResult>) {
        val needsKey = results.filterIsInstance<PendingReplayRecoveryResult.NeedsPortableKey>()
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
