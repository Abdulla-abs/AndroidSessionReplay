package `fun`.abbas.replay.recorder.writer

import `fun`.abbas.replay.recorder.capture.CapturedTree
import `fun`.abbas.replay.recorder.internal.OfferResult
import `fun`.abbas.replay.recorder.internal.RecorderTask
import `fun`.abbas.replay.recorder.internal.RecordingTaskQueue
import `fun`.abbas.replay.recorder.writer.model.FullSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayDocument
import `fun`.abbas.replay.recorder.writer.model.ReplayEvent
import `fun`.abbas.replay.recorder.writer.model.ReplayHeader
import `fun`.abbas.replay.recorder.writer.model.ReplayNode
import `fun`.abbas.replay.recorder.writer.model.ReplayResource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import `fun`.abbas.replay.recorder.writer.BudgetAppendResult
import `fun`.abbas.replay.recorder.writer.ReplayEncodedSizeBudget
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

class TimelineNormalizerTest {
    @Test
    fun clampsNegativeAndEnforcesNonDecreasing() {
        val normalizer = TimelineNormalizer(maxDurationMs = 10_000L)
        assertEquals(0L, normalizer.normalizeFrame(-5L))
        assertEquals(10L, normalizer.normalizeFrame(10L))
        assertEquals(10L, normalizer.normalizeFrame(3L))
        assertEquals(0L, normalizer.normalizeEvent(-1L))
        assertEquals(5L, normalizer.normalizeEvent(5L))
        assertEquals(5L, normalizer.normalizeEvent(1L))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsBeyondMaxDuration() {
        TimelineNormalizer(100L).normalizeFrame(101L)
    }
}

class ReplayWriterValidatorTest {
    @Test
    fun acceptsValidMinimalDocument() {
        assertNull(ReplayWriterValidator.validate(validDocument()))
    }

    @Test
    fun rejectsDocumentWithoutFullSnapshot() {
        val doc = validDocument().copy(frames = emptyList())
        val error = ReplayWriterValidator.validate(doc)
        assertNotNull(error)
        assertTrue(error!!.contains("Full Snapshot"))
    }

    @Test
    fun rejectsDuplicateNodeIds() {
        val doc = validDocument().copy(
            frames = listOf(
                FullSnapshotFrame(
                    timestampMs = 0,
                    nodes = listOf(
                        ReplayNode(
                            id = 1,
                            type = "container",
                            left = 0.0,
                            top = 0.0,
                            right = 10.0,
                            bottom = 10.0,
                            visibility = "visible",
                            alpha = 1.0,
                            children = emptyList(),
                        ),
                        ReplayNode(
                            id = 1,
                            type = "text",
                            left = 0.0,
                            top = 0.0,
                            right = 1.0,
                            bottom = 1.0,
                            visibility = "visible",
                            alpha = 1.0,
                        ),
                    ),
                ),
            ),
        )
        assertNotNull(ReplayWriterValidator.validate(doc))
    }

    @Test
    fun rejectsOutOfOrderFrames() {
        val doc = validDocument().copy(
            frames = listOf(
                FullSnapshotFrame(timestampMs = 10, nodes = listOf(rootNode())),
                FullSnapshotFrame(timestampMs = 5, nodes = listOf(rootNode())),
            ),
        )
        assertNotNull(ReplayWriterValidator.validate(doc))
    }

    @OptIn(ExperimentalEncodingApi::class)
    @Test
    fun rejectsResourceByteSizeMismatch() {
        val bytes = byteArrayOf(1, 2, 3)
        val doc = validDocument().copy(
            resources = listOf(
                ReplayResource(
                    id = "img",
                    type = "image",
                    mimeType = "image/png",
                    width = 1,
                    height = 1,
                    byteSize = 99,
                    data = Base64.encode(bytes),
                ),
            ),
        )
        assertNotNull(ReplayWriterValidator.validate(doc))
    }

    private fun validDocument(): ReplayDocument = ReplayDocument(
        format = "android-session-replay",
        version = 1,
        header = ReplayHeader(
            createdAtMs = 1,
            screenWidthPx = 1080,
            screenHeightPx = 2400,
            density = 3.0,
            orientation = "portrait",
            recorderVersion = "0.1.0",
        ),
        frames = listOf(FullSnapshotFrame(timestampMs = 0, nodes = listOf(rootNode()))),
        events = listOf(ReplayEvent(type = "recordingStarted", timestampMs = 0)),
    )

    private fun rootNode() = ReplayNode(
        id = 1,
        parentId = null,
        type = "container",
        left = 0.0,
        top = 0.0,
        right = 100.0,
        bottom = 200.0,
        visibility = "visible",
        alpha = 1.0,
        children = emptyList(),
    )
}

class RecordingSessionBufferTest {
    @Test
    fun normalizesAndCountsFramesAndEvents() {
        val header = ReplayHeader(1, 100, 200, 2.0, "portrait", "0.1.0")
        val budget = ReplayEncodedSizeBudget(
            header = header,
            maxFileBytes = 1024 * 1024,
            finalizationHeadroomBytes = 8 * 1024,
        )
        val buffer = RecordingSessionBuffer(TimelineNormalizer(10_000L), budget)
        assertTrue(buffer.tryAddFullSnapshot(0, "home", listOf(root())) is BudgetAppendResult.Accepted)
        assertTrue(buffer.tryAddEvent("click", 5) is BudgetAppendResult.Accepted)
        assertTrue(buffer.tryAddFullSnapshot(2, "home", listOf(root())) is BudgetAppendResult.Accepted)
        assertEquals(2, buffer.frameCount)
        assertEquals(1, buffer.eventCount)
        val doc = buffer.buildDocument(header)
        assertEquals(0L, (doc.frames[0] as FullSnapshotFrame).timestampMs)
        assertEquals(2L, (doc.frames[1] as FullSnapshotFrame).timestampMs)
        assertNull(ReplayWriterValidator.validate(doc))
    }

    private fun root() = ReplayNode(
        id = 1,
        type = "container",
        left = 0.0,
        top = 0.0,
        right = 10.0,
        bottom = 10.0,
        visibility = "visible",
        alpha = 1.0,
    )
}

class AtomicReplayFileWriterTest {
    @Test
    fun writesValidatedReplayAtomically() {
        val dir = kotlin.io.path.createTempDirectory(prefix = "replay-out").toFile()
        try {
            val output = `fun`.abbas.replay.recorder.api.ReplayOutput(dir, "sample.replay")
            val document = ReplayDocument(
                format = "android-session-replay",
                version = 1,
                header = ReplayHeader(1, 1080, 2400, 3.0, "portrait", "0.1.0"),
                frames = listOf(
                    FullSnapshotFrame(
                        timestampMs = 0,
                        nodes = listOf(
                            ReplayNode(
                                id = 1,
                                type = "container",
                                left = 0.0,
                                top = 0.0,
                                right = 10.0,
                                bottom = 10.0,
                                visibility = "visible",
                                alpha = 1.0,
                            ),
                        ),
                    ),
                ),
            )
            val result = AtomicReplayFileWriter(maxFileBytes = 1024 * 1024).write(document, output)
            assertTrue(result.isSuccess)
            val file = result.getOrThrow()
            assertTrue(file.exists())
            assertTrue(file.name.endsWith(".replay"))
            assertTrue(!output.tempFile.exists())
            val json = file.readText()
            assertTrue(json.contains("\"type\":\"full\""))
            val decoded = ReplayJson.format.decodeFromString(ReplayDocument.serializer(), json)
            assertEquals("android-session-replay", decoded.format)
            assertEquals(1, decoded.frames.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun keepsTempAndLeavesFinalUntouchedWhenValidationFails() {
        val dir = kotlin.io.path.createTempDirectory(prefix = "replay-invalid").toFile()
        try {
            val output = `fun`.abbas.replay.recorder.api.ReplayOutput(dir, "sample.replay")
            val existing = "previous-content"
            output.finalFile.writeText(existing)
            val invalid = ReplayDocument(
                format = "wrong-format",
                version = 1,
                header = ReplayHeader(1, 1080, 2400, 3.0, "portrait", "0.1.0"),
                frames = listOf(
                    FullSnapshotFrame(
                        timestampMs = 0,
                        nodes = listOf(
                            ReplayNode(
                                id = 1,
                                type = "container",
                                left = 0.0,
                                top = 0.0,
                                right = 10.0,
                                bottom = 10.0,
                                visibility = "visible",
                                alpha = 1.0,
                            ),
                        ),
                    ),
                ),
            )
            val result = AtomicReplayFileWriter(maxFileBytes = 1024 * 1024).write(invalid, output)
            assertTrue(result.isFailure)
            assertEquals(existing, output.finalFile.readText())
            assertTrue(!output.tempFile.exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}

class RecordingTaskQueueTest {
    private val tree = CapturedTree("s", emptyList())

    @Test
    fun dropsNonCriticalWhenFull() {
        val queue = RecordingTaskQueue(capacity = 1)
        assertEquals(
            OfferResult.Accepted,
            queue.offer(RecorderTask.FullSnapshot(0, tree, critical = false)),
        )
        assertEquals(
            OfferResult.DroppedSample,
            queue.offer(RecorderTask.FullSnapshot(1, tree, critical = false)),
        )
        assertEquals(1L, queue.droppedSampleCount)
        assertEquals(1, queue.size)
    }

    @Test
    fun criticalEvictsNonCriticalInsteadOfGrowing() {
        val queue = RecordingTaskQueue(capacity = 1)
        assertEquals(
            OfferResult.Accepted,
            queue.offer(RecorderTask.FullSnapshot(0, tree, critical = false)),
        )
        assertEquals(
            OfferResult.Accepted,
            queue.offer(RecorderTask.Event("recordingPaused", 2, critical = true)),
        )
        assertEquals(1L, queue.droppedSampleCount)
        assertEquals(1, queue.size)
        val polled = queue.poll(100)
        assertTrue(polled is RecorderTask.Event)
        assertEquals("recordingPaused", (polled as RecorderTask.Event).type)
    }

    @Test
    fun rejectsCriticalWhenQueueIsFullOfCriticalTasks() {
        val queue = RecordingTaskQueue(capacity = 1)
        assertEquals(
            OfferResult.Accepted,
            queue.offer(RecorderTask.Event("recordingStarted", 0, critical = true)),
        )
        assertEquals(
            OfferResult.RejectedCritical,
            queue.offer(RecorderTask.Event("recordingPaused", 1, critical = true)),
        )
        assertEquals(1, queue.size)
    }

    @Test
    fun tracksPeakAndRejectedCriticalCount() {
        val queue = RecordingTaskQueue(capacity = 2)
        assertEquals(
            OfferResult.Accepted,
            queue.offer(RecorderTask.Event("a", 0, critical = true)),
        )
        assertEquals(
            OfferResult.Accepted,
            queue.offer(RecorderTask.Event("b", 1, critical = true)),
        )
        assertEquals(2, queue.peak)
        assertEquals(
            OfferResult.RejectedCritical,
            queue.offer(RecorderTask.Event("c", 2, critical = true)),
        )
        assertEquals(1L, queue.rejectedCriticalCount)
        assertEquals(2, queue.size)
        assertEquals(2, queue.peak)
    }
}
