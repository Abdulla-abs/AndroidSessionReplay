package `fun`.abbas.replay.recorder.internal

import android.app.Activity
import android.view.Window
import `fun`.abbas.replay.recorder.api.ReplayWindowType
import java.lang.ref.WeakReference

/**
 * Tracks capture-eligible windows for the process-scoped SDK.
 * M1 registers Activity windows automatically; Dialog/Popup use explicit attach.
 */
internal class WindowRegistry {
    private val lock = Any()
    private val entries = LinkedHashMap<Int, WindowEntry>()

    fun attach(
        window: Window,
        name: String,
        type: ReplayWindowType,
        activity: Activity?,
    ) {
        synchronized(lock) {
            entries[System.identityHashCode(window)] = WindowEntry(
                windowRef = WeakReference(window),
                name = name,
                type = type,
                activityRef = activity?.let { WeakReference(it) },
                active = true,
            )
        }
    }

    fun markInactive(window: Window) {
        synchronized(lock) {
            entries[System.identityHashCode(window)]?.active = false
        }
    }

    fun detach(window: Window) {
        synchronized(lock) {
            entries.remove(System.identityHashCode(window))
        }
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
        }
    }

    fun snapshot(): List<WindowEntry> = synchronized(lock) {
        entries.values.mapNotNull { entry ->
            val window = entry.windowRef.get() ?: return@mapNotNull null
            entry.copy(windowRef = WeakReference(window))
        }
    }

    data class WindowEntry(
        val windowRef: WeakReference<Window>,
        val name: String,
        val type: ReplayWindowType,
        val activityRef: WeakReference<Activity>?,
        var active: Boolean,
    )
}
