package `fun`.abbas.replay.legacy.smoke

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import `fun`.abbas.replay.recorder.api.PendingReplayRecoveryResult
import `fun`.abbas.replay.recorder.api.RecorderState
import `fun`.abbas.replay.recorder.api.ReplaySession
import `fun`.abbas.replay.recorder.api.ReplayStartResult
import `fun`.abbas.replay.recorder.api.ReplayStopResult
import `fun`.abbas.replay.recorder.api.SessionReplay
import `fun`.abbas.replay.recorder.writer.LegacyPendingFixtures
import java.io.File

/**
 * View-only API 19 smoke host.
 *
 * Automation (TV overlays break uiautomator): 
 * `adb shell am start -n .../.MainActivity --es smoke_cmd start|stop|recover|stage_valid|stage_corrupt|encrypt|status`
 * Status is also mirrored to [filesDir]/smoke_status.txt` for root/`run-as` reads.
 */
class MainActivity : Activity() {
    private lateinit var statusView: TextView
    private lateinit var pathView: TextView

    private val smokeApp: LegacySmokeApp
        get() = application as LegacySmokeApp

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        statusView = findViewById(R.id.status)
        pathView = findViewById(R.id.output_path)
        pathView.text = getString(R.string.output_path_format, smokeApp.replayDirectory.absolutePath)

        findViewById<Button>(R.id.btn_start).setOnClickListener { startRecording() }
        findViewById<Button>(R.id.btn_stop).setOnClickListener { stopRecording() }
        findViewById<Button>(R.id.btn_recover).setOnClickListener { runRecovery() }
        findViewById<Button>(R.id.btn_stage_valid_temp).setOnClickListener { stageValidPendingTemp() }
        findViewById<Button>(R.id.btn_stage_corrupt_temp).setOnClickListener { stageCorruptPendingTemp() }
        findViewById<Button>(R.id.btn_try_encrypt).setOnClickListener { tryEncryptedStart() }

        refreshStatus("Idle")
        val startup = smokeApp.lastRecoveryResults()
        if (startup.isNotEmpty()) {
            refreshStatus("Startup recovery: ${formatRecovery(startup)}")
        }
        // Defer smoke_cmd until after onResume so SessionReplay has a resumed Activity.
    }

    override fun onResume() {
        super.onResume()
        // ActivityLifecycleCallbacks.onActivityResumed runs after onResume returns;
        // delay smoke commands so SessionReplay sees a resumed Activity.
        window.decorView.postDelayed({
            handleSmokeCommand(intent)
            intent?.removeExtra(EXTRA_SMOKE_CMD)
        }, 400L)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        window.decorView.postDelayed({
            handleSmokeCommand(intent)
            intent.removeExtra(EXTRA_SMOKE_CMD)
        }, 400L)
    }

    private fun handleSmokeCommand(intent: Intent?) {
        val cmd = intent?.getStringExtra(EXTRA_SMOKE_CMD)?.trim().orEmpty()
        if (cmd.isEmpty()) return
        when (cmd) {
            "start" -> startRecording()
            "stop" -> stopRecording()
            "recover" -> runRecovery()
            "stage_valid" -> stageValidPendingTemp()
            "stage_corrupt" -> stageCorruptPendingTemp()
            "stage_bak" -> stageValidAsBak("orphan.replay.bak")
            "stage_bak_previous" -> stageValidAsBak("prev.replay.bak.previous")
            "encrypt" -> tryEncryptedStart()
            "status" -> refreshStatus(statusView.text?.toString() ?: "Idle")
            else -> refreshStatus("Unknown smoke_cmd=$cmd")
        }
    }

    private fun startRecording() {
        refreshStatus("Starting…")
        SessionReplay.start(ReplaySession(screenName = "Main")) { result ->
            when (result) {
                is ReplayStartResult.Success -> refreshStatus("Recording")
                is ReplayStartResult.Failure ->
                    refreshStatus("Start failed: ${result.error.code} ${result.error.message}")
            }
        }
    }

    private fun stopRecording() {
        refreshStatus("Stopping…")
        SessionReplay.stop { result ->
            when (result) {
                is ReplayStopResult.Success ->
                    refreshStatus("Stopped: ${result.file.file.absolutePath}")
                is ReplayStopResult.Failure ->
                    refreshStatus("Stop failed: ${result.error.code} ${result.error.message}")
            }
        }
    }

    private fun runRecovery() {
        refreshStatus("Recovering…")
        smokeApp.scheduleRecovery { results ->
            refreshStatus("Recovery: ${formatRecovery(results)}")
        }
    }

    private fun stageValidPendingTemp() {
        val metrics = resources.displayMetrics
        val temp = LegacyPendingFixtures.writeValidReplayTemp(
            directory = smokeApp.replayDirectory,
            fileName = "smoke-valid.replay",
            screenWidthPx = metrics.widthPixels,
            screenHeightPx = metrics.heightPixels,
            density = metrics.density.toDouble(),
        )
        refreshStatus(
            "Staged VALID pending: ${temp.absolutePath}",
        )
    }

    private fun stageCorruptPendingTemp() {
        val temp = LegacyPendingFixtures.writeCorruptReplayTemp(
            directory = smokeApp.replayDirectory,
            fileName = "smoke-corrupt.replay",
        )
        refreshStatus("Staged CORRUPT pending: ${temp.absolutePath}")
    }

    /** Write a valid document directly as a bak / bak.previous sibling (same app uid). */
    private fun stageValidAsBak(fileName: String) {
        val dir = smokeApp.replayDirectory
        dir.mkdirs()
        val temp = LegacyPendingFixtures.writeValidReplayTemp(
            directory = dir,
            fileName = "smoke-valid.replay",
        )
        val target = File(dir, fileName)
        if (target.exists()) target.delete()
        check(temp.renameTo(target)) { "rename ${temp.name} -> $fileName failed" }
        refreshStatus("Staged bak artifact: ${target.absolutePath}")
    }

    private fun tryEncryptedStart() {
        refreshStatus("Trying encrypted start…")
        SessionReplay.startEncrypted(
            directory = smokeApp.replayDirectory,
            fileName = "should-not-exist.replay.enc",
        ) { result ->
            when (result) {
                is ReplayStartResult.Success ->
                    refreshStatus("UNEXPECTED Success — encryption must be Unsupported")
                is ReplayStartResult.Failure ->
                    refreshStatus("Encrypted: ${result.error.code} ${result.error.message}")
            }
        }
    }

    private fun formatRecovery(results: List<PendingReplayRecoveryResult>): String {
        if (results.isEmpty()) return "none"
        return results.joinToString("; ") { result ->
            when (result) {
                is PendingReplayRecoveryResult.Recovered -> "Recovered ${result.file.name}"
                is PendingReplayRecoveryResult.Ignored ->
                    "Ignored ${result.tempFile.name} (${result.reason})"
                is PendingReplayRecoveryResult.Failed ->
                    "Failed ${result.path}: ${result.reason}"
                is PendingReplayRecoveryResult.NeedsPortableKey ->
                    "NeedsPortableKey ${result.tempFile.name}"
            }
        }
    }

    private fun refreshStatus(label: String) {
        val state = SessionReplay.state() ?: RecorderState.Idle
        val text = getString(R.string.status_format, label, state.name)
        statusView.text = text
        runCatching {
            File(filesDir, STATUS_FILE).writeText(text)
        }
    }

    companion object {
        const val EXTRA_SMOKE_CMD = "smoke_cmd"
        const val STATUS_FILE = "smoke_status.txt"
    }
}
