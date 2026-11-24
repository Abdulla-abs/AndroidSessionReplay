package `fun`.abbas.replay.recorder.capture

import android.view.View
import android.view.ViewGroup
import `fun`.abbas.replay.recorder.api.ReplayPrivacyMode
import `fun`.abbas.replay.recorder.capture.compose.ReplayComposeRegistry

/**
 * Lightweight hierarchy fingerprint for change detection on the main thread.
 * Hashes only sanitized fields so raw sensitive text never enters the signature.
 */
object ViewTreeSignature {
    fun compute(
        root: View,
        privacy: PrivacySanitizer,
        composeRegistry: ReplayComposeRegistry? = null,
    ): Long {
        var hash = 1L
        fun mix(value: Long) {
            hash = 31L * hash + value
        }

        fun walk(view: View, inherited: ReplayPrivacyMode) {
            val resolved = privacy.resolve(view, inherited)
            val content = privacy.sanitize(view, resolved)

            mix(resolved.mode.ordinal.toLong())
            mix(if (resolved.isPassword) 1L else 0L)
            mix(System.identityHashCode(view).toLong())
            mix(view.visibility.toLong())
            mix(java.lang.Float.floatToIntBits(view.alpha).toLong())
            // Image polling no longer provides incidental scene snapshots. A pure
            // translation/scroll must independently trigger the configured scene cadence.
            mix(java.lang.Float.floatToIntBits(view.translationX).toLong())
            mix(java.lang.Float.floatToIntBits(view.translationY).toLong())
            mix(view.scrollX.toLong())
            mix(view.scrollY.toLong())
            mix(view.left.toLong())
            mix(view.top.toLong())
            mix(view.right.toLong())
            mix(view.bottom.toLong())
            mix(view.width.toLong())
            mix(view.height.toLong())
            mix(content.type.hashCode().toLong())
            mix((content.text?.hashCode() ?: 0).toLong())
            mix((content.resourceId?.hashCode() ?: 0).toLong())

            if (!content.traverseChildren) {
                mix(0L)
                return
            }

            if (view is ViewGroup) {
                mix(view.childCount.toLong())
                val childInherited = PrivacyPolicyResolver.childInherited(resolved)
                for (i in 0 until view.childCount) {
                    walk(view.getChildAt(i), childInherited)
                }
            }

            composeRegistry?.let { registry ->
                if (registry.hasNodesForHost(view)) {
                    mix(registry.signatureForHost(view))
                }
            }
        }

        walk(root, ReplayPrivacyMode.Default)
        composeRegistry?.let { mix(it.dirtyRevision()) }
        return hash
    }
}
