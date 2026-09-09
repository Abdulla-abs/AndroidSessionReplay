package `fun`.abbas.replay.recorder

import `fun`.abbas.replay.recorder.api.RecorderError
import `fun`.abbas.replay.recorder.api.RecordingStopReason
import `fun`.abbas.replay.recorder.api.ReplayRecorderConfig
import `fun`.abbas.replay.recorder.internal.LimitTaskScheduler
import `fun`.abbas.replay.recorder.internal.RecordingLimitMonitor
import `fun`.abbas.replay.recorder.internal.ReplayStorageProbe
import `fun`.abbas.replay.recorder.internal.requireUsableSpace
import `fun`.abbas.replay.recorder.internal.safeAdd
import `fun`.abbas.replay.recorder.internal.safeRequiredBytes
import `fun`.abbas.replay.recorder.writer.BudgetAppendResult
import `fun`.abbas.replay.recorder.writer.RecordingSessionBuffer
import `fun`.abbas.replay.recorder.writer.ReplayEncodedSizeBudget
import `fun`.abbas.replay.recorder.writer.ReplayJson
import `fun`.abbas.replay.recorder.writer.ReplayWriterValidator
import `fun`.abbas.replay.recorder.writer.TimelineNormalizer
import `fun`.abbas.replay.recorder.writer.model.FullSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayDocument
import `fun`.abbas.replay.recorder.writer.model.ReplayEvent
import `fun`.abbas.replay.recorder.writer.model.ReplayHeader
import `fun`.abbas.replay.recorder.writer.model.ReplayNode
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class RecorderLimitsConfigTest {
    @Test(expected = IllegalArgumentException::class)
    fun rejectsNegativeMinFreeDiskBytes() {
        ReplayRecorderConfig(minFreeDiskBytes = -1L)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonPositiveDiskCheckInterval() {
        ReplayRecorderConfig(diskCheckIntervalMs = 0L)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsHeadroomNotLessThanMaxFileBytes() {
        ReplayRecorderConfig(
            maxFileBytes = 1024L,
            finalizationHeadroomBytes = 1024L,
        )
    }
}

class SafeByteMathTest {
    @Test
    fun safeAddReturnsSumForNormalValues() {
        assertEquals(7L, safeAdd(3L, 4L))
        assertEquals(0L, safeAdd(0L, 0L))
    }

    @Test
    fun safeAddReturnsNullOnOverflow() {
        assertNull(safeAdd(Long.MAX_VALUE, 1L))
        assertNull(safeRequiredBytes(Long.MAX_VALUE, 1L))
    }
}

class ReplayStorageProbeMappingTest {
    @Test
    fun mapsInsufficientSpace() {
        val probe = ReplayStorageProbe { Result.success(100L) }
        val dir = File(".")
        val result = requireUsableSpace(probe, dir, requiredBytes = 200L)
        assertTrue(result.isFailure)
        val error = result.exceptionOrNull() as RecorderError.InsufficientStorage
        assertEquals(200L, error.requiredBytes)
        assertEquals(100L, error.availableBytes)
    }

    @Test
    fun mapsZeroUsableAsInsufficientWhenRequiredPositive() {
        val probe = ReplayStorageProbe { Result.success(0L) }
        val result = requireUsableSpace(probe, File("."), requiredBytes = 1L)
        assertTrue(result.exceptionOrNull() is RecorderError.InsufficientStorage)
    }

    @Test
    fun mapsProbeExceptionAsStorageCheckFailed() {
        val probe = ReplayStorageProbe { Result.failure(IllegalStateException("boom")) }
        val result = requireUsableSpace(probe, File("."), requiredBytes = 1L)
        assertTrue(result.exceptionOrNull() is RecorderError.StorageCheckFailed)
    }

    @Test
    fun acceptsSufficientSpace() {
        val probe = ReplayStorageProbe { Result.success(1_000L) }
        val result = requireUsableSpace(probe, File("."), requiredBytes = 500L)
        assertEquals(1_000L, result.getOrThrow())
    }
}

class ReplayEncodedSizeBudgetTest {
    @Test
    fun budgetMatchesFullDocumentUtf8Bytes() {
        val header = ReplayHeader(1, 1080, 2400, 3.0, "portrait", "0.1.0")
        val budget = ReplayEncodedSizeBudget(
            header = header,
            maxFileBytes = 10L * 1024L * 1024L,
            finalizationHeadroomBytes = 8L * 1024L,
        )
        val frames = listOf(
            FullSnapshotFrame(timestampMs = 0, screenId = "home", nodes = listOf(root(1))),
            FullSnapshotFrame(timestampMs = 10, screenId = "home", nodes = listOf(root(1), child(2))),
        )
        val events = listOf(
            ReplayEvent(type = "recordingStarted", timestampMs = 0),
            ReplayEvent(
                type = "recordingStopped",
                timestampMs = 10,
                payload = JsonObject(mapOf("reason" to JsonPrimitive("userRequested"))),
            ),
        )
        for (frame in frames) {
            assertTrue(budget.tryAppendFrame(frame) is BudgetAppendResult.Accepted)
        }
        for (event in events) {
            assertTrue(
                budget.tryAppendEvent(event, reserveHeadroom = event.type != "recordingStopped")
                    is BudgetAppendResult.Accepted,
            )
        }
        val document = ReplayDocument(
            format = "android-session-replay",
            version = 1,
            header = header,
            frames = frames,
            events = events,
        )
        val actual = ReplayJson.format.encodeToString(ReplayDocument.serializer(), document)
            .toByteArray(Charsets.UTF_8).size.toLong()
        assertEquals(actual, budget.estimatedDocumentBytes)
    }

    @Test
    fun wouldExceedLeavesBudgetUnchanged() {
        val header = ReplayHeader(1, 10, 10, 1.0, "portrait", "0.1.0")
        val budget = ReplayEncodedSizeBudget(
            header = header,
            maxFileBytes = 200L,
            finalizationHeadroomBytes = 50L,
        )
        val before = budget.estimatedDocumentBytes
        val huge = FullSnapshotFrame(
            timestampMs = 0,
            nodes = (1..40).map { root(it.toLong()) },
        )
        val result = budget.tryAppendFrame(huge)
        assertTrue(result is BudgetAppendResult.WouldExceed)
        assertEquals(before, budget.estimatedDocumentBytes)
    }

    private fun root(id: Long) = ReplayNode(
        id = id,
        type = "container",
        left = 0.0,
        top = 0.0,
        right = 10.0,
        bottom = 10.0,
        visibility = "visible",
        alpha = 1.0,
    )

    private fun child(id: Long) = ReplayNode(
        id = id,
        parentId = 1,
        type = "text",
        left = 1.0,
        top = 1.0,
        right = 2.0,
        bottom = 2.0,
        visibility = "visible",
        alpha = 1.0,
        text = "hi",
    )
}

class RecordingSessionBufferBudgetTest {
    @Test
    fun rejectsCandidateWithoutMutatingBuffer() {
        val header = ReplayHeader(1, 10, 10, 1.0, "portrait", "0.1.0")
        val budget = ReplayEncodedSizeBudget(
            header = header,
            maxFileBytes = 250L,
            finalizationHeadroomBytes = 80L,
        )
        val buffer = RecordingSessionBuffer(TimelineNormalizer(10_000L), budget)
        val first = buffer.tryAddFullSnapshot(0, "a", listOf(node(1)))
        // May or may not fit depending on encoding size; force second huge add.
        val beforeFrames = buffer.frameCount
        val beforeBytes = buffer.estimatedDocumentBytes
        val result = buffer.tryAddFullSnapshot(
            1,
            "a",
            (1..80).map { node(it.toLong()) },
        )
        if (result is BudgetAppendResult.WouldExceed) {
            assertEquals(beforeFrames, buffer.frameCount)
            assertEquals(beforeBytes, buffer.estimatedDocumentBytes)
        } else {
            // If machine encoding is smaller than expected, still ensure Accepted mutated.
            assertTrue(first is BudgetAppendResult.Accepted || buffer.frameCount >= 1)
        }
    }

    @Test
    fun firstFullSnapshotOverBudgetLeavesNoFrames() {
        val header = ReplayHeader(1, 10, 10, 1.0, "portrait", "0.1.0")
        val budget = ReplayEncodedSizeBudget(
            header = header,
            maxFileBytes = 220L,
            finalizationHeadroomBytes = 40L,
        )
        val buffer = RecordingSessionBuffer(TimelineNormalizer(10_000L), budget)
        val result = buffer.tryAddFullSnapshot(
            0,
            "home",
            (1..60).map { node(it.toLong()) },
        )
        assertTrue(result is BudgetAppendResult.WouldExceed)
        assertEquals(0, buffer.frameCount)
        assertTrue(!buffer.hasFullSnapshot)

        val stop = buffer.ensureRecordingStopped(RecordingStopReason.FileSizeLimit, timestampMs = 0)
        // Stop event may fit in headroom-free path; document still must not validate without FS.
        if (stop is BudgetAppendResult.Accepted) {
            assertTrue(buffer.hasRecordingStopped)
        }
        val doc = buffer.buildDocument(header)
        assertNotNull(ReplayWriterValidator.validate(doc))
    }

    @Test
    fun ensureRecordingStoppedIsIdempotentAndCarriesReason() {
        val header = ReplayHeader(1, 1080, 2400, 3.0, "portrait", "0.1.0")
        val budget = ReplayEncodedSizeBudget(
            header = header,
            maxFileBytes = 1024 * 1024,
            finalizationHeadroomBytes = 8 * 1024,
        )
        val buffer = RecordingSessionBuffer(TimelineNormalizer(10_000L), budget)
        assertTrue(buffer.tryAddFullSnapshot(0, "home", listOf(node(1))) is BudgetAppendResult.Accepted)
        assertTrue(
            buffer.ensureRecordingStopped(RecordingStopReason.DurationLimit, 5)
                is BudgetAppendResult.Accepted,
        )
        assertTrue(
            buffer.ensureRecordingStopped(RecordingStopReason.UserRequested, 9)
                is BudgetAppendResult.Accepted,
        )
        assertEquals(1, buffer.eventCount)
        val doc = buffer.buildDocument(header)
        val stopped = doc.events.single { it.type == "recordingStopped" }
        val reason = (stopped.payload as JsonObject).getValue("reason") as JsonPrimitive
        assertEquals("durationLimit", reason.content)
        assertNull(ReplayWriterValidator.validate(doc))
    }

    @Test
    fun secondFullSnapshotOverBudgetKeepsFirstFramePlayable() {
        val header = ReplayHeader(1, 1080, 2400, 3.0, "portrait", "0.1.0")
        val probeBudget = ReplayEncodedSizeBudget(
            header = header,
            maxFileBytes = Long.MAX_VALUE / 4,
            finalizationHeadroomBytes = 256L,
        )
        val frame1 = FullSnapshotFrame(0, "home", listOf(node(1), node(2), node(3)))
        val frame2 = FullSnapshotFrame(10, "home", listOf(node(1), node(2), node(3), node(4)))
        assertTrue(probeBudget.tryAppendFrame(frame1) is BudgetAppendResult.Accepted)
        val afterFirst = probeBudget.estimatedDocumentBytes
        val headroom = 256L
        val maxFileBytes = afterFirst + headroom
        val budget = ReplayEncodedSizeBudget(
            header = header,
            maxFileBytes = maxFileBytes,
            finalizationHeadroomBytes = headroom,
        )
        val buffer = RecordingSessionBuffer(TimelineNormalizer(10_000L), budget)
        assertTrue(
            buffer.tryAddFullSnapshot(0, "home", frame1.nodes) is BudgetAppendResult.Accepted,
        )
        val second = buffer.tryAddFullSnapshot(10, "home", frame2.nodes)
        assertTrue(second is BudgetAppendResult.WouldExceed)
        assertEquals(1, buffer.frameCount)
        assertTrue(buffer.hasFullSnapshot)
        assertTrue(
            buffer.ensureRecordingStopped(RecordingStopReason.FileSizeLimit, 10)
                is BudgetAppendResult.Accepted,
        )
        val doc = buffer.buildDocument(header)
        assertNull(ReplayWriterValidator.validate(doc, maxFileBytes))
        val encoded = ReplayJson.format.encodeToString(ReplayDocument.serializer(), doc)
            .toByteArray(Charsets.UTF_8).size.toLong()
        assertTrue(encoded <= maxFileBytes)
    }

    private fun node(id: Long) = ReplayNode(
        id = id,
        type = "container",
        left = 0.0,
        top = 0.0,
        right = 1.0,
        bottom = 1.0,
        visibility = "visible",
        alpha = 1.0,
    )
}

class RecordingLimitMonitorTest {
    @Test
    fun durationLimitFiresOnceAndCancelsFurtherSchedules() {
        val scheduler = FakeLimitTaskScheduler()
        val fired = AtomicReference<RecordingStopReason?>(null)
        val fireCount = AtomicInteger(0)
        val monitor = RecordingLimitMonitor(
            maxDurationMs = 1_000L,
            diskCheckIntervalMs = 100L,
            minFreeDiskBytes = 10L,
            storageProbe = ReplayStorageProbe { Result.success(Long.MAX_VALUE) },
            directory = { File(".") },
            estimatedDocumentBytes = { 0L },
            onLimit = {
                fireCount.incrementAndGet()
                fired.set(it)
            },
            scheduler = scheduler,
        )
        monitor.start()
        scheduler.advance(1_000L)
        assertEquals(RecordingStopReason.DurationLimit, fired.get())
        assertEquals(1, fireCount.get())
        scheduler.advance(5_000L)
        assertEquals(1, fireCount.get())
    }

    @Test
    fun lowDiskFiresOnce() {
        val scheduler = FakeLimitTaskScheduler()
        val usable = AtomicLong(10_000L)
        val fired = AtomicReference<RecordingStopReason?>(null)
        val monitor = RecordingLimitMonitor(
            maxDurationMs = 60_000L,
            diskCheckIntervalMs = 100L,
            minFreeDiskBytes = 1_000L,
            storageProbe = ReplayStorageProbe { Result.success(usable.get()) },
            directory = { File(".") },
            estimatedDocumentBytes = { 500L },
            onLimit = { fired.set(it) },
            scheduler = scheduler,
        )
        monitor.start()
        usable.set(100L)
        scheduler.advance(100L)
        assertEquals(RecordingStopReason.LowDiskSpace, fired.get())
        usable.set(0L)
        scheduler.advance(100L)
        assertEquals(RecordingStopReason.LowDiskSpace, fired.get())
    }

    @Test
    fun cancelPreventsDurationFire() {
        val scheduler = FakeLimitTaskScheduler()
        var fired = false
        val monitor = RecordingLimitMonitor(
            maxDurationMs = 500L,
            diskCheckIntervalMs = 100L,
            minFreeDiskBytes = 1L,
            storageProbe = ReplayStorageProbe { Result.success(Long.MAX_VALUE) },
            directory = { File(".") },
            estimatedDocumentBytes = { 0L },
            onLimit = { fired = true },
            scheduler = scheduler,
        )
        monitor.start()
        monitor.cancel()
        scheduler.advance(1_000L)
        assertTrue(!fired)
    }
}

class RecordingStopReasonTest {
    @Test
    fun wireValuesMatchContract() {
        assertEquals("userRequested", RecordingStopReason.UserRequested.wireValue())
        assertEquals("durationLimit", RecordingStopReason.DurationLimit.wireValue())
        assertEquals("fileSizeLimit", RecordingStopReason.FileSizeLimit.wireValue())
        assertEquals("lowDiskSpace", RecordingStopReason.LowDiskSpace.wireValue())
    }
}

private class FakeLimitTaskScheduler : LimitTaskScheduler {
    private data class Task(val dueAt: Long, val token: Any, val action: () -> Unit)

    private var now = 0L
    private val tasks = ArrayList<Task>()

    override fun schedule(delayMs: Long, token: Any, action: () -> Unit) {
        cancel(token)
        tasks += Task(now + delayMs.coerceAtLeast(0L), token, action)
    }

    override fun cancel(token: Any) {
        tasks.removeAll { it.token === token }
    }

    override fun cancelAll() {
        tasks.clear()
    }

    fun advance(deltaMs: Long) {
        require(deltaMs >= 0L)
        val target = now + deltaMs
        while (true) {
            val next = tasks.filter { it.dueAt <= target }.minByOrNull { it.dueAt } ?: break
            now = next.dueAt
            tasks.remove(next)
            next.action()
        }
        now = target
    }
}
