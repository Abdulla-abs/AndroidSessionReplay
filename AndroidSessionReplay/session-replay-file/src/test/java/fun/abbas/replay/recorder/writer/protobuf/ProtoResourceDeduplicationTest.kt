package `fun`.abbas.replay.recorder.writer.protobuf

import `fun`.abbas.replay.protocol.ProtoChunkReader
import `fun`.abbas.replay.protocol.ResourceContentHash
import `fun`.abbas.replay.protocol.v1.ChunkType
import `fun`.abbas.replay.recorder.writer.model.FullSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayDocument
import `fun`.abbas.replay.recorder.writer.model.ReplayHeader
import `fun`.abbas.replay.recorder.writer.model.ReplayNode
import `fun`.abbas.replay.recorder.writer.model.ReplayResource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64

class ProtoResourceDeduplicationTest {

    @Test
    fun differentIdsSameContent_writeAliasAndHydrate() {
        val bytes = ByteArray(512) { 7 }
        val encoded = Base64.getEncoder().encodeToString(bytes)
        val sha = ResourceContentHash.sha256Hex(bytes)
        val document = baseDocument(
            resources = listOf(
                resource("a", encoded, sha),
                resource("b", encoded, sha),
            ),
            nodes = listOf(
                node(1, type = "container", children = listOf(2L, 3L)),
                node(2, type = "image", parentId = 1L, resourceId = "a"),
                node(3, type = "image", parentId = 1L, resourceId = "b"),
            ),
        )

        val pb = ByteArrayOutputStream().use { out ->
            ProtoFramedDocumentCodec.encode(document, out, compressPayloads = false)
            out.toByteArray()
        }

        ProtoChunkReader(ByteArrayInputStream(pb)).use { reader ->
            val container = reader.readAll()
            val resourceChunks = container.chunks.filter { it.type == ChunkType.RESOURCE }
            assertEquals(2, resourceChunks.size)
            val payloads = resourceChunks.map {
                `fun`.abbas.replay.protocol.v1.ReplayResourcePayload.parseFrom(
                    reader.decodePayload(it),
                )
            }
            assertTrue(payloads[0].hasData())
            assertTrue(!payloads[1].hasData())
            assertEquals(sha, payloads[1].sha256)
        }

        val restored = ProtoFramedDocumentCodec.decode(ByteArrayInputStream(pb))
        assertEquals(2, restored.resources.size)
        assertNotNull(restored.resources[0].data)
        assertNotNull(restored.resources[1].data)
        assertEquals(restored.resources[0].data, restored.resources[1].data)
    }

    @Test
    fun sameIdTwice_skipsSecondWrite() {
        val bytes = ByteArray(128) { 3 }
        val encoded = Base64.getEncoder().encodeToString(bytes)
        // Validator rejects duplicate ids before encode — planWrite itself is unit-tested here:
        val hashes = HashMap<String, ByteArray>()
        val ids = HashSet<String>()
        val first = ProtoResourceDeduper.planWrite(resource("same", encoded, null), hashes, ids)
        val second = ProtoResourceDeduper.planWrite(resource("same", encoded, null), hashes, ids)
        assertTrue(first is ProtoResourceDeduper.WritePlan.Full)
        assertEquals(ProtoResourceDeduper.WritePlan.Skip, second)
    }

    @Test
    fun sameShaDifferentBytes_isRejected() {
        val a = ByteArray(64) { 1 }
        val b = ByteArray(64) { 2 }
        val fakeSha = ResourceContentHash.sha256Hex(a)
        val hashes = HashMap<String, ByteArray>()
        val ids = HashSet<String>()
        ProtoResourceDeduper.planWrite(
            resource("a", Base64.getEncoder().encodeToString(a), fakeSha),
            hashes,
            ids,
        )
        try {
            ProtoResourceDeduper.planWrite(
                resource("b", Base64.getEncoder().encodeToString(b), fakeSha),
                hashes,
                ids,
            )
            fail("expected collision")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message!!.contains("hash collision"))
        }
    }

    @Test
    fun wrongSha256_onDecode_isRejected() {
        val bytes = ByteArray(32) { 9 }
        val encoded = Base64.getEncoder().encodeToString(bytes)
        val resourcesByHash = HashMap<String, ReplayResource>()
        try {
            ProtoResourceDeduper.verifyAndIndex(
                resource("bad", encoded, "0".repeat(64)),
                resourcesByHash,
            )
            fail("expected sha mismatch")
        } catch (error: Exception) {
            assertTrue(error.message!!.contains("sha256 mismatch"))
        }
    }

    private fun baseDocument(
        resources: List<ReplayResource>,
        nodes: List<ReplayNode> = listOf(node(1)),
    ) = ReplayDocument(
        format = "android-session-replay",
        version = 1,
        header = ReplayHeader(
            createdAtMs = 1L,
            screenWidthPx = 100,
            screenHeightPx = 200,
            density = 2.0,
            orientation = "portrait",
            recorderVersion = "test",
        ),
        frames = listOf(
            FullSnapshotFrame(
                timestampMs = 0L,
                screenId = "home",
                nodes = nodes,
            ),
        ),
        events = emptyList(),
        resources = resources,
    )

    private fun resource(id: String, data: String, sha256: String?) =
        ReplayResource(
            id = id,
            type = "image",
            mimeType = "image/png",
            width = 1,
            height = 1,
            byteSize = Base64.getDecoder().decode(data).size.toLong(),
            sha256 = sha256,
            data = data,
        )

    private fun node(
        id: Long,
        type: String = "container",
        parentId: Long? = null,
        resourceId: String? = null,
        children: List<Long> = emptyList(),
    ) =
        ReplayNode(
            id = id,
            parentId = parentId,
            type = type,
            left = 0.0,
            top = 0.0,
            right = 10.0,
            bottom = 10.0,
            visibility = "visible",
            alpha = 1.0,
            children = children,
            resourceId = resourceId,
        )
}
