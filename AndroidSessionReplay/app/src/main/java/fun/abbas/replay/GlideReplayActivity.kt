package `fun`.abbas.replay

import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.bumptech.glide.Glide
import `fun`.abbas.replay.recorder.api.RecorderState
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.api.ReplaySession
import `fun`.abbas.replay.recorder.api.ReplayStartResult
import `fun`.abbas.replay.recorder.api.ReplayStopResult
import `fun`.abbas.replay.recorder.api.SessionReplay
import java.io.File

class GlideReplayActivity : AppCompatActivity() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingLoad: Runnable? = null
    private lateinit var image: ImageView
    private lateinit var status: TextView
    private lateinit var recordButton: Button
    private lateinit var export: DemoReplayExportHost

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        export = DemoReplayExportHost(this, (application as DemoApp).glideReplayArtifacts) {
            Toast.makeText(this, it, Toast.LENGTH_SHORT).show()
        }
        setContentView(R.layout.activity_glide_replay)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.glideReplayRoot)) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        image = findViewById(R.id.glideReplayImage)
        status = findViewById(R.id.glideReplayStatus)
        recordButton = findViewById(R.id.glideReplayRecord)
        export.bind(findViewById(R.id.glideReplayExport))

        findViewById<Button>(R.id.glideReplayLoadA).setOnClickListener { showPlaceholderThen(R.drawable.glide_fixture_a) }
        findViewById<Button>(R.id.glideReplayLoadB).setOnClickListener { showPlaceholderThen(R.drawable.glide_fixture_b) }
        findViewById<Button>(R.id.glideReplayFail).setOnClickListener {
            showPlaceholderThen(File(filesDir, "glide-missing-fixture.png"))
        }
        findViewById<Button>(R.id.glideReplayClear).setOnClickListener { clearImage() }
        recordButton.setOnClickListener {
            when (SessionReplay.state()) {
                RecorderState.Recording, RecorderState.Paused -> stopRecording()
                RecorderState.Preparing, RecorderState.Finalizing -> Unit
                else -> startRecording()
            }
        }
        updateRecordButton()
    }

    override fun onResume() {
        super.onResume()
        SessionReplay.setAutoStopListener { _, result ->
            runOnUiThread {
                result.onSuccess { file ->
                    export.onFinished(file)
                    status.text = getString(R.string.glide_replay_saved, file.file.name)
                }.onFailure {
                    status.text = getString(R.string.glide_replay_failed, it.message.orEmpty())
                }
                updateRecordButton()
            }
        }
    }

    override fun onStop() {
        if (isFinishing && SessionReplay.state() == RecorderState.Recording) stopRecording()
        super.onStop()
    }

    override fun onDestroy() {
        pendingLoad?.let(mainHandler::removeCallbacks)
        super.onDestroy()
    }

    private fun clearImage() {
        pendingLoad?.let(mainHandler::removeCallbacks)
        pendingLoad = null
        Glide.with(this).clear(image)
        image.setImageDrawable(null)
    }

    private fun showPlaceholderThen(model: Any) {
        clearImage()
        image.setImageDrawable(ColorDrawable(getColor(R.color.glide_fixture_loading)))
        val load = Runnable {
            pendingLoad = null
            Glide.with(this).asBitmap()
                .load(model)
                .disallowHardwareConfig()
                .dontAnimate()
                .placeholder(R.color.glide_fixture_loading)
                .error(R.color.glide_fixture_error)
                .into(image)
        }
        pendingLoad = load
        mainHandler.postDelayed(load, 1_500L)
    }

    private fun startRecording() {
        val name = "glide-replay-${System.currentTimeMillis()}.replay.pb"
        val output = ReplayOutput(File(cacheDir, "replays"), name)
        status.setText(R.string.glide_replay_preparing)
        recordButton.isEnabled = false
        SessionReplay.start(output, ReplaySession(screenName = "GlideReplay", fileName = name)) { result ->
            when (result) {
                is ReplayStartResult.Success -> {
                    export.onRecordingStarted()
                    status.setText(R.string.glide_replay_recording)
                    if (isFinishing) stopRecording()
                }
                is ReplayStartResult.Failure -> {
                    status.text = getString(R.string.glide_replay_failed, result.error.message.orEmpty())
                }
            }
            updateRecordButton()
        }
    }

    private fun stopRecording() {
        status.setText(R.string.glide_replay_saving)
        recordButton.isEnabled = false
        SessionReplay.stop { result ->
            when (result) {
                is ReplayStopResult.Success -> {
                    export.onFinished(result.file)
                    status.text = getString(R.string.glide_replay_saved, result.file.file.name)
                }
                is ReplayStopResult.Failure -> {
                    status.text = getString(R.string.glide_replay_failed, result.error.message.orEmpty())
                }
            }
            updateRecordButton()
        }
    }

    private fun updateRecordButton() {
        val state = SessionReplay.state()
        val active = state == RecorderState.Recording || state == RecorderState.Paused
        recordButton.isEnabled = state != RecorderState.Preparing && state != RecorderState.Finalizing
        recordButton.setText(if (active) R.string.glide_replay_stop else R.string.glide_replay_start)
        if (active && status.text == getString(R.string.glide_replay_idle)) {
            status.setText(R.string.glide_replay_recording)
        }
    }
}
