package `fun`.abbas.replay

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import `fun`.abbas.replay.recorder.DefaultReplayRecorder
import `fun`.abbas.replay.recorder.DemoRecordingBridge
import `fun`.abbas.replay.recorder.DemoReplayDestination
import `fun`.abbas.replay.recorder.DemoReplayDestinations
import `fun`.abbas.replay.recorder.api.RecordingStopReason
import `fun`.abbas.replay.recorder.api.ReplayFile
import `fun`.abbas.replay.recorder.api.ReplayPrivacy
import `fun`.abbas.replay.recorder.api.ReplayPrivacyMode
import `fun`.abbas.replay.recorder.api.ReplayProtection
import `fun`.abbas.replay.recorder.api.ReplayRecorderConfig
import `fun`.abbas.replay.recorder.api.ReplayRecorderListener
import `fun`.abbas.replay.recorder.api.setReplayPrivacy
import `fun`.abbas.replay.recorder.writer.PendingReplayResult
import java.io.File

class MainActivity : AppCompatActivity() {
    private lateinit var recorder: DefaultReplayRecorder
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

    private val recorderListener = ReplayRecorderListener { reason, result ->
        runOnUiThread {
            autoTickEnabled = false
            mainHandler.removeCallbacks(autoTickRunnable)
            DemoRecordingBridge.active = null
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        replayExport = DemoReplayExportHost(this) { toast(it) }
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        autoTickOnStart = intent.getBooleanExtra(EXTRA_AUTO_TICK, true)

        recorder = DefaultReplayRecorder(
            activity = this,
            config = ReplayRecorderConfig(
                sampleIntervalMs = 100L,
                fullSnapshotIntervalMs = 1_000L,
            ),
            listener = recorderListener,
        )
        val recoveryDir = resolveOutputDirectory()
        recorder.scheduleRecoverPending(
            directory = recoveryDir,
            onComplete = { results ->
                runOnUiThread { reportPendingRecovery(results) }
            },
        )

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
        // Ensure API surface is referenced for Java-callers sample path as well.
        ReplayPrivacy.set(findViewById(R.id.demoImage), ReplayPrivacyMode.Default)

        demoList.layoutManager = LinearLayoutManager(this)
        demoList.adapter = DemoAdapter((1..40).map { "Item $it" })

        btnBumpText.setOnClickListener {
            tick += 1
            dynamicText.text = "Dynamic text: $tick"
        }

        btnOpenDetail.setOnClickListener {
            startActivity(android.content.Intent(this, DetailActivity::class.java))
        }
        findViewById<Button>(R.id.btnOpenComposeControls).setOnClickListener {
            startActivity(android.content.Intent(this, ComposeControlsActivity::class.java))
        }
        findViewById<Button>(R.id.btnOpenMixedViewCompose).setOnClickListener {
            startActivity(android.content.Intent(this, MixedViewComposeActivity::class.java))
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
            when (destination) {
                is DemoReplayDestination.Encrypted -> {
                    lastRecordingEncrypted = true
                    recorder.startEncrypted(destination.output) { result ->
                        result.onSuccess {
                            DemoRecordingBridge.active = recorder
                            if (autoTickOnStart) {
                                autoTickEnabled = true
                                mainHandler.removeCallbacks(autoTickRunnable)
                                mainHandler.post(autoTickRunnable)
                            }
                            statusText.text =
                                "Encrypted · Recording → ${destination.output.finalFile.absolutePath}"
                        }.onFailure {
                            keySession.destroy()
                            lastRecordingEncrypted = false
                            toast(it.message ?: "start failed")
                            statusText.text = "Start failed: ${it.message}"
                        }
                    }
                }
                is DemoReplayDestination.Plaintext -> {
                    lastRecordingEncrypted = false
                    keySession.destroy()
                    recorder.start(destination.output) { result ->
                        result.onSuccess {
                            DemoRecordingBridge.active = recorder
                            if (autoTickOnStart) {
                                autoTickEnabled = true
                                mainHandler.removeCallbacks(autoTickRunnable)
                                mainHandler.post(autoTickRunnable)
                            }
                            statusText.text =
                                "Unencrypted · Recording → ${destination.output.finalFile.absolutePath}"
                        }.onFailure {
                            toast(it.message ?: "start failed")
                            statusText.text = "Start failed: ${it.message}"
                        }
                    }
                }
            }
        }

        btnPause.setOnClickListener {
            recorder.pause()
                .onSuccess {
                    autoTickEnabled = false
                    statusText.text = if (lastRecordingEncrypted) "Encrypted · Paused" else "Paused"
                }
                .onFailure { toast(it.message ?: "pause failed") }
        }

        btnResume.setOnClickListener {
            recorder.resume()
                .onSuccess {
                    autoTickEnabled = true
                    mainHandler.removeCallbacks(autoTickRunnable)
                    mainHandler.post(autoTickRunnable)
                    statusText.text =
                        if (lastRecordingEncrypted) "Encrypted · Recording (resumed)" else "Recording (resumed)"
                }
                .onFailure { toast(it.message ?: "resume failed") }
        }

        btnStop.setOnClickListener {
            autoTickEnabled = false
            mainHandler.removeCallbacks(autoTickRunnable)
            statusText.text = "Stopping…"
            recorder.stop { result ->
                runOnUiThread {
                    DemoRecordingBridge.active = null
                    result.onSuccess { file ->
                        statusText.text = formatStopped("Stopped", file)
                        btnExportPak.isEnabled = lastRecordingEncrypted && keySession.hasKey()
                        replayExport.onFinished(file)
                        toast("Saved ${file.file.name}")
                    }.onFailure { error ->
                        statusText.text = "Stop failed: ${error.message}"
                        toast(error.message ?: "stop failed")
                    }
                }
            }.onFailure { error ->
                statusText.text = "Stop rejected: ${error.message}"
                toast(error.message ?: "stop rejected")
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::recorder.isInitialized && DemoRecordingBridge.active === recorder) {
            recorder.reattach(this)
        }
    }

    override fun onDestroy() {
        autoTickEnabled = false
        mainHandler.removeCallbacks(autoTickRunnable)
        if (DemoRecordingBridge.active === recorder) {
            DemoRecordingBridge.active = null
        }
        if (::recorder.isInitialized) {
            recorder.release()
        }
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
            defaultPlaintextFileName = "demo-session.replay",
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

    private fun reportPendingRecovery(results: List<PendingReplayResult>) {
        val needsKey = results.filterIsInstance<PendingReplayResult.NeedsPortableKey>()
        if (needsKey.isEmpty()) return
        statusText.text =
            "NeedsPortableKey: ${needsKey.size} encrypted pending file(s) — no plaintext fallback"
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
