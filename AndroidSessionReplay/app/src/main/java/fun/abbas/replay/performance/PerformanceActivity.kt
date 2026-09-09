package `fun`.abbas.replay.performance

import android.os.Bundle
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import `fun`.abbas.replay.R
import `fun`.abbas.replay.demoPortableKeySession
import `fun`.abbas.replay.recorder.DefaultReplayRecorder
import `fun`.abbas.replay.recorder.DemoReplayDestination
import `fun`.abbas.replay.recorder.DemoReplayDestinations
import `fun`.abbas.replay.recorder.api.ReplayProtection
import `fun`.abbas.replay.recorder.api.ReplayRecorderConfig
import `fun`.abbas.replay.recorder.api.ReplayRecorderListener
import java.io.File

/**
 * Performance-only Activity with seeded, configurable View load and churn.
 * Default recording is encrypted; instrumented perf profiles pass `*.replay` for plaintext.
 */
class PerformanceActivity : AppCompatActivity() {
    private lateinit var recorder: DefaultReplayRecorder
    private lateinit var statusText: TextView
    private lateinit var configText: TextView
    private lateinit var pageController: PerformancePageController
    private lateinit var pageConfig: PerformancePageConfig
    private lateinit var recorderConfig: ReplayRecorderConfig
    private val keySession get() = demoPortableKeySession()

    private val recorderListener = ReplayRecorderListener { reason, result ->
        runOnUiThread {
            pageController.stopChurn()
            result.onSuccess { file ->
                val protection = when (file.protection) {
                    ReplayProtection.EncryptedPortable -> "Encrypted"
                    ReplayProtection.Plaintext -> "Unencrypted"
                }
                statusText.text =
                    "Auto-stopped (${reason.name}) · $protection frames=${file.frameCount} " +
                        "events=${file.eventCount} path=${file.file.name}"
                toast("Auto-stopped: ${reason.name}")
            }.onFailure { error ->
                statusText.text = "Auto-stop failed (${reason.name}): ${error.message}"
                toast(error.message ?: "auto-stop failed")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_performance)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.perfRoot)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        pageConfig = resolvePageConfig()
        recorderConfig = resolveRecorderConfig()
        recorder = DefaultReplayRecorder(
            activity = this,
            config = recorderConfig,
            listener = recorderListener,
        )
        recorder.scheduleRecoverPending(resolveOutputDirectory())

        statusText = findViewById(R.id.perfStatus)
        configText = findViewById(R.id.perfConfig)
        val host = findViewById<FrameLayout>(R.id.perfContentHost)
        pageController = PerformancePageController(this, host, pageConfig)
        val nodeEstimate = pageController.build()
        configText.text = buildConfigLabel(nodeEstimate)

        findViewById<Button>(R.id.perfStart).setOnClickListener { startRecording() }
        findViewById<Button>(R.id.perfStop).setOnClickListener { stopRecording() }

        if (intent.getBooleanExtra(EXTRA_AUTO_START, false)) {
            host.post { startRecording() }
        }
    }

    override fun onDestroy() {
        pageController.stopChurn()
        if (this::recorder.isInitialized) {
            recorder.release()
        }
        super.onDestroy()
    }

    fun pageControllerOrNull(): PerformancePageController? =
        if (this::pageController.isInitialized) pageController else null

    fun recorderOrNull(): DefaultReplayRecorder? =
        if (this::recorder.isInitialized) recorder else null

    fun pageConfigOrNull(): PerformancePageConfig? =
        if (this::pageConfig.isInitialized) pageConfig else null

    fun recorderConfigOrNull(): ReplayRecorderConfig? =
        if (this::recorderConfig.isInitialized) recorderConfig else null

    private fun startRecording() {
        val destination = resolveDestination()
        statusText.text = "Preparing…"
        when (destination) {
            is DemoReplayDestination.Encrypted -> {
                recorder.startEncrypted(destination.output) { result ->
                    result.onSuccess {
                        pageController.startChurn()
                        statusText.text =
                            "Encrypted · Recording → ${destination.output.finalFile.name}"
                    }.onFailure {
                        keySession.destroy()
                        toast(it.message ?: "start failed")
                        statusText.text = "Start failed: ${it.message}"
                    }
                }
            }
            is DemoReplayDestination.Plaintext -> {
                keySession.destroy()
                recorder.start(destination.output) { result ->
                    result.onSuccess {
                        pageController.startChurn()
                        statusText.text =
                            "Unencrypted · Recording → ${destination.output.finalFile.name}"
                    }.onFailure {
                        toast(it.message ?: "start failed")
                        statusText.text = "Start failed: ${it.message}"
                    }
                }
            }
        }
    }

    private fun stopRecording() {
        pageController.stopChurn()
        statusText.text = "Stopping…"
        recorder.stop { result ->
            runOnUiThread {
                result.onSuccess { file ->
                    val perf = file.performance
                    val protection = when (file.protection) {
                        ReplayProtection.EncryptedPortable -> "Encrypted"
                        ReplayProtection.Plaintext -> "Unencrypted"
                    }
                    statusText.text =
                        "Stopped · $protection frames=${file.frameCount} events=${file.eventCount} " +
                            "dropped=${file.droppedSampleCount}\n" +
                            "captureP95=${perf?.capture?.p95Ms} preDrawP95=${perf?.preDraw?.p95Ms} " +
                            "queuePeak=${perf?.queuePeak} finalizeMs=${perf?.finalizeTimeMs}"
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

    private fun resolvePageConfig(): PerformancePageConfig {
        val profile = intent.getStringExtra(EXTRA_PROFILE) ?: "medium"
        val seed = intent.getLongExtra(EXTRA_SEED, 42L)
        val base = PerformancePageConfig.forProfile(profile, seed)
        val churnMs = intent.getLongExtra(EXTRA_CHURN_INTERVAL_MS, -1L)
        return if (churnMs > 0L) base.copy(churnIntervalMs = churnMs) else base
    }

    private fun resolveRecorderConfig(): ReplayRecorderConfig {
        return ReplayRecorderConfig(
            sampleIntervalMs = intent.getLongExtra(EXTRA_SAMPLE_INTERVAL_MS, 100L),
            fullSnapshotIntervalMs = intent.getLongExtra(EXTRA_FULL_SNAPSHOT_INTERVAL_MS, 1_000L),
            maxDurationMs = intent.getLongExtra(EXTRA_MAX_DURATION_MS, 20 * 60_000L),
            maxFileBytes = intent.getLongExtra(EXTRA_MAX_FILE_BYTES, 32L * 1024L * 1024L),
            queueCapacity = intent.getIntExtra(EXTRA_QUEUE_CAPACITY, 32),
        )
    }

    private fun resolveOutputDirectory(): File {
        val subdir = intent.getStringExtra(EXTRA_REPLAY_SUBDIR) ?: "perf-replays"
        val base = if (intent.getBooleanExtra(EXTRA_USE_EXTERNAL_FILES, false)) {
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
            defaultEncryptedFileName = "perf-session.replay.enc",
            defaultPlaintextFileName = "perf-session.replay",
            keySession = keySession,
            fileNameExtra = EXTRA_REPLAY_FILE_NAME,
        )

    private fun buildConfigLabel(nodeEstimate: Int): String {
        return "profile=${pageConfig.profile} seed=${pageConfig.seed} " +
            "nodes~$nodeEstimate churn=${pageConfig.churnIntervalMs}ms " +
            "sample=${recorderConfig.sampleIntervalMs} full=${recorderConfig.fullSnapshotIntervalMs} " +
            "queue=${recorderConfig.queueCapacity}"
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    companion object {
        const val EXTRA_PROFILE = "perf_profile"
        const val EXTRA_SEED = "perf_seed"
        const val EXTRA_CHURN_INTERVAL_MS = "perf_churn_interval_ms"
        const val EXTRA_SAMPLE_INTERVAL_MS = "perf_sample_interval_ms"
        const val EXTRA_FULL_SNAPSHOT_INTERVAL_MS = "perf_full_snapshot_interval_ms"
        const val EXTRA_MAX_DURATION_MS = "perf_max_duration_ms"
        const val EXTRA_MAX_FILE_BYTES = "perf_max_file_bytes"
        const val EXTRA_QUEUE_CAPACITY = "perf_queue_capacity"
        const val EXTRA_REPLAY_FILE_NAME = "perf_replay_file_name"
        const val EXTRA_REPLAY_SUBDIR = "perf_replay_subdir"
        const val EXTRA_USE_EXTERNAL_FILES = "perf_use_external_files"
        const val EXTRA_AUTO_START = "perf_auto_start"
    }
}
