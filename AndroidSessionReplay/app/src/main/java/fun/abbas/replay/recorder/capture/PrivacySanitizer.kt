package `fun`.abbas.replay.recorder.capture

import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import `fun`.abbas.replay.recorder.api.ReplayPrivacyMode

data class SanitizedNodeContent(
    val type: String,
    val text: String?,
    val resourceId: String?,
    val traverseChildren: Boolean,
)

/**
 * Produces capture-safe node fields from a [ResolvedPrivacy] decision.
 * [ViewTreeCapture] and [ViewTreeSignature] must both use this output.
 */
class PrivacySanitizer(
    private val maskEditTextContent: Boolean = true,
    private val passwordPlaceholder: String = "••••",
    private val resolver: PrivacyPolicyResolver = PrivacyPolicyResolver(),
) {
    fun resolve(view: View, inherited: ReplayPrivacyMode): ResolvedPrivacy =
        resolver.resolve(view, inherited)

    fun sanitize(view: View, resolved: ResolvedPrivacy): SanitizedNodeContent {
        if (resolved.mode == ReplayPrivacyMode.Block) {
            return SanitizedNodeContent(
                type = BLOCKED_TYPE,
                text = null,
                resourceId = null,
                traverseChildren = false,
            )
        }

        val type = structuralType(view)
        val text = textFor(view, resolved)
        // Structured capture does not yet emit image resources; when it does,
        // mask/block/password nodes must still force resourceId = null.
        val resourceId: String? = if (isResourceProtected(resolved)) null else null
        return SanitizedNodeContent(
            type = type,
            text = text,
            resourceId = resourceId,
            traverseChildren = true,
        )
    }

    /**
     * Pure text policy used by unit tests and [sanitize].
     * Empty / null raw text stays as-is for stable signatures.
     */
    fun textFor(
        isTextView: Boolean,
        isEditText: Boolean,
        rawText: String?,
        resolved: ResolvedPrivacy,
    ): String? {
        if (!isTextView) return null
        if (resolved.mode == ReplayPrivacyMode.Block) return null

        if (resolved.isPassword) {
            return passwordPlaceholder
        }

        if (rawText.isNullOrEmpty()) return rawText

        if (isEditText) {
            return when (resolved.mode) {
                ReplayPrivacyMode.Unmask -> rawText
                ReplayPrivacyMode.Mask -> passwordPlaceholder
                ReplayPrivacyMode.Default -> if (maskEditTextContent) null else rawText
                ReplayPrivacyMode.Block -> null
            }
        }

        return when (resolved.mode) {
            ReplayPrivacyMode.Mask -> passwordPlaceholder
            else -> rawText
        }
    }

    private fun textFor(view: View, resolved: ResolvedPrivacy): String? {
        if (view !is TextView) return null
        if (resolved.mode == ReplayPrivacyMode.Block) return null
        if (resolved.isPassword) return passwordPlaceholder

        val isEditText = view is EditText
        val content = view.text

        // Empty / null must stay stable without allocating a String copy.
        if (content.isNullOrEmpty()) {
            return if (content == null) null else ""
        }

        // Non-empty protected paths must not call CharSequence.toString().
        if (isEditText) {
            return when (resolved.mode) {
                ReplayPrivacyMode.Unmask -> content.toString()
                ReplayPrivacyMode.Mask -> passwordPlaceholder
                ReplayPrivacyMode.Default -> if (maskEditTextContent) null else content.toString()
                ReplayPrivacyMode.Block -> null
            }
        }

        return when (resolved.mode) {
            ReplayPrivacyMode.Mask -> passwordPlaceholder
            else -> content.toString()
        }
    }

    private fun isResourceProtected(resolved: ResolvedPrivacy): Boolean =
        resolved.mode == ReplayPrivacyMode.Mask ||
            resolved.mode == ReplayPrivacyMode.Block ||
            resolved.isPassword

    companion object {
        const val BLOCKED_TYPE = "blocked"

        fun structuralType(view: View): String = when (view) {
            is EditText -> "editText"
            is Button -> "button"
            is TextView -> "text"
            is ImageView -> "image"
            is RecyclerView -> "recyclerView"
            is ViewGroup -> "container"
            else -> "view"
        }
    }
}
