package `fun`.abbas.replay.recorder

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.crypto.EncryptedReplayOutput
import `fun`.abbas.replay.recorder.crypto.ReplayPortableKey
import `fun`.abbas.replay.recorder.crypto.ReplayPortableKeyProvider
import java.io.File

/**
 * Long-lived Demo PAK for one encrypted recording.
 *
 * Intended to live at **process / Application** scope so Activity recreation (rotation,
 * dark mode, etc.) does not wipe the key after a `.replay.enc` was already written.
 *
 * Destroy only when:
 * - [begin] starts a new recording (replaces the previous key),
 * - the caller explicitly [destroy]s (e.g. plaintext demo path / failed start),
 * - or the process dies (PAK loss → pending recovery shows NeedsPortableKey).
 *
 * Never put the encoded key in logs, Intent extras, Bundle, SharedPreferences, or adjacent
 * to the `.replay.enc` file. Clipboard export is Demo-only via [copyEncodedToClipboard].
 */
class DemoPortableKeySession {
    private var pak: ReplayPortableKey? = null

    fun begin(): ReplayPortableKey {
        destroy()
        return ReplayPortableKey.generate().also { pak = it }
    }

    fun provider(): ReplayPortableKeyProvider =
        ReplayPortableKeyProvider {
            val source = pak ?: error("portable key session not started")
            source.copyForUse()
        }

    /** True while a non-destroyed PAK is held (during / after encrypted recording). */
    fun hasKey(): Boolean = pak?.isDestroyed() == false

    /**
     * Copies Base64URL PAK to the clipboard. Does not log the value.
     *
     * Marks the clip as sensitive when supported and schedules a best-effort clear after
     * [clearAfterMs] if the primary clip is still this Demo export. Clipboard is **not** a
     * production key-delivery channel.
     *
     * @return false when no key is available
     */
    fun copyEncodedToClipboard(
        context: Context,
        clearAfterMs: Long = DEFAULT_CLIPBOARD_CLEAR_MS,
    ): Boolean {
        val key = pak ?: return false
        if (key.isDestroyed()) return false
        val encoded = key.encodeBase64Url()
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return false
        val clip = ClipData.newPlainText(CLIP_LABEL, encoded)
        if (Build.VERSION.SDK_INT >= 33) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        clipboard.setPrimaryClip(clip)
        if (clearAfterMs > 0L && Build.VERSION.SDK_INT >= 28) {
            val appContext = context.applicationContext
            Handler(Looper.getMainLooper()).postDelayed(
                {
                    val cm = appContext.getSystemService(ClipboardManager::class.java) ?: return@postDelayed
                    val primary = cm.primaryClip ?: return@postDelayed
                    if (primary.description.label?.toString() == CLIP_LABEL) {
                        cm.clearPrimaryClip()
                    }
                },
                clearAfterMs,
            )
        }
        return true
    }

    fun destroy() {
        pak?.destroy()
        pak = null
    }

    companion object {
        const val CLIP_LABEL = "asr-portable-access-key"
        const val DEFAULT_CLIPBOARD_CLEAR_MS = 60_000L
    }
}

sealed class DemoReplayDestination {
    data class Plaintext(val output: ReplayOutput) : DemoReplayDestination()
    data class Encrypted(
        val output: EncryptedReplayOutput,
        val keySession: DemoPortableKeySession,
    ) : DemoReplayDestination()
}

/**
 * Resolves Demo recording destination.
 *
 * Default Demo path is encrypted `.replay.enc` (Protobuf or JSON inner based on
 * [SessionReplay] encoding). Pass [EXTRA_PLAINTEXT_RECORDING] / [preferPlaintext] or an
 * explicit `*.replay` / `*.replay.pb` name for plaintext.
 */
object DemoReplayDestinations {
    const val EXTRA_PLAINTEXT_RECORDING = "plaintext_recording"

    fun resolve(
        intent: Intent,
        directory: File,
        defaultEncryptedFileName: String,
        defaultPlaintextFileName: String = defaultEncryptedFileName.removeSuffix(".enc")
            .let {
                when {
                    it.endsWith(".replay.pb") -> it
                    it.endsWith(".replay") -> it
                    else -> "$it.replay"
                }
            },
        keySession: DemoPortableKeySession,
        fileNameExtra: String = "replay_file_name",
        preferPlaintext: Boolean = false,
    ): DemoReplayDestination {
        val explicitName = intent.getStringExtra(fileNameExtra)
        val plaintext = intent.getBooleanExtra(EXTRA_PLAINTEXT_RECORDING, false) ||
            preferPlaintext ||
            isPlaintextFileName(explicitName)
        return if (plaintext) {
            keySession.destroy()
            val name = explicitName?.takeIf { isPlaintextFileName(it) } ?: defaultPlaintextFileName
            DemoReplayDestination.Plaintext(ReplayOutput(directory, name))
        } else {
            keySession.begin()
            val name = when {
                explicitName == null -> defaultEncryptedFileName
                explicitName.endsWith(".replay.enc") -> explicitName
                explicitName.endsWith(".replay") -> "$explicitName.enc"
                else -> defaultEncryptedFileName
            }
            DemoReplayDestination.Encrypted(
                output = EncryptedReplayOutput(
                    directory = directory,
                    fileName = name,
                    portableKeyProvider = keySession.provider(),
                ),
                keySession = keySession,
            )
        }
    }

    private fun isPlaintextFileName(name: String?): Boolean {
        if (name.isNullOrBlank()) return false
        return name.endsWith(".replay.pb") ||
            (name.endsWith(".replay") && !name.endsWith(".replay.enc"))
    }
}
