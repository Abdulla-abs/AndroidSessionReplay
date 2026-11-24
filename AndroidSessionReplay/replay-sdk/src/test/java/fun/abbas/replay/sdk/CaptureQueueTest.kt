package `fun`.abbas.replay.sdk

import `fun`.abbas.replay.format.VisualEndReason
import `fun`.abbas.replay.format.VisualScene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureQueueTest {
    @Test(timeout = 5000)
    fun abortWakesWaitingConsumerAndRejectsLaterWork() {
        val queue = CaptureQueue(collectDiagnostics = true)
        val entered = java.util.concurrent.CountDownLatch(1)
        val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            val result = executor.submit<Work?> { entered.countDown(); queue.take() }
            assertTrue(entered.await(2, java.util.concurrent.TimeUnit.SECONDS))
            queue.abort()
            assertNull(result.get(2, java.util.concurrent.TimeUnit.SECONDS))
            assertNull(queue.endReason())
            assertFalse(queue.offer(Work.Event(0, "after abort")))
        } finally { executor.shutdownNow() }
    }

    @Test
    fun abortDiscardsPendingWorkButAllowsActiveWorkToComplete() {
        val queue = CaptureQueue(collectDiagnostics = true)
        val active = Work.Event(0, "active")
        assertTrue(queue.offer(active))
        assertSame(active, queue.take())
        assertTrue(queue.offer(Work.Event(1, "pending")))
        queue.finish(VisualEndReason.Stopped)
        queue.abort()
        queue.complete(active)
        assertNull(queue.take())
        assertNull(queue.endReason())
        assertFalse(queue.offer(Work.Event(2, "late")))
    }

    @Test
    fun countsTheActiveItemAndDrainsTheAcceptedPrefix() {
        val queue = CaptureQueue(collectDiagnostics = true)
        val first = Work.Event(0, "first")
        assertTrue(queue.offer(first))
        assertSame(first, queue.take())
        val pending = List(31) { index -> Work.Event(index + 1L, "pending") }
        pending.forEach { assertTrue(queue.offer(it)) }
        assertFalse(queue.offer(Work.Event(32, "overflow")))
        assertEquals(32, queue.diagnostics(Diagnostics()).peakQueueItems)

        queue.finish(VisualEndReason.QueueOverflow)
        queue.complete(first)
        assertFalse(queue.offer(Work.Event(33, "after stop")))
        pending.forEach {
            assertSame(it, queue.take())
            queue.complete(it)
        }
        assertNull(queue.take())
        assertEquals(VisualEndReason.QueueOverflow, queue.endReason())
    }

    @Test
    fun chargesTheActiveBytesUntilCompletion() {
        val queue = CaptureQueue(collectDiagnostics = true)
        val capture = CapturedScene(VisualScene(1, 1, emptyList()), emptyMap(), bytes = 4 * 1024 * 1024)
        val active = Work.Scene(0, capture)
        assertTrue(queue.offer(active))
        assertSame(active, queue.take())
        assertTrue(queue.offer(Work.Scene(1, capture)))
        val event = Work.Event(2, "bytes over budget")
        assertFalse(queue.offer(event))
        assertEquals(8 * 1024 * 1024, queue.diagnostics(Diagnostics()).peakQueueBytes)
        queue.complete(active)
        assertTrue(queue.offer(event))
        queue.abort()
        assertNull(queue.take())
    }
}
