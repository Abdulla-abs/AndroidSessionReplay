package `fun`.abbas.replay

import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import `fun`.abbas.replay.crypto.VisualAesGcm
import `fun`.abbas.replay.format.VisualAuthenticationFailed
import `fun`.abbas.replay.format.VisualKeyRequired
import `fun`.abbas.replay.recorder.api.ReplayProtection
import `fun`.abbas.replay.recorder.crypto.ReplayPortableKey
import `fun`.abbas.replay.sdk.VisualRecording
import `fun`.abbas.replay.sdk.VisualRecordingResult
import `fun`.abbas.replay.sdk.VisualReplay
import `fun`.abbas.replay.sdk.VisualReplayConfig
import `fun`.abbas.replay.sdk.VisualRecoveryResult
import `fun`.abbas.replay.sdk.VisualStartResult
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class GlideReplayActivity : AppCompatActivity() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingLoad: Runnable? = null
    private lateinit var image: ImageView
    private lateinit var status: TextView
    private lateinit var recordButton: Button
    private lateinit var encryptedButton: Button
    private lateinit var recoverButton: Button
    private lateinit var export: DemoReplayExportHost
    private var recording: VisualRecording? = null
    private var saving = false
    private var recovering = false
    private val encryptedDirectory get() = File(filesDir, "glide-replays-v3")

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
        encryptedButton = findViewById(R.id.glideReplayRecordEncrypted)
        recoverButton = findViewById(R.id.glideReplayRecover)
        export.bind(findViewById(R.id.glideReplayExport))

        findViewById<Button>(R.id.glideReplayLoadA).setOnClickListener { showPlaceholderThen(R.drawable.glide_fixture_a) }
        findViewById<Button>(R.id.glideReplayLoadB).setOnClickListener { showPlaceholderThen(R.drawable.glide_fixture_b) }
        findViewById<Button>(R.id.glideReplayFail).setOnClickListener {
            showPlaceholderThen(File(filesDir, "glide-missing-fixture.png"))
        }
        findViewById<Button>(R.id.glideReplayClear).setOnClickListener { clearImage() }
        recordButton.setOnClickListener {
            if (recording == null) startRecording() else stopRecording()
        }
        encryptedButton.setOnClickListener { showNewKey() }
        recoverButton.setOnClickListener { promptForRecoveryKey() }
        updateRecordButton()
    }

    override fun onResume() {
        super.onResume()
        export.refreshEnabled()
    }

    override fun onStop() {
        if (recording != null) stopRecording()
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

    private fun showNewKey() {
        if (!VisualReplay.supportsEncryption(VisualAesGcm { error("Capability check must not acquire a key") })) {
            status.setText(R.string.glide_replay_encryption_unsupported)
            return
        }
        val key = ReplayPortableKey.generate()
        val keyView = TextView(this).apply {
            text = key.encodeBase64Url()
            setTextIsSelectable(true)
            isSaveEnabled = false
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.glide_replay_key_title)
            .setMessage(R.string.glide_replay_key_instructions)
            .setView(keyView)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.glide_replay_key_confirm) { _, _ -> startRecording(key.copyForUse()) }
            .create()
        dialog.setOnDismissListener {
            keyView.text = ""
            key.destroy()
        }
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.show()
    }

    private fun startRecording(key: ReplayPortableKey? = null) {
        val config = if (key == null) {
            VisualReplayConfig(outputDirectory = File(cacheDir, "glide-replays-v3"))
        } else {
            VisualReplayConfig(
                outputDirectory = encryptedDirectory,
                protection = ReplayProtection.EncryptedPortable,
                encryption = VisualAesGcm { key.use { it.copyBytes() } },
            )
        }
        val result = VisualReplay.start(
            this, config,
        ) {
            key?.destroy()
            onRecordingFinished(it)
        }
        if (result !is VisualStartResult.Started) {
            key?.destroy()
            status.setText(R.string.glide_replay_encryption_unsupported)
            return
        }
        recording = result.recording
        result.recording.attach(window)
        export.onRecordingStarted()
        status.setText(R.string.glide_replay_recording)
        updateRecordButton()
    }

    private fun promptForRecoveryKey() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setHint(R.string.glide_replay_key_title)
            isSaveEnabled = false
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.glide_replay_recover)
            .setMessage(R.string.glide_replay_recover_instructions)
            .setView(input)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.glide_replay_recover, null)
            .create()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.setOnDismissListener { input.text.clear() }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val encoded = input.text
            val key = if (encoded.isEmpty()) null else {
                val chars = CharArray(encoded.length) { encoded[it] }
                val decoded = try { ReplayPortableKey.decodeBase64Url(chars) } finally { chars.fill('\u0000') }
                decoded.getOrElse {
                    input.error = getString(R.string.glide_replay_key_invalid)
                    return@setOnClickListener
                }
            }
            dialog.dismiss()
            recoverRecording(key)
        }
    }

    private fun recoverRecording(key: ReplayPortableKey?) {
        recovering = true
        updateRecordButton()
        lifecycleScope.launch {
            try {
                val results = key.use {
                    withContext(Dispatchers.IO) {
                        VisualReplay.recoverPending(encryptedDirectory, key?.let { VisualAesGcm(it::copyBytes) })
                    }
                }
                val published = results.filterIsInstance<VisualRecoveryResult.Published>().lastOrNull()
                val rejected = results.filterIsInstance<VisualRecoveryResult.Rejected>()
                val message = when {
                    published != null -> {
                        export.onFinished(published.file)
                        getString(R.string.glide_replay_recovered, published.file.name)
                    }
                    rejected.any { it.cause is VisualKeyRequired } -> getString(R.string.glide_replay_key_required)
                    rejected.any { it.cause is VisualAuthenticationFailed } -> getString(R.string.glide_replay_auth_failed)
                    rejected.isNotEmpty() -> getString(R.string.glide_replay_recovery_failed)
                    else -> getString(R.string.glide_replay_nothing_to_recover)
                }
                status.text = message
            } catch (_: java.io.IOException) {
                status.setText(R.string.glide_replay_recovery_failed)
            } finally {
                recovering = false
                updateRecordButton()
            }
        }
    }

    private fun stopRecording() {
        val session = recording ?: return
        if (saving) return
        saving = true
        status.setText(R.string.glide_replay_saving)
        updateRecordButton()
        session.stop()
    }

    private fun onRecordingFinished(result: VisualRecordingResult) {
        recording = null
        saving = false
        when (result) {
            is VisualRecordingResult.Published -> {
                export.onFinished(result.file)
                status.text = getString(R.string.glide_replay_saved, result.file.name)
            }
            is VisualRecordingResult.Failed ->
                status.text = getString(R.string.glide_replay_failed, result.cause.message.orEmpty())
        }
        updateRecordButton()
    }

    private fun updateRecordButton() {
        recordButton.isEnabled = !saving && !recovering
        recordButton.setText(if (recording != null) R.string.glide_replay_stop else R.string.glide_replay_start)
        encryptedButton.isEnabled = recording == null && !recovering
        recoverButton.isEnabled = recording == null && !recovering
    }
}
