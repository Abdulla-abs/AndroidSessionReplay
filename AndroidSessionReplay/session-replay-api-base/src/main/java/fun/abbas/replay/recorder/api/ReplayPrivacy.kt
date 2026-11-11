package `fun`.abbas.replay.recorder.api

import android.util.Log
import android.view.View
import java.util.concurrent.atomic.AtomicLong
import `fun`.abbas.replay.recorder.apibase.R

/**
 * Public privacy controls for traditional Android Views.
 *
 * Does not change the View's visibility, text, layout, or click behavior —
 * only the tag consulted by the Recorder at capture time.
 */
object ReplayPrivacy {
    private const val TAG = "ReplayPrivacy"
    private val changes = AtomicLong()

    /** Monotonic revision for invalidating pending captures after a privacy edit. */
    @JvmStatic
    fun revision(): Long = changes.get()

    @JvmStatic
    fun set(view: View, mode: ReplayPrivacyMode) {
        changes.incrementAndGet()
        view.setTag(R.id.replay_privacy_mode, mode)
    }

    @JvmStatic
    fun clear(view: View) {
        changes.incrementAndGet()
        view.setTag(R.id.replay_privacy_mode, null)
    }

    /**
     * Reads only the keyed privacy tag. Illegal values become [ReplayPrivacyMode.Default]
     * with a content-free diagnostic log.
     */
    @JvmStatic
    fun modeOf(view: View): ReplayPrivacyMode {
        val raw = view.getTag(R.id.replay_privacy_mode)
        val parsed = parseTagValue(raw)
        if (raw != null && parsed == ReplayPrivacyMode.Default && !isKnownDefaultToken(raw)) {
            logIllegalTag(raw)
        }
        return parsed
    }

    /**
     * Pure tag parsing for capture and tests. Does not touch [android.util.Log].
     */
    @JvmStatic
    fun parseTagValue(raw: Any?): ReplayPrivacyMode {
        return when (raw) {
            null -> ReplayPrivacyMode.Default
            is ReplayPrivacyMode -> raw
            is String -> when (raw.lowercase()) {
                "mask" -> ReplayPrivacyMode.Mask
                "unmask" -> ReplayPrivacyMode.Unmask
                "block" -> ReplayPrivacyMode.Block
                "default" -> ReplayPrivacyMode.Default
                else -> ReplayPrivacyMode.Default
            }
            else -> ReplayPrivacyMode.Default
        }
    }

    private fun isKnownDefaultToken(raw: Any): Boolean =
        (raw is ReplayPrivacyMode && raw == ReplayPrivacyMode.Default) ||
            (raw is String && raw.equals("default", ignoreCase = true))

    private fun logIllegalTag(raw: Any) {
        try {
            when (raw) {
                is String -> Log.w(TAG, "Ignoring illegal privacy tag string length=${raw.length}")
                else -> Log.w(TAG, "Ignoring illegal privacy tag type=${raw.javaClass.name}")
            }
        } catch (_: Throwable) {
            // JVM unit tests may not provide android.util.Log.
        }
    }
}

/** Kotlin convenience for [ReplayPrivacy.set]. */
fun View.setReplayPrivacy(mode: ReplayPrivacyMode) = ReplayPrivacy.set(this, mode)

/** Kotlin convenience for [ReplayPrivacy.clear]. */
fun View.clearReplayPrivacy() = ReplayPrivacy.clear(this)
