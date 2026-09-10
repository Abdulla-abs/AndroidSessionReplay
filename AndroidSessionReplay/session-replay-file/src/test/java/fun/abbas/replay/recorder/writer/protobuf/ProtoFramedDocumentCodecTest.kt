package `fun`.abbas.replay.recorder.writer.protobuf

import `fun`.abbas.replay.recorder.writer.ReplayWriterValidator
import `fun`.abbas.replay.recorder.writer.model.DiffSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.FullSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.NodeChanges
import `fun`.abbas.replay.recorder.writer.model.ReplayDocument
import `fun`.abbas.replay.recorder.writer.model.ReplayEvent
import `fun`.abbas.replay.recorder.writer.model.ReplayHeader
import `fun`.abbas.replay.recorder.writer.model.ReplayNode
import `fun`.abbas.replay.recorder.writer.model.ReplayResource
import `fun`.abbas.replay.recorder.writer.model.ScreenshotFrame
import `fun`.abbas.replay.recorder.writer.model.UpdateNode
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

class ProtoFramedDocumentCodecTest {

    @Test
    fun document_roundTripsThroughFramedAsrp() {
        val original = sampleDocument()
        val bytes = ByteArrayOutputStream().use { out ->
            ProtoFramedDocumentCodec.encode(original, out, runId = "framed-1")
            out.toByteArray()
        }
        val restored = ProtoFramedDocumentCodec.decode(ByteArrayInputStream(bytes))
        assertEquals(original, restored)
    }

    /**
     * Regenerates the committed Player fixture when explicitly requested:
     * `-Dwrite.cross.project.pb=true`
     */
    @Test
    fun writeCrossProjectPlayerFixture() {
        org.junit.Assume.assumeTrue(
            System.getProperty("write.cross.project.pb") == "true",
        )
        val original = sampleDocument()
        val out = File(
            "../../SessionReplayPlayer/shared/src/jvmTest/resources/fixtures/protobuf/v1/android-codec-sample.replay.pb",
        ).canonicalFile
        out.parentFile?.mkdirs()
        out.outputStream().use { stream ->
            ProtoFramedDocumentCodec.encode(original, stream, runId = "android-cross-project")
        }
        assertTrue(out.length() > 4L)
        assertEquals('A'.code.toByte(), out.readBytes()[0])
    }

    @Test
    fun decode_rejectsInvalidDocumentSemantics() {
        val invalid = sampleDocument().copy(
            frames = listOf(
                FullSnapshotFrame(
                    timestampMs = 0L,
                    screenId = "home",
                    nodes = listOf(
                        ReplayNode(
                            id = 1L,
                            type = "container",
                            left = 0.0,
                            top = 0.0,
                            right = 10.0,
                            bottom = 10.0,
                            visibility = "visible",
                            alpha = 2.0, // invalid for Format v1
                        ),
                    ),
                ),
            ),
            events = emptyList(),
            resources = emptyList(),
        )
        val bytes = ByteArrayOutputStream().use { out ->
            ProtoFramedDocumentCodec.encode(invalid, out)
            out.toByteArray()
        }
        try {
            ProtoFramedDocumentCodec.decode(ByteArrayInputStream(bytes))
            org.junit.Assert.fail("expected InvalidDocument")
        } catch (error: `fun`.abbas.replay.protocol.ProtoWireException.InvalidDocument) {
            org.junit.Assert.assertTrue(error.message!!.contains("alpha"))
        }
    }

    private fun sampleDocument(): ReplayDocument {
        val root = ReplayNode(
            id = 1L,
            type = "container",
            left = 0.0,
            top = 0.0,
            right = 100.0,
            bottom = 200.0,
            visibility = "visible",
            alpha = 1.0,
            children = listOf(2L),
        )
        val child = ReplayNode(
            id = 2L,
            parentId = 1L,
            type = "text",
            left = 1.0,
            top = 2.0,
            right = 3.0,
            bottom = 4.0,
            visibility = "visible",
            alpha = 1.0,
            text = "hi",
        )
        return ReplayDocument(
            format = ReplayWriterValidator.FORMAT,
            version = ReplayWriterValidator.VERSION,
            header = ReplayHeader(
                createdAtMs = 10L,
                screenWidthPx = 100,
                screenHeightPx = 200,
                density = 1.5,
                orientation = "portrait",
                recorderVersion = "0.1.2",
            ),
            frames = listOf(
                FullSnapshotFrame(0L, "home", listOf(root, child)),
                DiffSnapshotFrame(
                    50L,
                    listOf(UpdateNode(2L, NodeChanges(text = "bye"))),
                ),
                ScreenshotFrame(80L, "shot", 100, 200),
            ),
            events = listOf(
                ReplayEvent(
                    type = "click",
                    timestampMs = 60L,
                    payload = JsonObject(mapOf("x" to JsonPrimitive(1))),
                ),
            ),
            resources = listOf(
                ReplayResource(
                    id = "shot",
                    type = "image",
                    mimeType = "image/png",
                    width = 100,
                    height = 200,
                    byteSize = 0L,
                ),
            ),
        )
    }
}
