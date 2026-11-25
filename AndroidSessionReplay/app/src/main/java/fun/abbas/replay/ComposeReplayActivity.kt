package `fun`.abbas.replay

import android.os.Bundle
import android.text.InputType
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import `fun`.abbas.replay.recorder.api.RecorderState
import `fun`.abbas.replay.recorder.api.SessionReplay
import `fun`.abbas.replay.recorder.crypto.ReplayPortableKey
import `fun`.abbas.replay.sdk.VisualRecordingResult
import java.io.File

/** Shared VSC3 lifecycle and export controls for the two optional Compose demo hosts. */
abstract class ComposeReplayActivity : AppCompatActivity() {
    protected val session get() = (application as DemoApp).nativeReplay
    protected val capture get() = (application as DemoApp).composeCapture
    protected abstract val pageLayout: Int
    protected abstract val outputSubdirectory: String
    private lateinit var export: DemoReplayExportHost

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        export = DemoReplayExportHost(this, session.artifacts) { toast(it) }
        setContentView(pageLayout)
        export.bind(findViewById(R.id.btnExportReplay))
        findViewById<Button>(R.id.btnStart).setOnClickListener {
            val legacy = SessionReplay.state()
            if (legacy != null && legacy != RecorderState.Idle && legacy != RecorderState.Stopped) {
                toast("Finish the current recording first")
            } else if (!session.busy) {
                if (session.start(outputDirectory(), !intent.getBooleanExtra("plaintext_recording", false))) {
                    export.onRecordingStarted()
                } else toast("Encryption unavailable; no plaintext recording was created")
            }
        }
        findViewById<Button>(R.id.btnStop).setOnClickListener { session.stop() }
        findViewById<Button>(R.id.btnPause)?.setOnClickListener { session.pause() }
        findViewById<Button>(R.id.btnResume)?.setOnClickListener { session.resume() }
        findViewById<Button>(R.id.btnRecoverNativeReplay).setOnClickListener { recover() }
        findViewById<Button>(R.id.btnExportPak).setOnClickListener {
            if (session.keys.copyEncodedToClipboard(this)) toast("Key copied. Save it separately from the replay.")
        }
        refresh()
    }

    override fun onResume() {
        super.onResume()
        session.observer = ::refresh
        session.show(this)
        refresh()
    }

    override fun onStop() {
        if (session.observer == this::refresh) session.observer = null
        session.hide(this)
        super.onStop()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        session.recordTouch(event)
        return super.dispatchTouchEvent(event)
    }

    private fun refresh() {
        val state = session.state
        val protection = if (session.encrypted) "Encrypted" else "Unencrypted"
        findViewById<TextView>(R.id.statusText).text = when {
            session.recovering -> "Recovering…"
            state != NativeReplaySession.State.Idle -> "$protection · $state"
            session.recoveryMessage != null -> session.recoveryMessage
            else -> when (val result = session.result) {
                is VisualRecordingResult.Published -> "Saved (${result.reason}) → ${result.file.absolutePath}"
                is VisualRecordingResult.Failed -> "${result.stage} failed: ${result.cause.message}"
                null -> "Idle"
            }
        }
        findViewById<Button>(R.id.btnStart).isEnabled = !session.busy
        findViewById<Button>(R.id.btnStop).isEnabled = state == NativeReplaySession.State.Recording || state == NativeReplaySession.State.Paused
        findViewById<Button>(R.id.btnPause)?.isEnabled = state == NativeReplaySession.State.Recording
        findViewById<Button>(R.id.btnResume)?.isEnabled = state == NativeReplaySession.State.Paused
        findViewById<Button>(R.id.btnRecoverNativeReplay).isEnabled = !session.busy
        findViewById<Button>(R.id.btnExportPak).isEnabled = session.keys.hasKey()
        export.refreshEnabled()
    }

    private fun outputDirectory(): File {
        val root = if (intent.getBooleanExtra("use_external_files", false)) getExternalFilesDir(null) ?: filesDir else filesDir
        return File(root, intent.getStringExtra("replay_subdir") ?: outputSubdirectory)
    }

    private fun recover() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = "Access key (empty for plaintext)"
            isSaveEnabled = false
        }
        val dialog = AlertDialog.Builder(this).setTitle("Recover recordings")
            .setView(input).setNegativeButton(android.R.string.cancel, null).setPositiveButton("Recover", null).create()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.setOnDismissListener { input.text.clear() }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val key = if (input.text.isEmpty()) null else {
                val chars = CharArray(input.text.length) { input.text[it] }
                val decoded = try { ReplayPortableKey.decodeBase64Url(chars) } finally { chars.fill('\u0000') }
                decoded.getOrElse { input.error = "Invalid access key"; return@setOnClickListener }
            }
            dialog.dismiss()
            session.recover(outputDirectory(), key)
        }
    }

    protected fun toast(message: String) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show() }
}
