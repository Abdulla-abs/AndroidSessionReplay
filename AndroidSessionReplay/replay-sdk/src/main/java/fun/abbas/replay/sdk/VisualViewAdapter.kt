package `fun`.abbas.replay.sdk

import android.view.View
import `fun`.abbas.replay.format.VisualElement
import `fun`.abbas.replay.recorder.api.ReplayPrivacyMode

/**
 * Optional UI integration, called synchronously on the main thread for visible ViewGroup hosts.
 * Null means this adapter does not own the View; a list replaces traversal of its children.
 * Return detached elements in screen coordinates and drawing order. IDs must be unique within
 * this View, stable while attached, and in 2..32767. Never return private text or pixels.
 * Native ancestor clips and alpha are applied by the SDK. Block/secure hosts are never called.
 */
fun interface VisualViewAdapter {
    fun capture(view: View, inheritedPrivacy: ReplayPrivacyMode): List<VisualElement>?
}
