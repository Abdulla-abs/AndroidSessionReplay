package `fun`.abbas.replay.recorder.internal

import android.os.Handler

/** [LimitTaskScheduler] backed by a [Handler] (typically the main looper). */
class HandlerLimitTaskScheduler(
    private val handler: Handler,
) : LimitTaskScheduler {
    private val runnables = LinkedHashMap<Any, Runnable>()

    override fun schedule(delayMs: Long, token: Any, action: () -> Unit) {
        cancel(token)
        val runnable = Runnable { action() }
        runnables[token] = runnable
        handler.postDelayed(runnable, delayMs.coerceAtLeast(0L))
    }

    override fun cancel(token: Any) {
        val runnable = runnables.remove(token) ?: return
        handler.removeCallbacks(runnable)
    }

    override fun cancelAll() {
        for (runnable in runnables.values) {
            handler.removeCallbacks(runnable)
        }
        runnables.clear()
    }
}
