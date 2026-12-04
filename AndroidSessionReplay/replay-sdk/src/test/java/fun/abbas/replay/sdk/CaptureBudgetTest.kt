package `fun`.abbas.replay.sdk

import org.junit.Assert.*
import org.junit.Test

class CaptureBudgetTest {
    @Test fun slowSamplesYieldAndNeverScheduleCatchUp() {
        val budget = CaptureBudget(8)
        assertFalse(budget.exhausted(7_999_999))
        assertTrue(budget.exhausted(8_000_000))
        assertEquals(100L, budget.delayAfter(8_000_000))
        assertEquals(160L, budget.delayAfter(40_000_000))
        assertEquals(1_000L, budget.delayAfter(5_000_000_000))
        assertThrows(IllegalArgumentException::class.java) { CaptureBudget(0) }
    }

    @Test fun writerBacklogDefersSamplingUntilItDrains() {
        val queue = CaptureQueue(false)
        repeat(4) { assertTrue(queue.offer(Work.Event(it.toLong(), "event"))) }
        assertTrue(queue.hasBackpressure())
        val active = checkNotNull(queue.take())
        assertTrue(queue.hasBackpressure())
        queue.complete(active)
        assertFalse(queue.hasBackpressure())
        queue.abort()
        assertTrue(queue.hasBackpressure())
    }
}
