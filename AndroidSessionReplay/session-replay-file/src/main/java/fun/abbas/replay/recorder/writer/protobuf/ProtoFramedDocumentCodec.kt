package `fun`.abbas.replay.recorder.writer.protobuf

import `fun`.abbas.replay.protocol.ProtocolConstants
import `fun`.abbas.replay.protocol.ProtoChunkReader
import `fun`.abbas.replay.protocol.ProtoChunkWriter
import `fun`.abbas.replay.protocol.ProtoWireException
import `fun`.abbas.replay.protocol.v1.ChunkType
import `fun`.abbas.replay.protocol.v1.ReplayEventPayload
import `fun`.abbas.replay.protocol.v1.ReplayFramePayload
import `fun`.abbas.replay.protocol.v1.ReplayResourcePayload
import `fun`.abbas.replay.recorder.writer.ReplayWriterValidator
import `fun`.abbas.replay.recorder.writer.model.ReplayDocument
import `fun`.abbas.replay.recorder.writer.model.ReplayEvent
import `fun`.abbas.replay.recorder.writer.model.ReplayFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayResource
import java.io.InputStream
import java.io.OutputStream

/**
 * Encodes/decodes a Format v1 [ReplayDocument] as an ASRP framed `.replay.pb` stream.
 * Framing details live in [ProtoChunkWriter] / [ProtoChunkReader]; this layer only maps models.
 */
object ProtoFramedDocumentCodec {

    fun encode(
        document: ReplayDocument,
        output: OutputStream,
        runId: String = "",
        maxChunkBytes: Int = ProtocolConstants.MAX_CHUNK_BYTES,
        compressPayloads: Boolean = true,
        writeFooterTrailer: Boolean = true,
    ) {
        val parts = ProtoDocumentMapper.toProtoParts(document, runId = runId)
        ProtoChunkWriter(
            output = output,
            maxChunkBytes = maxChunkBytes,
            compressPayloads = compressPayloads,
            writeFooterTrailer = writeFooterTrailer,
        ).use { writer ->
            writer.writeHeader(parts.header)
            val seenResourceHashes = HashMap<String, ByteArray>()
            val writtenResourceIds = HashSet<String>()
            for (frame in document.frames) {
                writer.writeChunk(
                    type = ProtoDocumentMapper.chunkTypeFor(frame),
                    payload = frame.toProto().toByteArray(),
                    firstTimestampMs = frame.timestampMs,
                    lastTimestampMs = frame.timestampMs,
                )
            }
            for (event in document.events) {
                writer.writeChunk(
                    type = ChunkType.EVENT,
                    payload = event.toProto().toByteArray(),
                    firstTimestampMs = event.timestampMs,
                    lastTimestampMs = event.timestampMs,
                )
            }
            for (resource in document.resources) {
                when (
                    val plan = ProtoResourceDeduper.planWrite(
                        resource,
                        seenResourceHashes,
                        writtenResourceIds,
                    )
                ) {
                    is ProtoResourceDeduper.WritePlan.Skip -> Unit
                    is ProtoResourceDeduper.WritePlan.Full,
                    is ProtoResourceDeduper.WritePlan.Alias,
                    -> {
                        val toWrite = when (plan) {
                            is ProtoResourceDeduper.WritePlan.Full -> plan.resource
                            is ProtoResourceDeduper.WritePlan.Alias -> plan.resource
                            ProtoResourceDeduper.WritePlan.Skip -> error("unreachable")
                        }
                        writer.writeChunk(
                            type = ChunkType.RESOURCE,
                            payload = toWrite.toProto().toByteArray(),
                            firstTimestampMs = 0L,
                            lastTimestampMs = 0L,
                            resourceKey = toWrite.sha256
                                ?: ProtoResourceDeduper.contentSha256Hex(toWrite),
                        )
                    }
                }
            }
            writer.finish()
        }
    }

    fun decode(
        input: InputStream,
        maxChunkBytes: Int = ProtocolConstants.MAX_CHUNK_BYTES,
    ): ReplayDocument {
        ProtoChunkReader(input, maxChunkBytes = maxChunkBytes).use { reader ->
            val container = reader.readAll()
            if (container.footer == null) {
                throw ProtoWireException.Truncated("ASRP container is missing footer")
            }
            require(container.header.getFormat() == ProtocolConstants.FORMAT) {
                "expected protobuf format ${ProtocolConstants.FORMAT}"
            }
            require(container.header.getVersion() == ProtocolConstants.VERSION) {
                "expected protobuf version ${ProtocolConstants.VERSION}"
            }

            val frames = ArrayList<ReplayFrame>()
            val events = ArrayList<ReplayEvent>()
            val resources = ArrayList<ReplayResource>()
            val resourcesByHash = HashMap<String, ReplayResource>()
            for (chunk in container.chunks) {
                val payload = reader.decodePayload(chunk)
                when (chunk.type) {
                    ChunkType.FULL_SNAPSHOT,
                    ChunkType.SCENE_SNAPSHOT,
                    ChunkType.DIFF_FRAME,
                    ChunkType.SCREENSHOT_FRAME,
                    -> frames.add(ReplayFramePayload.parseFrom(payload).toModel())
                    ChunkType.EVENT ->
                        events.add(ReplayEventPayload.parseFrom(payload).toModel())
                    ChunkType.RESOURCE -> {
                        val resource = ReplayResourcePayload.parseFrom(payload).toModel()
                        resources.add(
                            ProtoResourceDeduper.verifyAndIndex(resource, resourcesByHash),
                        )
                    }
                    ChunkType.METADATA,
                    ChunkType.FOOTER,
                    ChunkType.CHUNK_TYPE_UNSPECIFIED,
                    ChunkType.UNRECOGNIZED,
                    null,
                    -> throw ProtoWireException.InvalidChunk(
                        "unexpected content chunk type ${chunk.type}",
                    )
                }
            }
            return ReplayDocument(
                format = ReplayWriterValidator.FORMAT,
                version = ReplayWriterValidator.VERSION,
                header = container.header.toModel(),
                frames = frames,
                events = events,
                resources = resources,
            ).also { document ->
                ReplayWriterValidator.validate(document)?.let { reason ->
                    throw ProtoWireException.InvalidDocument(reason)
                }
            }
        }
    }
}
