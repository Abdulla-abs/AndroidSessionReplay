package `fun`.abbas.replay.recorder.capture

import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.widget.EditText
import android.widget.TextView
import `fun`.abbas.replay.recorder.api.ReplayPrivacy
import `fun`.abbas.replay.recorder.api.ReplayPrivacyMode

data class ResolvedPrivacy(
    val mode: ReplayPrivacyMode,
    val isPassword: Boolean,
)

/**
 * Resolves effective privacy for a single View given the already-resolved ancestor mode.
 *
 * Inheritance rules:
 * 1. Ancestor [ReplayPrivacyMode.Block] means descendants are never visited (caller responsibility).
 * 2. Nearest explicit Mask/Unmask wins; current-node explicit overrides inherited.
 * 3. No explicit setting → [ReplayPrivacyMode.Default] (or inherited Mask/Unmask).
 * 4. Password elevation is reported via [ResolvedPrivacy.isPassword]; it does not rewrite [mode].
 */
class PrivacyPolicyResolver {
    fun resolve(view: View, inherited: ReplayPrivacyMode): ResolvedPrivacy {
        val explicit = ReplayPrivacy.modeOf(view)
        val mode = combine(explicit, inherited)
        return ResolvedPrivacy(
            mode = mode,
            isPassword = isPassword(view),
        )
    }

    companion object {
        fun combine(
            explicit: ReplayPrivacyMode,
            inherited: ReplayPrivacyMode,
        ): ReplayPrivacyMode =
            when (explicit) {
                ReplayPrivacyMode.Default -> when (inherited) {
                    ReplayPrivacyMode.Mask,
                    ReplayPrivacyMode.Unmask,
                    ReplayPrivacyMode.Block,
                    -> inherited
                    ReplayPrivacyMode.Default -> ReplayPrivacyMode.Default
                }
                else -> explicit
            }

        fun isPassword(view: View): Boolean {
            if (view !is TextView) return false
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

        /** Mode passed to children after resolving the current node. */
        fun childInherited(resolved: ResolvedPrivacy): ReplayPrivacyMode =
            when (resolved.mode) {
                ReplayPrivacyMode.Mask,
                ReplayPrivacyMode.Unmask,
                -> resolved.mode
                ReplayPrivacyMode.Default -> ReplayPrivacyMode.Default
                ReplayPrivacyMode.Block -> ReplayPrivacyMode.Block
            }
    }
}
