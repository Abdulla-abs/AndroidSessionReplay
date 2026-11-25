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
import `fun`.abbas.replay.recorder.DemoReplayDestination
import `fun`.abbas.replay.recorder.DemoReplayDestinations
import `fun`.abbas.replay.recorder.api.PendingReplayRecoveryResult
import `fun`.abbas.replay.recorder.api.ReplayComposeCaptureScope
import `fun`.abbas.replay.recorder.api.ReplayFile
import `fun`.abbas.replay.recorder.api.ReplayProtection
import `fun`.abbas.replay.recorder.api.ReplaySession
import `fun`.abbas.replay.recorder.api.ReplayStartResult
import `fun`.abbas.replay.recorder.api.ReplayStopResult
import `fun`.abbas.replay.recorder.api.SessionReplay
import `fun`.abbas.replay.recorder.capture.compose.ReplayComposeCaptureHost
import java.io.File

/**
 * Demo / fixture host for Compose structured capture + privacy markers.
 * Uses process-scoped [SessionReplay]; default recording path is encrypted.
 */
class LegacyComposeControlsActivity : AppCompatActivity() {
    private lateinit var statusText: TextView
    private lateinit var btnExportPak: Button
    private val keySession get() = demoPortableKeySession()
    private lateinit var replayExport: DemoReplayExportHost
    private val captureScopeState = mutableStateOf<ReplayComposeCaptureScope?>(null)
    private val bumpTickState = mutableIntStateOf(0)
    private var lastRecordingEncrypted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        replayExport = DemoReplayExportHost(this) { toast(it) }
        setContentView(R.layout.activity_legacy_compose_controls)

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
        val composeHost = findViewById<ComposeView>(R.id.composeHost)

        findViewById<Button>(R.id.btnBumpComposeText).setOnClickListener {
            bumpTickState.intValue += 1
        }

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
            SessionReplay.setScreen("ComposeControlsActivity")
            when (destination) {
                is DemoReplayDestination.Encrypted -> {
                    lastRecordingEncrypted = true
                    SessionReplay.startEncrypted(
                        output = destination.output,
                        session = ReplaySession(
                            screenName = "ComposeControlsActivity",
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
                            screenName = "ComposeControlsActivity",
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
        findViewById<Button>(R.id.btnPause).setOnClickListener {
            val error = SessionReplay.pause()
            if (error == null) {
                statusText.text = if (lastRecordingEncrypted) "Encrypted · Paused" else "Paused"
            } else {
                statusText.text = "Pause failed: ${error.message}"
            }
        }
        findViewById<Button>(R.id.btnResume).setOnClickListener {
            val error = SessionReplay.resume()
            if (error == null) {
                statusText.text =
                    if (lastRecordingEncrypted) "Encrypted · Recording" else "Recording"
            } else {
                statusText.text = "Resume failed: ${error.message}"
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
                    LegacyComposeControlsDemo(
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
                LegacyComposeControlsDemo(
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
        SessionReplay.setScreen("ComposeControlsActivity")
        captureScopeState.value = SessionReplay.composeCaptureScope()
    }

    companion object {
        const val EXTRA_USE_EXTERNAL_FILES = "use_external_files"
        const val EXTRA_REPLAY_SUBDIR = "replay_subdir"
        const val EXTRA_REPLAY_FILE_NAME = "replay_file_name"
        const val EXTRA_SEED_SECRETS = "seed_secrets"
        const val EXTRA_PLAINTEXT_RECORDING = DemoReplayDestinations.EXTRA_PLAINTEXT_RECORDING
    }

    private fun resolveOutputDirectory(): File {
        val useExternal = intent.getBooleanExtra(EXTRA_USE_EXTERNAL_FILES, false)
        val subdir = intent.getStringExtra(EXTRA_REPLAY_SUBDIR) ?: "compose-controls"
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
            defaultEncryptedFileName = "compose-controls.replay.enc",
            defaultPlaintextFileName = "compose-controls.replay.pb",
            keySession = keySession,
            fileNameExtra = EXTRA_REPLAY_FILE_NAME,
        )

    private fun formatStopped(prefix: String, file: ReplayFile): String {
        val protection = when (file.protection) {
            ReplayProtection.EncryptedPortable -> "Encrypted"
            ReplayProtection.Plaintext -> "Unencrypted"
        }
        return "$prefix · $protection → ${file.file.absolutePath}\n" +
            "frames=${file.frameCount} events=${file.eventCount}"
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
}
