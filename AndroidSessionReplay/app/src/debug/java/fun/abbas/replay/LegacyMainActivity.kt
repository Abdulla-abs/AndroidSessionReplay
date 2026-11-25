// Historical recorder fixture host. Debug only; never used by the VSC3 launcher.
package `fun`.abbas.replay

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.PopupWindow
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import `fun`.abbas.replay.recorder.DemoReplayDestination
import `fun`.abbas.replay.recorder.DemoReplayDestinations
import `fun`.abbas.replay.recorder.api.PendingReplayRecoveryResult
import `fun`.abbas.replay.recorder.api.RecordingStopReason
import `fun`.abbas.replay.recorder.api.ReplayFile
import `fun`.abbas.replay.recorder.api.ReplayPrivacy
import `fun`.abbas.replay.recorder.api.ReplayPrivacyMode
import `fun`.abbas.replay.recorder.api.ReplayProtection
import `fun`.abbas.replay.recorder.api.RecorderState
import `fun`.abbas.replay.recorder.api.ReplaySession
import `fun`.abbas.replay.recorder.api.ReplayStartResult
import `fun`.abbas.replay.recorder.api.ReplayStopResult
import `fun`.abbas.replay.recorder.api.ReplayWindowBinding
import `fun`.abbas.replay.recorder.api.SessionReplay
import `fun`.abbas.replay.recorder.api.setReplayPrivacy
import java.io.File

class LegacyMainActivity : AppCompatActivity() {
    private lateinit var statusText: TextView
    private lateinit var dynamicText: TextView
    private lateinit var btnExportPak: Button
    private val keySession get() = demoPortableKeySession()
    private lateinit var replayExport: DemoReplayExportHost
    private val mainHandler = Handler(Looper.getMainLooper())
    private var tick = 0
    private var autoTickEnabled = false
    /** When false, Start only records intentional UI changes (stable fixtures). */
    private var autoTickOnStart = true
    private var lastRecordingEncrypted = false

    private val autoTickRunnable = object : Runnable {
        override fun run() {
            if (!autoTickEnabled) return
            tick += 1
            dynamicText.text = "Dynamic text: $tick"
            mainHandler.postDelayed(this, 750L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        replayExport = DemoReplayExportHost(this) { toast(it) }
        enableEdgeToEdge()
        setContentView(R.layout.activity_legacy_main)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        autoTickOnStart = intent.getBooleanExtra(EXTRA_AUTO_TICK, true)

        SessionReplay.scheduleRecoverPending(resolveOutputDirectory()) { results ->
            runOnUiThread { reportPendingRecovery(results) }
        }

        statusText = findViewById(R.id.statusText)
        dynamicText = findViewById(R.id.dynamicText)
        val btnStart = findViewById<Button>(R.id.btnStart)
        val btnPause = findViewById<Button>(R.id.btnPause)
        val btnResume = findViewById<Button>(R.id.btnResume)
        val btnStop = findViewById<Button>(R.id.btnStop)
        btnExportPak = findViewById(R.id.btnExportPak)
        btnExportPak.isEnabled = keySession.hasKey()
        replayExport.bind(findViewById(R.id.btnExportReplay))
        val btnBumpText = findViewById<Button>(R.id.btnBumpText)
        val btnOpenDetail = findViewById<Button>(R.id.btnOpenDetail)
        val demoList = findViewById<RecyclerView>(R.id.demoList)

        findViewById<View>(R.id.privacyMaskCard).setReplayPrivacy(ReplayPrivacyMode.Mask)
        findViewById<View>(R.id.privacyUnmaskAlias).setReplayPrivacy(ReplayPrivacyMode.Unmask)
        findViewById<View>(R.id.privacyBlockCard).setReplayPrivacy(ReplayPrivacyMode.Block)
        ReplayPrivacy.set(findViewById(R.id.demoImage), ReplayPrivacyMode.Default)

        demoList.layoutManager = LinearLayoutManager(this)
        demoList.adapter = DemoAdapter((1..40).map { "Item $it" })

        btnBumpText.setOnClickListener {
            tick += 1
            dynamicText.text = "Dynamic text: $tick"
        }

        findViewById<Button>(R.id.btnOpenGlideReplay).setOnClickListener {
            when (SessionReplay.state()) {
                null, RecorderState.Idle, RecorderState.Stopped ->
                    startActivity(android.content.Intent(this, GlideReplayActivity::class.java))
                else -> toast(getString(R.string.glide_replay_finish_current))
            }
        }
        btnOpenDetail.setOnClickListener {
            startActivity(android.content.Intent(this, LegacyDetailActivity::class.java))
        }
        findViewById<Button>(R.id.btnOpenComposeControls).setOnClickListener {
            startActivity(android.content.Intent(this, LegacyComposeControlsActivity::class.java))
        }
        findViewById<Button>(R.id.btnOpenMixedViewCompose).setOnClickListener {
            startActivity(android.content.Intent(this, LegacyMixedViewComposeActivity::class.java))
        }
        findViewById<Button>(R.id.btnShowDialog).setOnClickListener {
            showTestDialog()
        }
        findViewById<Button>(R.id.btnShowPopup).setOnClickListener { anchor ->
            showTestPopup(anchor)
        }

        btnExportPak.setOnClickListener {
            if (keySession.copyEncodedToClipboard(this)) {
                toast("PAK copied to clipboard. Paste into a safe channel now; do not leave it there.")
            } else {
                toast("No portable key available")
            }
        }

        btnStart.setOnClickListener {
            val destination = resolveDestination()
            statusText.text = "Preparing…"
            btnExportPak.isEnabled = false
            replayExport.onRecordingStarted()
            SessionReplay.setScreen("MainActivity")
            when (destination) {
                is DemoReplayDestination.Encrypted -> {
                    lastRecordingEncrypted = true
                    SessionReplay.startEncrypted(
                        output = destination.output,
                        session = ReplaySession(
                            screenName = "MainActivity",
                            fileName = destination.output.fileName,
                        ),
                    ) { result ->
                        when (result) {
                            is ReplayStartResult.Success -> {
                                if (autoTickOnStart) {
                                    autoTickEnabled = true
                                    mainHandler.removeCallbacks(autoTickRunnable)
                                    mainHandler.post(autoTickRunnable)
                                }
                                statusText.text =
                                    "Encrypted · Recording → ${destination.output.finalFile.absolutePath}"
                            }
                            is ReplayStartResult.Failure -> {
                                keySession.destroy()
                                lastRecordingEncrypted = false
                                toast(result.error.message)
                                statusText.text = "Start failed: ${result.error.message}"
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
                            screenName = "MainActivity",
                            fileName = destination.output.fileName,
                        ),
                    ) { result ->
                        when (result) {
                            is ReplayStartResult.Success -> {
                                if (autoTickOnStart) {
                                    autoTickEnabled = true
                                    mainHandler.removeCallbacks(autoTickRunnable)
                                    mainHandler.post(autoTickRunnable)
                                }
                                statusText.text =
                                    "Unencrypted · Recording → ${destination.output.finalFile.absolutePath}"
                            }
                            is ReplayStartResult.Failure -> {
                                toast(result.error.message)
                                statusText.text = "Start failed: ${result.error.message}"
                            }
                        }
                    }
                }
            }
        }

        btnPause.setOnClickListener {
            val error = SessionReplay.pause()
            if (error == null) {
                autoTickEnabled = false
                statusText.text = if (lastRecordingEncrypted) "Encrypted · Paused" else "Paused"
            } else {
                toast(error.message)
            }
        }

        btnResume.setOnClickListener {
            val error = SessionReplay.resume()
            if (error == null) {
                autoTickEnabled = true
                mainHandler.removeCallbacks(autoTickRunnable)
                mainHandler.post(autoTickRunnable)
                statusText.text =
                    if (lastRecordingEncrypted) "Encrypted · Recording (resumed)" else "Recording (resumed)"
            } else {
                toast(error.message)
            }
        }

        btnStop.setOnClickListener {
            autoTickEnabled = false
            mainHandler.removeCallbacks(autoTickRunnable)
            statusText.text = "Stopping…"
            SessionReplay.stop { result ->
                when (result) {
                    is ReplayStopResult.Success -> {
                        statusText.text = formatStopped("Stopped", result.file)
                        btnExportPak.isEnabled = lastRecordingEncrypted && keySession.hasKey()
                        replayExport.onFinished(result.file)
                        toast("Saved ${result.file.file.name}")
                    }
                    is ReplayStopResult.Failure -> {
                        statusText.text = "Stop failed: ${result.error.message}"
                        toast(result.error.message)
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        SessionReplay.setAutoStopListener { reason, result ->
            runOnUiThread {
                autoTickEnabled = false
                mainHandler.removeCallbacks(autoTickRunnable)
                result.onSuccess { file ->
                    statusText.text = formatStopped("Auto-stopped (${reasonLabel(reason)})", file)
                    btnExportPak.isEnabled = lastRecordingEncrypted && keySession.hasKey()
                    replayExport.onFinished(file)
                    toast("Auto-stopped: ${reasonLabel(reason)}")
                }.onFailure { error ->
                    statusText.text = "Auto-stop failed (${reasonLabel(reason)}): ${error.message}"
                    toast(error.message ?: "auto-stop failed")
                }
            }
        }
        SessionReplay.setScreen("MainActivity")
    }

    override fun onDestroy() {
        autoTickEnabled = false
        mainHandler.removeCallbacks(autoTickRunnable)
        // Process-scoped SessionReplay owns the recorder; do not release on Activity destroy.
        super.onDestroy()
    }

    private fun resolveOutputDirectory(): File {
        val subdir = intent.getStringExtra(EXTRA_REPLAY_SUBDIR) ?: "replays"
        val useExternal = intent.getBooleanExtra(EXTRA_USE_EXTERNAL_FILES, false)
        val base = if (useExternal) {
            getExternalFilesDir(null) ?: cacheDir
        } else {
            cacheDir
        }
        return File(base, subdir).also { it.mkdirs() }
    }

    private fun resolveDestination(): DemoReplayDestination =
        DemoReplayDestinations.resolve(
            intent = intent,
            directory = resolveOutputDirectory(),
            defaultEncryptedFileName = "demo-session.replay.enc",
            defaultPlaintextFileName = "demo-session.replay.pb",
            keySession = keySession,
            fileNameExtra = EXTRA_REPLAY_FILE_NAME,
        )

    private fun formatStopped(prefix: String, file: ReplayFile): String {
        val protection = when (file.protection) {
            ReplayProtection.EncryptedPortable -> "Encrypted"
            ReplayProtection.Plaintext -> "Unencrypted"
        }
        return buildString {
            append(prefix)
            append(" · ")
            append(protection)
            append(" → ")
            append(file.file.absolutePath)
            append("\nframes=")
            append(file.frameCount)
            append(" events=")
            append(file.eventCount)
            append(" dropped=")
            append(file.droppedSampleCount)
            if (file.protection == ReplayProtection.EncryptedPortable) {
                append("\nExport replay file + PAK separately for Desktop Player.")
            } else {
                append("\nUse Export replay file to copy out of app storage.")
            }
        }
    }

    private fun reportPendingRecovery(results: List<PendingReplayRecoveryResult>) {
        val needsKey = results.filterIsInstance<PendingReplayRecoveryResult.NeedsPortableKey>()
        if (needsKey.isEmpty()) return
        statusText.text =
            "NeedsPortableKey: ${needsKey.size} encrypted pending file(s) — no plaintext fallback"
    }

    private fun showTestDialog() {
        var binding: ReplayWindowBinding? = null
        val dialog = AlertDialog.Builder(this)
            .setTitle("Confirm Dialog")
            .setMessage("Dialog window for multi-window replay capture.")
            .setPositiveButton("OK", null)
            .setNegativeButton("Cancel", null)
            .create()
        dialog.setOnDismissListener {
            binding?.detach()
            binding = null
        }
        dialog.show()
        binding = SessionReplay.attachDialog(dialog, "ConfirmDialog")
        if (binding == null) {
            toast("Dialog attach skipped (not recording?)")
        }
    }

    private fun showTestPopup(anchor: View) {
        val density = resources.displayMetrics.density
        val content = FrameLayout(this).apply {
            setBackgroundColor(0xE0333333.toInt())
            setPadding(
                (16 * density).toInt(),
                (12 * density).toInt(),
                (16 * density).toInt(),
                (12 * density).toInt(),
            )
            addView(
                TextView(this@LegacyMainActivity).apply {
                    text = "Popup window content"
                    setTextColor(Color.WHITE)
                    textSize = 16f
                },
            )
        }
        val popup = PopupWindow(
            content,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            true,
        ).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            elevation = 8f * density
            isOutsideTouchable = true
        }
        var binding: ReplayWindowBinding? = null
        popup.setOnDismissListener {
            binding?.detach()
            binding = null
        }
        popup.showAsDropDown(anchor, 0, (4 * density).toInt(), Gravity.START)
        binding = SessionReplay.attachPopup(popup, "ActionPopup", captureTouches = true)
        if (binding == null) {
            toast("Popup attach skipped (not recording?)")
        }
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun reasonLabel(reason: RecordingStopReason): String = when (reason) {
        RecordingStopReason.UserRequested -> "user"
        RecordingStopReason.DurationLimit -> "duration"
        RecordingStopReason.FileSizeLimit -> "file size"
        RecordingStopReason.LowDiskSpace -> "low disk"
    }

    companion object {
        const val EXTRA_REPLAY_FILE_NAME = "replay_file_name"
        const val EXTRA_REPLAY_SUBDIR = "replay_subdir"
        const val EXTRA_USE_EXTERNAL_FILES = "use_external_files"
        const val EXTRA_AUTO_TICK = "auto_tick"
        const val EXTRA_PLAINTEXT_RECORDING = DemoReplayDestinations.EXTRA_PLAINTEXT_RECORDING
    }

    private class DemoAdapter(
        private val items: List<String>,
    ) : RecyclerView.Adapter<DemoAdapter.Holder>() {
        class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val text: TextView = view.findViewById(android.R.id.text1)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val view = LayoutInflater.from(parent.context)
                .inflate(android.R.layout.simple_list_item_1, parent, false)
            return Holder(view)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            holder.text.text = items[position]
        }

        override fun getItemCount(): Int = items.size
    }
}
