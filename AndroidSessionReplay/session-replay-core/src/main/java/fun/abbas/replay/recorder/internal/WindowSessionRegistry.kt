package `fun`.abbas.replay.recorder.internal

/** Owns capture sessions for all windows in one recording. Main-thread only. */
internal class WindowSessionRegistry<S : Any> {
    private val sessions = LinkedHashMap<String, S>()

    fun put(windowId: String, session: S): S? = sessions.put(windowId, session)

    fun get(windowId: String): S? = sessions[windowId]

    fun remove(windowId: String): S? = sessions.remove(windowId)

    fun values(): List<S> = sessions.values.toList()

    fun ids(): List<String> = sessions.keys.toList()

    fun clear(onRemove: (S) -> Unit = {}) {
        sessions.values.toList().forEach(onRemove)
        sessions.clear()
    }
}
