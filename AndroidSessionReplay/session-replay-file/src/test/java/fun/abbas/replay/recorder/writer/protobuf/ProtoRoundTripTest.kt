package `fun`.abbas.replay.recorder.writer.protobuf

import `fun`.abbas.replay.protocol.ProtocolConstants
import `fun`.abbas.replay.protocol.v1.ChunkType
import `fun`.abbas.replay.recorder.writer.ReplayJson
import `fun`.abbas.replay.recorder.writer.ReplayWriterValidator
import `fun`.abbas.replay.recorder.writer.model.AddNode
import `fun`.abbas.replay.recorder.writer.model.DiffSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.FullSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.NodeChanges
import `fun`.abbas.replay.recorder.writer.model.RemoveNode
import `fun`.abbas.replay.recorder.writer.model.ReplayDocument
import `fun`.abbas.replay.recorder.writer.model.ReplayEvent
import `fun`.abbas.replay.recorder.writer.model.ReplayHeader
import `fun`.abbas.replay.recorder.writer.model.ReplayNode
import `fun`.abbas.replay.recorder.writer.model.ReplayResource
import `fun`.abbas.replay.recorder.writer.model.ScreenshotFrame
import `fun`.abbas.replay.recorder.writer.model.SetChildren
import `fun`.abbas.replay.recorder.writer.model.SetRootIds
import `fun`.abbas.replay.recorder.writer.model.UpdateNode
import `fun`.abbas.replay.recorder.writer.model.WindowDiffFrame
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtoRoundTripTest {

    @Test
    fun document_roundTripsThroughProtobufParts() {
        val original = sampleDocument()
        val parts = ProtoDocumentMapper.toProtoParts(original, runId = "run-abc")
        assertEquals(ProtocolConstants.FORMAT, parts.header.getFormat())
        assertEquals(ProtocolConstants.VERSION, parts.header.getVersion())
        assertEquals("run-abc", parts.header.runId)

        val restored = ProtoDocumentMapper.toReplayDocument(parts)
        assertEquals(original, restored)
        assertEquals(ReplayWriterValidator.FORMAT, restored.format)
        assertEquals(ReplayWriterValidator.VERSION, restored.version)
    }

    @Test
    fun jsonEncode_thenProtoRoundTrip_preservesSemantics() {
        val original = sampleDocument()
        val json = ReplayJson.format.encodeToString(ReplayDocument.serializer(), original)
        val decoded = ReplayJson.format.decodeFromString(ReplayDocument.serializer(), json)
        val restored = ProtoDocumentMapper.toReplayDocument(
            ProtoDocumentMapper.toProtoParts(decoded),
        )
        assertEquals(decoded, restored)
    }

    @Test
    fun nodeOptionalFields_nullRoundTrip() {
        val node = ReplayNode(
            id = 7L,
            parentId = null,
            type = "text",
            left = 1.0,
            top = 2.0,
            right = 3.0,
            bottom = 4.0,
            visibility = "visible",
            alpha = 1.0,
            text = null,
            children = emptyList(),
            resourceId = null,
        )
        assertEquals(node, node.toProto().toModel())
    }

    @Test
    fun nodeChanges_childrenPresence_roundTrips() {
        val unchangedChildren = NodeChanges(text = "hi")
        assertNull(unchangedChildren.toProto().toModel().children)

        val clearToEmpty = NodeChanges(children = emptyList())
        assertEquals(emptyList<Long>(), clearToEmpty.toProto().toModel().children)

        val withChildren = NodeChanges(children = listOf(2L, 3L), clearText = true)
        assertEquals(listOf(2L, 3L), withChildren.toProto().toModel().children)
        assertTrue(withChildren.toProto().toModel().clearText)
    }

    @Test
    fun chunkTypeFor_matchesFrameKind() {
        assertEquals(
            ChunkType.FULL_SNAPSHOT,
            ProtoDocumentMapper.chunkTypeFor(
                FullSnapshotFrame(0L, nodes = listOf(rootNode())),
            ),
        )
        assertEquals(
            ChunkType.DIFF_FRAME,
            ProtoDocumentMapper.chunkTypeFor(DiffSnapshotFrame(1L, emptyList())),
        )
        assertEquals(
            ChunkType.DIFF_FRAME,
            ProtoDocumentMapper.chunkTypeFor(
                WindowDiffFrame(1L, windowId = "dialog:1", operations = emptyList()),
            ),
        )
        assertEquals(
            ChunkType.SCREENSHOT_FRAME,
            ProtoDocumentMapper.chunkTypeFor(
                ScreenshotFrame(2L, "shot", 1080, 2400),
            ),
        )
    }

    @Test
    fun windowDiff_preservesWindowIdThroughProtobuf() {
        val frame = WindowDiffFrame(
            timestampMs = 50L,
            windowId = "dialog:settings",
            operations = listOf(
                UpdateNode(nodeId = 2L, changes = NodeChanges(text = "Updated")),
            ),
        )
        val restored = frame.toProto().toModel()
        assertEquals(frame, restored)
        assertTrue(restored is WindowDiffFrame)
        assertEquals("dialog:settings", (restored as WindowDiffFrame).windowId)
    }

    private fun sampleDocument(): ReplayDocument {
        val root = rootNode()
        val child = ReplayNode(
            id = 2L,
            parentId = 1L,
            type = "button",
            left = 10.0,
            top = 20.0,
            right = 110.0,
            bottom = 60.0,
            visibility = "visible",
            alpha = 1.0,
            text = "Go",
            children = emptyList(),
            resourceId = null,
        )
        return ReplayDocument(
            format = ReplayWriterValidator.FORMAT,
            version = ReplayWriterValidator.VERSION,
            header = ReplayHeader(
                createdAtMs = 1_700_000_000_000L,
                screenWidthPx = 1080,
                screenHeightPx = 2400,
                density = 2.75,
                orientation = "portrait",
                recorderVersion = "0.1.2",
            ),
            frames = listOf(
                FullSnapshotFrame(
                    timestampMs = 0L,
                    screenId = "home",
                    nodes = listOf(root.copy(children = listOf(2L)), child),
                ),
                DiffSnapshotFrame(
                    timestampMs = 100L,
                    operations = listOf(
                        UpdateNode(
                            nodeId = 2L,
                            changes = NodeChanges(text = "Done", clearResourceId = true),
                        ),
                        AddNode(
                            node = child.copy(id = 3L, text = "Extra"),
                        ),
                        SetChildren(nodeId = 1L, children = listOf(2L, 3L)),
                        RemoveNode(nodeId = 3L),
                        SetRootIds(rootIds = listOf(1L)),
                    ),
                ),
                WindowDiffFrame(
                    timestampMs = 150L,
                    windowId = "dialog:1",
                    operations = listOf(
                        UpdateNode(
                            nodeId = 2L,
                            changes = NodeChanges(text = "Dialog"),
                        ),
                    ),
                ),
                ScreenshotFrame(
                    timestampMs = 200L,
                    resourceId = "shot-1",
                    sourceWidthPx = 1080,
                    sourceHeightPx = 2400,
                ),
            ),
            events = listOf(
                ReplayEvent(
                    type = "click",
                    timestampMs = 150L,
                    payload = JsonObject(
                        mapOf(
                            "x" to JsonPrimitive(10),
                            "y" to JsonPrimitive(20),
                        ),
                    ),
                ),
                ReplayEvent(type = "scroll", timestampMs = 180L, payload = null),
            ),
            resources = listOf(
                ReplayResource(
                    id = "shot-1",
                    type = "image",
                    mimeType = "image/png",
                    width = 1080,
                    height = 2400,
                    byteSize = 0L,
                    sha256 = null,
                    data = null,
                ),
            ),
        )
    }

    private fun rootNode() = ReplayNode(
        id = 1L,
        parentId = null,
        type = "container",
        left = 0.0,
        top = 0.0,
        right = 1080.0,
        bottom = 2400.0,
        visibility = "visible",
        alpha = 1.0,
        text = null,
        children = emptyList(),
        resourceId = null,
    )
}
