package `fun`.abbas.replay

import android.widget.Button
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import `fun`.abbas.replay.recorder.DemoReplayArtifacts
import `fun`.abbas.replay.recorder.DemoReplayFileExport
import `fun`.abbas.replay.recorder.api.ReplayFile
import java.io.File

/**
 * Wires Demo "Export replay file" (Save as… / Share…) without bundling PAK.
 * Register on the Activity before it reaches STARTED.
 */
class DemoReplayExportHost(
    private val activity: ComponentActivity,
    private val artifacts: DemoReplayArtifacts = activity.demoReplayArtifacts(),
    private val onMessage: (String) -> Unit,
) {
    private var exportButton: Button? = null

    private val saveAsLauncher = activity.registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val file = artifacts.lastFinishedFile
        if (file == null || !file.isFile) {
            onMessage("No replay file to export")
            return@registerForActivityResult
        }
        runCatching { DemoReplayFileExport.copyToUri(activity, file, uri) }
            .onSuccess { onMessage("Saved ${file.name}") }
            .onFailure { onMessage(it.message ?: "export failed") }
    }

    fun bind(button: Button) {
        exportButton = button
        refreshEnabled()
        button.setOnClickListener { showChooser() }
    }

    fun onRecordingStarted() {
        artifacts.clear()
        refreshEnabled()
    }

    fun onFinished(file: ReplayFile) {
        onFinished(file.file)
    }

    fun onFinished(file: File) {
        artifacts.remember(file)
        refreshEnabled()
    }

    fun refreshEnabled() {
        val ok = artifacts.lastFinishedFile?.isFile == true
        exportButton?.isEnabled = ok
    }

    private fun showChooser() {
        val file = artifacts.lastFinishedFile
        if (file == null || !file.isFile) {
            onMessage("No replay file yet — stop a recording first")
            return
        }
        AlertDialog.Builder(activity)
            .setTitle("Export replay file")
            .setItems(arrayOf("Save as…", "Share…")) { _, which ->
                when (which) {
                    0 -> saveAsLauncher.launch(file.name)
                    1 -> runCatching { DemoReplayFileExport.share(activity, file) }
                        .onFailure { onMessage(it.message ?: "share failed") }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
