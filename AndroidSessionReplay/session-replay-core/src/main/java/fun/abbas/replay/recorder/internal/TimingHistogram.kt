package `fun`.abbas.replay.recorder.internal

import `fun`.abbas.replay.recorder.api.TimingStats
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.atomic.AtomicLong

/**
 * Aggregate-only timing collector for recorder diagnostics.
 *
 * Uses Algorithm R reservoir sampling so p50/p95 remain representative across
 * long soak runs, not only the earliest samples. Never logs per sample.
 */
class TimingHistogram(
    private val maxSamples: Int = DEFAULT_MAX_SAMPLES,
) {
    init {
        require(maxSamples > 0) { "maxSamples must be > 0" }
    }

    private val lock = Any()
    private val samples = LongArray(maxSamples)
    private var reservoirSize = 0
    private val count = AtomicLong(0)
    private val sumNs = AtomicLong(0)
    private val maxNs = AtomicLong(0)

    fun record(durationNs: Long) {
        val safe = durationNs.coerceAtLeast(0L)
        val observed = count.incrementAndGet()
        sumNs.addAndGet(safe)
        maxNs.accumulateAndGet(safe) { a, b -> maxOf(a, b) }
        synchronized(lock) {
            if (reservoirSize < maxSamples) {
                samples[reservoirSize] = safe
                reservoirSize += 1
            } else {
                // Algorithm R: replace reservoir[j] with probability maxSamples / observed.
                val j = ThreadLocalRandom.current().nextLong(observed)
                if (j < maxSamples) {
                    samples[j.toInt()] = safe
                }
            }
        }
    }

    fun snapshot(): TimingStats {
        val total = count.get()
        if (total == 0L) {
            return TimingStats.EMPTY
        }
        val sum = sumNs.get()
        val max = maxNs.get()
        val sorted = synchronized(lock) {
            samples.copyOf(reservoirSize).also { it.sort() }
        }
        return TimingStats(
            count = total,
            averageMs = nsToMs(sum.toDouble() / total.toDouble()),
            p50Ms = percentileMs(sorted, 0.50),
            p95Ms = percentileMs(sorted, 0.95),
            maxMs = nsToMs(max.toDouble()),
        )
    }

    fun reset() {
        count.set(0)
        sumNs.set(0)
        maxNs.set(0)
        synchronized(lock) {
            reservoirSize = 0
            samples.fill(0L)
        }
    }

    /** Test helper: number of samples retained in the reservoir. */
    internal fun reservoirSizeForTest(): Int = synchronized(lock) { reservoirSize }

    private fun percentileMs(sortedNs: LongArray, percentile: Double): Double {
        if (sortedNs.isEmpty()) return 0.0
        val index = ((sortedNs.size - 1) * percentile).toInt().coerceIn(0, sortedNs.lastIndex)
        return nsToMs(sortedNs[index].toDouble())
    }

    private fun nsToMs(ns: Double): Double = ns / 1_000_000.0

    companion object {
        const val DEFAULT_MAX_SAMPLES = 50_000
    }
}
