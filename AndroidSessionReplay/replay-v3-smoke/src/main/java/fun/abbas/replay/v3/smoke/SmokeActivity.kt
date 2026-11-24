package `fun`.abbas.replay.v3.smoke

import android.annotation.TargetApi
import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.util.Log
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import `fun`.abbas.replay.crypto.VisualAesGcm
import `fun`.abbas.replay.recorder.api.ReplayPrivacy
import `fun`.abbas.replay.recorder.api.ReplayPrivacyMode
import `fun`.abbas.replay.recorder.api.ReplayProtection
import `fun`.abbas.replay.sdk.VisualRecording
import `fun`.abbas.replay.sdk.VisualRecordingResult
import `fun`.abbas.replay.sdk.VisualReplay
import `fun`.abbas.replay.sdk.VisualReplayConfig
import `fun`.abbas.replay.sdk.VisualStartResult
import java.io.File

class SmokeActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private var recording: VisualRecording? = null
    private var dialog: Dialog? = null
    private var logTag = TAG

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (intent.getStringExtra("smoke_cmd") == "long") {
            startLongRecording()
            return
        }
        val runId = intent.getStringExtra("smoke_run_id")?.takeIf { it.matches(Regex("[a-f0-9]{12}")) }
        val output = File(filesDir, if (runId == null) "replays-v3" else "replays-v3/$runId")
        if (runId != null) {
            val case = intent.getStringExtra("smoke_case").orEmpty()
            require(case.matches(Regex("[a-z]{1,8}")))
            logTag = "V3$runId$case"
            check(output.isDirectory || output.mkdirs())
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        val title = label("VSC3 native capture", 24f)
        val image = ImageView(this).apply {
            setImageBitmap(sampleBitmap())
            scaleType = ImageView.ScaleType.FIT_XY
        }
        val masked = label("vsc3-private-mask", 18f).also { ReplayPrivacy.set(it, ReplayPrivacyMode.Mask) }
        val password = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText("vsc3-private-password")
        }
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            repeat(100) { addView(label("Native row ${it + 1}", 18f), -1, 52) }
        }
        val scroll = ScrollView(this).apply { addView(list) }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xffe0e9f4.toInt())
            setPadding(20, 20, 20, 20)
            addView(title, -1, 76)
            addView(image, 180, 160)
            addView(masked, -1, 55)
            addView(password)
            addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        })
        title.post {
            val command = intent.getStringExtra("smoke_cmd") ?: "record"
            when (command) {
                "recover", "recover-encrypted", "recover-collision" -> Thread({
                    if (command == "recover-collision") {
                        val pending = output.listFiles().orEmpty().single { it.name.endsWith(".vsc3.pending") }
                        val blocker = File(output, pending.name.removeSuffix(".pending"))
                        check(blocker.isDirectory && blocker.delete())
                    }
                    val provider = if (command == "recover-encrypted") smokeEncryption() else null
                    val results = VisualReplay.recoverPending(output, provider)
                    results.forEach { Log.i(logTag, "recovery $it") }
                    Log.i(logTag, "recovery finished count=${results.size}")
                }, "VSC3 recovery").start()
                "encrypted-no-provider" -> {
                    val result = VisualReplay.start(
                        this, VisualReplayConfig(outputDirectory = output, protection = ReplayProtection.EncryptedPortable),
                    ) { error("Encrypted smoke must not start") }
                    Log.i(logTag, "encrypted $result")
                }
                else -> {
                    val encrypted = command in listOf("encrypted", "encrypted-indexed", "encrypted-hold", "encrypted-limit")
                    val limited = command == "limit" || command == "encrypted-limit"
                    val destination = if (command == "write-failure") {
                        File(output, "file-instead-of-directory").apply { writeText("block") }
                    } else output
                    val config = VisualReplayConfig(
                        outputDirectory = destination,
                        maxFileBytes = if (limited) 4_096 else 64L * 1024 * 1024,
                        protection = if (encrypted) ReplayProtection.EncryptedPortable else ReplayProtection.Plaintext,
                        encryption = if (encrypted) smokeEncryption() else null,
                    )
                    val result = VisualReplay.start(this, config) {
                        when (it) {
                            is VisualRecordingResult.Published -> Log.i(logTag, "published ${it.reason} ${it.file.name}")
                            is VisualRecordingResult.Failed -> Log.e(logTag, "failed ${it.stage} ${it.pendingFile}", it.cause)
                        }
                        recording = null
                    }
                    if (result !is VisualStartResult.Started) {
                        Log.i(logTag, "start $result")
                        return@post
                    }
                    val session = result.recording
                    recording = session
                    session.attach(window)
                    session.recordEvent("smoke-start")
                    title.animate().translationX(64.5f).setDuration(1_400L).start()
                    main.postDelayed({ scroll.smoothScrollTo(0, 540) }, 450L)
                    if (!limited && command != "write-failure") main.postDelayed({ showDialog(session) }, 900L)
                    if (command == "tint" && Build.VERSION.SDK_INT >= 21) exerciseImageChanges(session, image)
                    val indexed = command == "indexed" || command == "indexed-hold" || command == "encrypted-indexed"
                    if (indexed) {
                        for (step in 1..6) {
                            main.postDelayed({
                                scroll.smoothScrollTo(0, if (step % 2 == 0) 540 else 0)
                                title.animate().translationX(if (step % 2 == 0) 64.5f else 0f).setDuration(900L).start()
                            }, step * 4_100L)
                        }
                    }
                    if (command !in listOf("hold", "indexed-hold", "encrypted-hold")) {
                        main.postDelayed({
                            if (command == "publish-failure") {
                                val pending = output.listFiles().orEmpty().single { it.name.endsWith(".vsc3.pending") }
                                check(File(output, pending.name.removeSuffix(".pending")).mkdir())
                            }
                            session.stop()
                        }, if (indexed) 27_500L else 2_400L)
                    }
                }
            }
        }
    }

    private fun startLongRecording() {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val seconds = intent.getIntExtra("smoke_seconds", 720).coerceIn(5, 3_600)
        val warmupMs = intent.getIntExtra("smoke_warmup_seconds", 20).coerceIn(0, 60) * 1_000L
        val header = label("VSC3 long recording", 24f)
        val list = ListView(this).apply { adapter = LongRecordingRows(this@SmokeActivity) }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xffe0e9f4.toInt())
            addView(header, -1, 100)
            addView(list, -1, -1)
        })
        Log.i(TAG, "long warmup durationMs=$warmupMs")
        main.postDelayed({
            val result = VisualReplay.start(this, VisualReplayConfig(collectDiagnostics = true)) {
                Log.i(TAG, "long final diagnostics=${recording?.diagnostics()}")
                when (it) {
                    is VisualRecordingResult.Published -> Log.i(TAG, "long published ${it.reason} ${it.file.name}")
                    is VisualRecordingResult.Failed -> Log.e(TAG, "long failed ${it.stage} ${it.pendingFile}", it.cause)
                }
                recording = null
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } as VisualStartResult.Started
            val session = result.recording
            val startedAt = SystemClock.uptimeMillis()
            recording = session
            session.attach(window)
            session.recordEvent("long-start")
            Log.i(TAG, "long started durationMs=${seconds * 1_000L}")
            main.post(object : Runnable {
                private var step = 0

                override fun run() {
                    if (recording !== session) return
                    val position = step++ * 3
                    header.text = "VSC3 long recording · row $position"
                    if (step > 1) list.smoothScrollToPositionFromTop(position, 0, 800)
                    main.postDelayed(this, 1_600L)
                }
            })
            main.post(object : Runnable {
                override fun run() {
                    if (recording !== session) return
                    Log.i(TAG, "long elapsedMs=${SystemClock.uptimeMillis() - startedAt} diagnostics=${session.diagnostics()}")
                    main.postDelayed(this, 15_000L)
                }
            })
            main.postDelayed({
                if (recording !== session) return@postDelayed
                session.recordEvent("long-stop")
                session.stop()
            }, seconds * 1_000L)
        }, warmupMs)
    }

    // Public fixture material for this smoke app. Hosts supply their own random portable keys.
    private fun smokeEncryption() = VisualAesGcm { ByteArray(32) { it.toByte() } }

    @TargetApi(21)
    private fun exerciseImageChanges(session: VisualRecording, image: ImageView) {
        main.postDelayed({
            if (recording !== session) return@postDelayed
            image.imageTintList = ColorStateList.valueOf(Color.CYAN)
            session.recordEvent("smoke-image-tint")
        }, 400L)
        main.postDelayed({
            if (recording !== session) return@postDelayed
            ReplayPrivacy.set(image, ReplayPrivacyMode.Mask)
            session.recordEvent("smoke-image-mask")
        }, 950L)
        main.postDelayed({
            if (recording !== session) return@postDelayed
            ReplayPrivacy.set(image, ReplayPrivacyMode.Default)
            session.recordEvent("smoke-image-unmask")
        }, 1_500L)
    }

    private fun showDialog(session: VisualRecording) {
        if (recording !== session || isFinishing) return
        val overlay = Dialog(this).apply {
            setContentView(label("Dialog window", 22f), ViewGroup.LayoutParams(300, 100))
            show()
        }
        dialog = overlay
        val binding = session.attach(checkNotNull(overlay.window))
        main.postDelayed({
            binding.detach()
            overlay.dismiss()
            dialog = null
            if (logTag != TAG) Log.i(logTag, "dialog detached")
        }, 500L)
    }

    private fun label(value: String, size: Float) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(0xff173050.toInt())
        setBackgroundColor(0xfff5f8fb.toInt())
    }

    private fun sampleBitmap(): Bitmap {
        val bitmap = Bitmap.createBitmap(160, 140, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(0xff1d6655.toInt())
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.YELLOW }
        canvas.drawCircle(80f, 70f, 42f, paint)
        return bitmap
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        dialog?.dismiss()
        recording?.stop()
        super.onDestroy()
    }

    private companion object {
        const val TAG = "Vsc3Smoke"
    }
}
