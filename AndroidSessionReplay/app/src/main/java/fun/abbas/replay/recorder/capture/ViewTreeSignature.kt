package `fun`.abbas.replay.recorder.capture

import android.view.View
import android.view.ViewGroup
import android.widget.TextView

/**
 * Lightweight hierarchy fingerprint for change detection on the main thread.
 */
object ViewTreeSignature {
    fun compute(root: View, privacyMask: PrivacyMask): Long {
        var hash = 1L
        fun mix(value: Long) {
            hash = 31L * hash + value
        }

        fun walk(view: View) {
            if (privacyMask.isBlocked(view)) {
                mix(0L)
                return
            }
            mix(System.identityHashCode(view).toLong())
            mix(view.visibility.toLong())
            mix(java.lang.Float.floatToIntBits(view.alpha).toLong())
            mix(view.left.toLong())
            mix(view.top.toLong())
            mix(view.right.toLong())
            mix(view.bottom.toLong())
            mix(view.width.toLong())
            mix(view.height.toLong())
            if (view is TextView) {
                val text = privacyMask.textFor(view)
                mix((text?.hashCode() ?: 0).toLong())
            }
            if (view is ViewGroup) {
                mix(view.childCount.toLong())
                for (i in 0 until view.childCount) {
                    walk(view.getChildAt(i))
                }
            }
        }

        walk(root)
        return hash
    }
}
