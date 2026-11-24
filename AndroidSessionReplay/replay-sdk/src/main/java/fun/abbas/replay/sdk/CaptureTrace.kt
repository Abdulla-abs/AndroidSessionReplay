package `fun`.abbas.replay.sdk

import android.annotation.TargetApi
import android.os.Build
import android.os.Trace

internal inline fun <T> captureTrace(section: String, action: () -> T): T {
    if (Build.VERSION.SDK_INT < 29 || !TraceApi29.enabled()) return action()
    Trace.beginSection(section)
    try {
        return action()
    } finally {
        Trace.endSection()
    }
}

@TargetApi(29)
internal object TraceApi29 {
    fun enabled() = Trace.isEnabled()
}
