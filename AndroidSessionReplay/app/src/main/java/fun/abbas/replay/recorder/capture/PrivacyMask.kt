package `fun`.abbas.replay.recorder.capture

import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.widget.EditText
import android.widget.TextView
import `fun`.abbas.replay.R

enum class ReplayPrivacyMode {
    /** Inherit default policy. */
    Default,

    /** Force mask text even if default would keep it. */
    Mask,

    /** Force keep text (except passwords still masked). */
    Unmask,

    /** Exclude this subtree from the snapshot. */
    Block,
}

object ReplayPrivacyTags {
    fun modeOf(view: View): ReplayPrivacyMode {
        val raw = view.getTag(R.id.replay_privacy_mode) ?: view.tag
        return when (raw) {
            is ReplayPrivacyMode -> raw
            is String -> when (raw.lowercase()) {
                "mask" -> ReplayPrivacyMode.Mask
                "unmask" -> ReplayPrivacyMode.Unmask
                "block" -> ReplayPrivacyMode.Block
                else -> ReplayPrivacyMode.Default
            }
            else -> ReplayPrivacyMode.Default
        }
    }

    fun setMode(view: View, mode: ReplayPrivacyMode) {
        view.setTag(R.id.replay_privacy_mode, mode)
    }
}

/**
 * Applies default masking before text enters the recording buffer.
 */
class PrivacyMask(
    private val maskEditTextContent: Boolean = true,
    private val passwordPlaceholder: String = "••••",
) {
    fun isBlocked(view: View): Boolean = ReplayPrivacyTags.modeOf(view) == ReplayPrivacyMode.Block

    fun textFor(view: View): String? {
        if (view !is TextView) return null
        val mode = ReplayPrivacyTags.modeOf(view)
        if (mode == ReplayPrivacyMode.Block) return null

        if (isPassword(view)) {
            return passwordPlaceholder
        }

        val raw = view.text?.toString()
        if (raw.isNullOrEmpty()) return raw

        if (view is EditText) {
            return when {
                mode == ReplayPrivacyMode.Unmask && !maskEditTextContent -> raw
                mode == ReplayPrivacyMode.Unmask -> raw
                mode == ReplayPrivacyMode.Mask -> passwordPlaceholder
                maskEditTextContent -> null
                else -> raw
            }
        }

        return when (mode) {
            ReplayPrivacyMode.Mask -> passwordPlaceholder
            else -> raw
        }
    }

    fun isPassword(view: TextView): Boolean {
        if (view.transformationMethod is PasswordTransformationMethod) return true
        if (view !is EditText) return false
        val inputType = view.inputType
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        val classText = inputType and InputType.TYPE_MASK_CLASS
        val textPassword = classText == InputType.TYPE_CLASS_TEXT && (
            variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            )
        val numberPassword = classText == InputType.TYPE_CLASS_NUMBER &&
            variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        return textPassword || numberPassword
    }
}
