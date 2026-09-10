package `fun`.abbas.replay.recorder.internal

import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Background [LimitTaskScheduler] for duration/disk work.
 * Disk probes must not run on the main looper.
 * Call [shutdown] when the owning recording session ends.
 */
class ExecutorLimitTaskScheduler(
    threadNamePrefix: String = "replay-limit",
) : LimitTaskScheduler {
    private val threadIndex = AtomicInteger(0)
    private val executor: ScheduledExecutorService = ScheduledThreadPoolExecutor(1) { runnable ->
        Thread(runnable, "$threadNamePrefix-${threadIndex.incrementAndGet()}").apply {
            isDaemon = true
        }
    }.also { pool ->
        // setRemoveOnCancelPolicy is API 21+; legacy minSdk is 19.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            pool.setRemoveOnCancelPolicy(true)
        }
    }
    private val futures = ConcurrentHashMap<Any, ScheduledFuture<*>>()
    private val shutDown = AtomicBoolean(false)

    override fun schedule(delayMs: Long, token: Any, action: () -> Unit) {
        if (shutDown.get()) return
        cancel(token)
        val future = executor.schedule(action, delayMs.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
        futures[token] = future
    }

    override fun cancel(token: Any) {
        futures.remove(token)?.cancel(false)
    }

    override fun cancelAll() {
        for (token in futures.keys.toList()) {
            cancel(token)
        }
    }

    fun shutdown() {
        if (!shutDown.compareAndSet(false, true)) return
        cancelAll()
        executor.shutdownNow()
    }
}

/** Optional HandlerThread-backed scheduler kept for tests that prefer a looper. */
class HandlerThreadLimitTaskScheduler(
    name: String = "replay-limit-handler",
) : LimitTaskScheduler {
    private val thread = HandlerThread(name).also { it.start() }
    private val delegate = HandlerLimitTaskScheduler(Handler(thread.looper))

    override fun schedule(delayMs: Long, token: Any, action: () -> Unit) =
        delegate.schedule(delayMs, token, action)

    override fun cancel(token: Any) = delegate.cancel(token)

    override fun cancelAll() = delegate.cancelAll()

    fun shutdown() {
        cancelAll()
        thread.quitSafely()
    }
}
