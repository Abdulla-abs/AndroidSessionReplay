package `fun`.abbas.replay.recorder

import `fun`.abbas.replay.recorder.capture.CapturedTree
import `fun`.abbas.replay.recorder.capture.image.*
import `fun`.abbas.replay.recorder.internal.*
import org.junit.Assert.*
import org.junit.Test

class ImageUpdateQueueTest {
    @Test fun rejectedEvictedAndClearedImageUpdatesReleaseTheirBudget() {
        for (action in listOf("reject", "evict", "clear", "shutdown")) {
            val budget = ImageCaptureBudget()
            assertTrue(budget.reserve())
            val reference = ImageReference().apply { pending = true }
            val sample = ImageSample(reference, null, 0, 0, reference.privacyRevision, { true }, budget)
            val task = RecorderTask.ImageUpdate(0, CapturedTree(null, emptyList()), CapturedImages(emptyMap(), listOf(sample), true))
            val queue = RecordingTaskQueue(1)
            when (action) {
                "reject" -> { queue.offer(RecorderTask.Event("filled",0)); queue.offer(task) }
                "evict" -> { queue.offer(task); queue.offer(RecorderTask.Event("critical",0)) }
                "clear" -> { queue.offer(task); queue.clear() }
                "shutdown" -> { queue.requestShutdown(); queue.offer(task) }
            }
            assertFalse(action, reference.pending)
            assertTrue(action, budget.reserve())
            assertTrue(action, budget.reserve())
            assertFalse("Must not release twice: $action", budget.reserve())
        }
    }
}
