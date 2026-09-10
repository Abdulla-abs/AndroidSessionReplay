package `fun`.abbas.replay.recorder.internal

import `fun`.abbas.replay.recorder.api.TimingStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TimingHistogramTest {
    @Test
    fun emptySnapshotIsZero() {
        assertEquals(TimingStats.EMPTY, TimingHistogram().snapshot())
    }

    @Test
    fun aggregatesAverageAndPercentiles() {
        val histogram = TimingHistogram()
        // 1ms, 2ms, 3ms, 4ms, 10ms in nanoseconds
        listOf(1L, 2L, 3L, 4L, 10L).forEach { ms ->
            histogram.record(ms * 1_000_000L)
        }
        val stats = histogram.snapshot()
        assertEquals(5L, stats.count)
        assertEquals(4.0, stats.averageMs, 0.001)
        assertEquals(3.0, stats.p50Ms, 0.001)
        // Nearest lower rank: floor((n-1)*0.95) = 3 → 4ms for [1,2,3,4,10]
        assertEquals(4.0, stats.p95Ms, 0.001)
        assertEquals(10.0, stats.maxMs, 0.001)
    }

    @Test
    fun reservoirKeepsBoundedSizeAndFullCount() {
        val histogram = TimingHistogram(maxSamples = 3)
        repeat(10) { histogram.record(1_000_000L) }
        val stats = histogram.snapshot()
        assertEquals(10L, stats.count)
        assertEquals(3, histogram.reservoirSizeForTest())
        assertTrue(stats.averageMs > 0.0)
        assertEquals(1.0, stats.maxMs, 0.001)
    }

    @Test
    fun reservoirAcceptsLateSamplesAfterCapacity() {
        val histogram = TimingHistogram(maxSamples = 8)
        // Fill with fast samples, then flood with slow ones so reservoir must include some late values.
        repeat(8) { histogram.record(1_000_000L) }
        repeat(200) { histogram.record(50_000_000L) }
        val stats = histogram.snapshot()
        assertEquals(208L, stats.count)
        assertEquals(8, histogram.reservoirSizeForTest())
        assertEquals(50.0, stats.maxMs, 0.001)
        // With Algorithm R after many late 50ms samples, p95 should not stay at the early 1ms cluster.
        assertTrue(
            "expected late degradation reflected in p95, was ${stats.p95Ms}",
            stats.p95Ms >= 40.0,
        )
    }
}
