package `fun`.abbas.replay.sdk

/** Main-thread gate. Keep a fallback for changes that do not invalidate a View. */
internal class CaptureCadence {
    private var dirty = true
    private var lastSample: Long? = null

    fun invalidate() { dirty = true }

    fun shouldSample(now: Long): Boolean {
        val last = lastSample
        if (!dirty && last != null && now - last < 1_000L) return false
        dirty = false
        lastSample = now
        return true
    }
}
