package `fun`.abbas.replay.recorder.api

/**
 * Explicit opt-in capture scope for one Recorder session.
 * Pass this into [Modifier.replayCapture] / [Modifier.replayLazyListCapture];
 * do not look it up via a global CompositionLocal.
 */
interface ReplayComposeCaptureScope {
    val isActive: Boolean

    fun markDirty(reason: ReplayComposeDirtyReason)

    fun unregister(key: String)
}
