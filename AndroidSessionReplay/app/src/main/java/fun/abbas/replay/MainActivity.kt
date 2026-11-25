package `fun`.abbas.replay

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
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
import `fun`.abbas.replay.recorder.DemoReplayDestinations
import `fun`.abbas.replay.recorder.api.ReplayPrivacyMode
import `fun`.abbas.replay.recorder.api.RecorderState
import `fun`.abbas.replay.recorder.api.SessionReplay
import `fun`.abbas.replay.recorder.api.setReplayPrivacy
import `fun`.abbas.replay.recorder.crypto.ReplayPortableKey
import `fun`.abbas.replay.sdk.VisualRecording
import `fun`.abbas.replay.sdk.VisualRecordingResult
import java.io.File

class MainActivity : AppCompatActivity() {
    private val session get() = (application as DemoApp).nativeReplay
    private lateinit var statusText: TextView
    private lateinit var dynamicText: TextView
    private lateinit var replayExport: DemoReplayExportHost
    private val mainHandler = Handler(Looper.getMainLooper())
    private var tick = 0
    private var autoTickOnStart = true
    private val autoTickRunnable = object : Runnable {
        override fun run() {
            if (session.state != NativeReplaySession.State.Recording || !autoTickOnStart) return
            tick++
            dynamicText.text = "Dynamic text: $tick"
            mainHandler.postDelayed(this, 750L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        replayExport = DemoReplayExportHost(this, session.artifacts) { toast(it) }
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        autoTickOnStart = intent.getBooleanExtra(EXTRA_AUTO_TICK, true)
        statusText = findViewById(R.id.statusText)
        dynamicText = findViewById(R.id.dynamicText)
        replayExport.bind(findViewById(R.id.btnExportReplay))
        findViewById<View>(R.id.privacyMaskCard).setReplayPrivacy(ReplayPrivacyMode.Mask)
        findViewById<View>(R.id.privacyUnmaskAlias).setReplayPrivacy(ReplayPrivacyMode.Unmask)
        findViewById<View>(R.id.privacyBlockCard).setReplayPrivacy(ReplayPrivacyMode.Block)
        findViewById<RecyclerView>(R.id.demoList).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = DemoAdapter((1..40).map { "Item $it" })
        }
        findViewById<Button>(R.id.btnBumpText).setOnClickListener {
            session.event("action:bump-text")
            tick++
            dynamicText.text = "Dynamic text: $tick"
        }
        findViewById<Button>(R.id.btnOpenDetail).setOnClickListener {
            session.event("action:open-detail")
            startActivity(android.content.Intent(this, DetailActivity::class.java))
        }
        findViewById<Button>(R.id.btnOpenGlideReplay).setOnClickListener { openIndependentPage(GlideReplayActivity::class.java) }
        findViewById<Button>(R.id.btnOpenComposeControls).setOnClickListener { openVisualPage(ComposeControlsActivity::class.java) }
        findViewById<Button>(R.id.btnOpenMixedViewCompose).setOnClickListener { openVisualPage(MixedViewComposeActivity::class.java) }
        findViewById<Button>(R.id.btnShowDialog).setOnClickListener {
            session.event("action:show-dialog")
            showTestDialog()
        }
        findViewById<Button>(R.id.btnShowPopup).setOnClickListener {
            session.event("action:show-popup")
            showTestPopup(it)
        }
        findViewById<Button>(R.id.btnExportPak).setOnClickListener {
            if (session.keys.copyEncodedToClipboard(this)) toast("Key copied. Save it separately from the replay.")
        }
        findViewById<Button>(R.id.btnStart).setOnClickListener {
            if (session.busy || session.recovering || legacyBusy()) return@setOnClickListener
            val plaintext = intent.getBooleanExtra(EXTRA_PLAINTEXT_RECORDING, false)
            if (!session.start(resolveOutputDirectory(), encrypted = !plaintext)) {
                toast("Encryption unavailable; no plaintext recording was created")
            } else replayExport.onRecordingStarted()
        }
        findViewById<Button>(R.id.btnPause).setOnClickListener { session.pause() }
        findViewById<Button>(R.id.btnResume).setOnClickListener { session.resume() }
        findViewById<Button>(R.id.btnStop).setOnClickListener { session.stop() }
        findViewById<Button>(R.id.btnRecoverNativeReplay).setOnClickListener { promptForRecoveryKey() }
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
        mainHandler.removeCallbacks(autoTickRunnable)
        super.onStop()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(autoTickRunnable)
        super.onDestroy()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        session.recordTouch(event)
        return super.dispatchTouchEvent(event)
    }

    private fun refresh() {
        val state = session.state
        val protection = if (session.encrypted) "Encrypted" else "Unencrypted"
        statusText.text = if (session.recovering) "Recovering…" else when (state) {
            NativeReplaySession.State.Recording -> "$protection · Recording"
            NativeReplaySession.State.Paused -> "$protection · Paused"
            NativeReplaySession.State.Saving -> "Saving…"
            NativeReplaySession.State.Idle -> session.recoveryMessage ?: when (val result = session.result) {
                is VisualRecordingResult.Published -> "Saved (${result.reason}) → ${result.file.absolutePath}"
                is VisualRecordingResult.Failed -> "${result.stage} failed: ${result.cause.message}"
                null -> session.recovery?.let { "Recovered (${it.completion}) → ${it.file.absolutePath}" } ?: "Idle"
            }
        }
        findViewById<Button>(R.id.btnStart).isEnabled = !session.busy && !session.recovering
        findViewById<Button>(R.id.btnPause).isEnabled = state == NativeReplaySession.State.Recording
        findViewById<Button>(R.id.btnResume).isEnabled = state == NativeReplaySession.State.Paused
        findViewById<Button>(R.id.btnStop).isEnabled = state == NativeReplaySession.State.Recording || state == NativeReplaySession.State.Paused
        findViewById<Button>(R.id.btnExportPak).isEnabled = session.keys.hasKey()
        findViewById<Button>(R.id.btnRecoverNativeReplay).isEnabled = !session.busy && !session.recovering
        replayExport.refreshEnabled()
        mainHandler.removeCallbacks(autoTickRunnable)
        if (state == NativeReplaySession.State.Recording && autoTickOnStart) mainHandler.postDelayed(autoTickRunnable, 750L)
    }

    private fun legacyBusy(): Boolean = when (SessionReplay.state()) {
        null, RecorderState.Idle, RecorderState.Stopped -> false
        else -> { toast("Finish the current recording first"); true }
    }

    private fun openIndependentPage(page: Class<out AppCompatActivity>) {
        if (session.busy || session.recovering || legacyBusy()) {
            toast("Finish the current recording first")
            return
        }
        startActivity(android.content.Intent(this, page))
    }

    private fun openVisualPage(page: Class<out AppCompatActivity>) {
        if (legacyBusy() || session.recovering || session.state == NativeReplaySession.State.Saving) return
        session.event("action:open-${page.simpleName}")
        startActivity(android.content.Intent(this, page))
    }

    private fun resolveOutputDirectory(): File {
        val subdir = intent.getStringExtra(EXTRA_REPLAY_SUBDIR) ?: "native-replays-v3"
        val base = if (intent.getBooleanExtra(EXTRA_USE_EXTERNAL_FILES, false)) getExternalFilesDir(null) ?: filesDir else filesDir
        return File(base, subdir)
    }

    private fun promptForRecoveryKey() {
        if (session.busy || session.recovering) return
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = "Access key (empty for plaintext)"
            isSaveEnabled = false
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Recover native recordings")
            .setMessage("Enter the original access key. Keep it separate from the replay file.")
            .setView(input)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton("Recover", null)
            .create()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.setOnDismissListener { input.text.clear() }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val text = input.text
            val key = if (text.isEmpty()) null else {
                val chars = CharArray(text.length) { text[it] }
                val decoded = try { ReplayPortableKey.decodeBase64Url(chars) } finally { chars.fill('\u0000') }
                decoded.getOrElse { input.error = "Invalid access key"; return@setOnClickListener }
            }
            dialog.dismiss()
            session.recover(resolveOutputDirectory(), key)
        }
    }

    private fun showTestDialog() {
        var binding: VisualRecording.WindowBinding? = null
        val dialog = AlertDialog.Builder(this)
            .setTitle("Confirm Dialog")
            .setMessage("Dialog window for multi-window replay capture.")
            .setPositiveButton("OK", null)
            .setNegativeButton("Cancel", null)
            .create()
        dialog.setOnDismissListener { binding?.detach(); binding = null }
        dialog.show()
        binding = dialog.window?.let(session::attachDialog)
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
                TextView(this@MainActivity).apply {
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
        var binding: VisualRecording.WindowBinding? = null
        popup.setOnDismissListener {
            binding?.detach()
            binding = null
        }
        popup.showAsDropDown(anchor, 0, (4 * density).toInt(), Gravity.START)
        binding = session.attachPopup(popup, window)
        if (binding == null) {
            toast("Popup attach skipped (not recording?)")
        }
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    companion object {
        // Historical filename extra is retained for callers; VSC3 always reserves a unique filename.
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
