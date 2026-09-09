package `fun`.abbas.replay.recorder.capture

import `fun`.abbas.replay.recorder.api.ReplayPrivacyMode

/**
 * View-agnostic text capture role used by both the View adapter and Compose adapter.
 */
enum class TextCaptureRole {
    /** Non-text structural node (image, container, custom structure-only). */
    None,

    /** Ordinary label / button text. */
    Label,

    /** Plain text input (EditText / TextField). */
    PlainInput,

    /** Password input; always forced to the fixed placeholder. */
    Password,
}

/**
 * Pure Kotlin text / mode policy shared by View and Compose capture paths.
 * Callers must not convert sensitive [CharSequence] to [String] before consulting
 * [shouldReadRawText] / [textForSupplier].
 */
class TextPrivacyPolicy(
    private val maskEditTextContent: Boolean = true,
    val passwordPlaceholder: String = "••••",
) {
    /**
     * Whether it is safe to materialize raw text (e.g. call a Compose text supplier
     * and convert the result to [String]).
     */
    fun shouldReadRawText(role: TextCaptureRole, mode: ReplayPrivacyMode): Boolean {
        if (role == TextCaptureRole.None || role == TextCaptureRole.Password) return false
        if (mode == ReplayPrivacyMode.Block || mode == ReplayPrivacyMode.Mask) return false
        if (role == TextCaptureRole.PlainInput) {
            return mode == ReplayPrivacyMode.Unmask || !maskEditTextContent
        }
        return true
    }

    /**
     * Sanitizes already-materialized text. Prefer [textForSupplier] when a lazy source exists.
     */
    fun textFor(
        role: TextCaptureRole,
        mode: ReplayPrivacyMode,
        rawText: String?,
    ): String? {
        if (role == TextCaptureRole.None) return null
        if (mode == ReplayPrivacyMode.Block) return null
        if (role == TextCaptureRole.Password) return passwordPlaceholder

        if (rawText.isNullOrEmpty()) return rawText

        if (role == TextCaptureRole.PlainInput) {
            return when (mode) {
                ReplayPrivacyMode.Unmask -> rawText
                ReplayPrivacyMode.Mask -> passwordPlaceholder
                ReplayPrivacyMode.Default -> if (maskEditTextContent) null else rawText
                ReplayPrivacyMode.Block -> null
            }
        }

        return when (mode) {
            ReplayPrivacyMode.Mask -> passwordPlaceholder
            else -> rawText
        }
    }

    /**
     * Evaluates [supplier] only when policy allows reading plaintext.
     * Password / Mask / Block / default-protected input never invoke [supplier].
     */
    fun textForSupplier(
        role: TextCaptureRole,
        mode: ReplayPrivacyMode,
        supplier: (() -> CharSequence?)?,
    ): String? {
        if (role == TextCaptureRole.None) return null
        if (mode == ReplayPrivacyMode.Block) return null
        if (role == TextCaptureRole.Password) return passwordPlaceholder
        if (mode == ReplayPrivacyMode.Mask) return passwordPlaceholder
        if (role == TextCaptureRole.PlainInput && mode == ReplayPrivacyMode.Default && maskEditTextContent) {
            return null
        }
        if (!shouldReadRawText(role, mode)) return null

        val content = supplier?.invoke()
        if (content.isNullOrEmpty()) {
            return if (content == null) null else ""
        }
        return content.toString()
    }
}
