package `fun`.abbas.replay.recorder.api

import android.view.MotionEvent

/**
 * Host-owned handle for an attached Dialog / Popup window.
 *
 * Call [detach] from the host dismiss listener when possible. Detach is idempotent:
 * calling it more than once, after a newer attach replaced this window, or after
 * recording stop/release, is safe and will not tear down a newer session.
 *
 * Popup sessions also best-effort auto-detach after a deferred confirm when the
 * content view stays detached (host forgot dismiss hook). Dialog sessions do **not**
 * auto-detach on decor detach — always call [detach] from the dismiss path.
 *
 * Popup touch recording defaults to **manual forwarding**: unless attach was requested with
 * automatic capture, forward content touches via [onTouch]. Prefer forwarding from a
 * content-root listener; child Views that consume events will not reach a root listener.
 */
interface ReplayWindowBinding {
    val windowId: String

    /** Removes this window from the active scene. Safe to call repeatedly. */
    fun detach()

    /**
     * Forward Popup content touches when automatic capture is disabled.
     * No-op after [detach], after a newer attach for the same window, or after
     * the recording session ends.
     */
    fun onTouch(event: MotionEvent) = Unit
}
