package `fun`.abbas.replay.sdk

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class CaptureMailboxTest {
    @Test fun boundedFifoWrapsAndClearsOnClose() {
        val mailbox = CaptureMailbox<Any>(2)
        val first = Any()
        val second = Any()
        val third = Any()
        assertTrue(mailbox.offer(first))
        assertTrue(mailbox.offer(second))
        assertFalse(mailbox.offer(third))
        assertSame(first, mailbox.poll())
        assertTrue(mailbox.offer(third))
        assertSame(second, mailbox.poll())
        assertSame(third, mailbox.poll())
        assertNull(mailbox.poll())
        assertTrue(mailbox.offer(first))
        mailbox.close()
        assertTrue(mailbox.isClosed)
        assertNull(mailbox.poll())
        assertFalse(mailbox.offer(second))
    }

    @Test(timeout = 10_000) fun concurrentHandoffPreservesOrderWithoutDroppingResults() {
        val mailbox = CaptureMailbox<Int>(2)
        val executor = Executors.newSingleThreadExecutor()
        try {
            val producer = executor.submit {
                for (value in 0 until 100_000) while (!mailbox.offer(value)) Thread.yield()
            }
            for (expected in 0 until 100_000) {
                var actual = mailbox.poll()
                while (actual == null) { Thread.yield(); actual = mailbox.poll() }
                assertEquals(expected, actual)
            }
            producer.get(2, TimeUnit.SECONDS)
            assertNull(mailbox.poll())
        } finally { executor.shutdownNow() }
    }

    @Test(timeout = 10_000) fun closingDuringPublicationRejectsOrClearsEveryLateResult() {
        val executor = Executors.newSingleThreadExecutor()
        try {
            repeat(1_000) {
                val mailbox = CaptureMailbox<Any>(2)
                val start = CountDownLatch(1)
                val producer = executor.submit { start.await(); mailbox.offer(Any()) }
                start.countDown()
                mailbox.close()
                producer.get(2, TimeUnit.SECONDS)
                assertNull(mailbox.poll())
                assertFalse(mailbox.offer(Any()))
            }
        } finally { executor.shutdownNow() }
    }
}
