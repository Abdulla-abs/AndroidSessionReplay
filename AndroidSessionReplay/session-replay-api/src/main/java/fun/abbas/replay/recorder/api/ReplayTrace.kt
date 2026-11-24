package `fun`.abbas.replay.recorder.api

/** Recorder diagnostics. No sections or lambda allocations when system tracing is disabled. */
inline fun <T> replayTrace(name: String, block: () -> T): T {
    val enabled = android.os.Build.VERSION.SDK_INT >= 29 && android.os.Trace.isEnabled()
    if (enabled) android.os.Trace.beginSection(name)
    return try { block() } finally { if (enabled) android.os.Trace.endSection() }
}
