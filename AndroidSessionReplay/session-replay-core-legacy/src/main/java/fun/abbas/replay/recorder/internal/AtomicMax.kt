package `fun`.abbas.replay.recorder.internal

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** CAS helpers that avoid API 24+ [AtomicInteger.accumulateAndGet] / lambdas on Dalvik. */
internal object AtomicMax {
    fun setMax(target: AtomicInteger, value: Int) {
        while (true) {
            val current = target.get()
            if (value <= current) return
            if (target.compareAndSet(current, value)) return
        }
    }

    fun setMax(target: AtomicLong, value: Long) {
        while (true) {
            val current = target.get()
            if (value <= current) return
            if (target.compareAndSet(current, value)) return
        }
    }
}
