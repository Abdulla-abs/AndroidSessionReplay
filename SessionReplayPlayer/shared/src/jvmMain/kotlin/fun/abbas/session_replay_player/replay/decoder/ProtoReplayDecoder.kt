package `fun`.abbas.session_replay_player.replay.decoder

import `fun`.abbas.replay.protocol.ProtocolConstants
import `fun`.abbas.replay.protocol.ProtoChunkReader
import `fun`.abbas.replay.protocol.ProtoChunkWriter
import `fun`.abbas.replay.protocol.ProtoWireException
import `fun`.abbas.replay.protocol.v1.ChunkType
import `fun`.abbas.replay.protocol.v1.ReplayEventPayload
import `fun`.abbas.replay.protocol.v1.ReplayFramePayload
import `fun`.abbas.replay.protocol.v1.ReplayResourcePayload
import `fun`.abbas.session_replay_player.replay.model.ReplayDocument
import `fun`.abbas.session_replay_player.replay.model.ReplayEvent
import `fun`.abbas.session_replay_player.replay.model.ReplayFrame
import `fun`.abbas.session_replay_player.replay.model.ReplayResource
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * Decodes ASRP framed `.replay.pb` into Player [ReplayDocument].
 *
 * Protobuf wire `format`/`version` are container-only. Restored documents use
 * [ReplayValidator.SUPPORTED_FORMAT] and Format **v2** ([ReplayValidator.VERSION_V2]):
 * modern Recorder emits ASRP alongside JSON Format v2, and v2 remains a superset of
 * v1 full/diff/screenshot semantics. Scene / windowDiff presence is still validated
 * by [ReplayValidator].
 */
object ProtoReplayDecoder {

    fun decode(
        file: File,
        maxFileBytes: Long = DEFAULT_MAX_FILE_BYTES,
        maxChunkBytes: Int = ProtocolConstants.MAX_CHUNK_BYTES,
    ): Result<ReplayDocument> {
        if (!file.exists() || !file.isFile) {
            return Result.failure(ReplayDecodeError.InvalidProtobuf("missing file: ${file.path}"))
        }
        val length = file.length()
        if (length <= 0L) {
            return Result.failure(ReplayDecodeError.InvalidProtobuf("empty protobuf replay"))
        }
        if (length > maxFileBytes) {
            return Result.failure(
                ReplayDecodeError.LimitExceeded(
                    "protobuf size $length exceeds maxFileBytes=$maxFileBytes",
                ),
            )
        }
        return try {
            file.inputStream().use { input ->
                decode(
                    input = input,
                    maxFileBytes = maxFileBytes,
                    maxChunkBytes = maxChunkBytes,
                )
            }
        } catch (error: ReplayDecodeError) {
            Result.failure(error)
        } catch (error: Exception) {
            Result.failure(
                ReplayDecodeError.InvalidProtobuf(
                    error.message ?: "failed to read protobuf replay",
                    error,
                ),
            )
        }
    }

    fun decode(
        bytes: ByteArray,
        maxFileBytes: Long = DEFAULT_MAX_FILE_BYTES,
        maxChunkBytes: Int = ProtocolConstants.MAX_CHUNK_BYTES,
    ): Result<ReplayDocument> {
        if (bytes.isEmpty()) {
            return Result.failure(ReplayDecodeError.InvalidProtobuf("empty protobuf replay"))
        }
        if (bytes.size.toLong() > maxFileBytes) {
            return Result.failure(
                ReplayDecodeError.LimitExceeded(
                    "protobuf size ${bytes.size} exceeds maxFileBytes=$maxFileBytes",
                ),
            )
        }
        return decode(
            input = ByteArrayInputStream(bytes),
            maxFileBytes = maxFileBytes,
            maxChunkBytes = maxChunkBytes,
        )
    }

    /**
     * Decodes an ASRP stream. Cumulative reads are bounded by [maxFileBytes] via an
     * internal counting stream (same limit as the File / ByteArray overloads).
     */
    fun decode(
        input: InputStream,
        maxFileBytes: Long = DEFAULT_MAX_FILE_BYTES,
        maxChunkBytes: Int = ProtocolConstants.MAX_CHUNK_BYTES,
    ): Result<ReplayDocument> =
        try {
            Result.success(
                decodeOrThrow(
                    input = BoundedInputStream(input, maxFileBytes),
                    maxChunkBytes = maxChunkBytes,
                ),
            )
        } catch (error: ReplayDecodeError) {
            Result.failure(error)
        } catch (error: ProtoWireException) {
            Result.failure(mapWireException(error))
        } catch (error: Exception) {
            Result.failure(
                ReplayDecodeError.InvalidProtobuf(
                    error.message ?: "failed to decode protobuf replay",
                    error,
                ),
            )
        }

    /**
     * Encodes a validated Format v1 [ReplayDocument] as an ASRP framed stream.
     * Used by migration / semantic-equivalence tests; not a public Recorder API.
     */
    fun encode(
        document: ReplayDocument,
        output: OutputStream,
        runId: String = "",
        maxChunkBytes: Int = ProtocolConstants.MAX_CHUNK_BYTES,
        compressPayloads: Boolean = true,
        writeFooterTrailer: Boolean = true,
        deduplicateResources: Boolean = true,
    ) {
        ReplayValidator.validate(document)?.let { throw it }
        ProtoChunkWriter(
            output = output,
            maxChunkBytes = maxChunkBytes,
            compressPayloads = compressPayloads,
            writeFooterTrailer = writeFooterTrailer,
        ).use { writer ->
            writer.writeHeader(document.header.toProto(runId = runId))
            val seenResourceHashes = HashMap<String, ByteArray>()
            val writtenResourceIds = HashSet<String>()
            for (frame in document.frames) {
                writer.writeChunk(
                    type = ProtoReplayMapper.chunkTypeFor(frame),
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
                if (!deduplicateResources) {
                    writer.writeChunk(
                        type = ChunkType.RESOURCE,
                        payload = resource.toProto().toByteArray(),
                        firstTimestampMs = 0L,
                        lastTimestampMs = 0L,
                    )
                    continue
                }
                when (
                    val plan = PlayerResourceDeduper.planWrite(
                        resource,
                        seenResourceHashes,
                        writtenResourceIds,
                    )
                ) {
                    is PlayerResourceDeduper.WritePlan.Skip -> Unit
                    is PlayerResourceDeduper.WritePlan.Full,
                    is PlayerResourceDeduper.WritePlan.Alias,
                    -> {
                        val toWrite = when (plan) {
                            is PlayerResourceDeduper.WritePlan.Full -> plan.resource
                            is PlayerResourceDeduper.WritePlan.Alias -> plan.resource
                            PlayerResourceDeduper.WritePlan.Skip -> error("unreachable")
                        }
                        writer.writeChunk(
                            type = ChunkType.RESOURCE,
                            payload = toWrite.toProto().toByteArray(),
                            firstTimestampMs = 0L,
                            lastTimestampMs = 0L,
                            resourceKey = toWrite.sha256
                                ?: PlayerResourceDeduper.contentSha256Hex(toWrite),
                        )
                    }
                }
            }
            writer.finish()
        }
    }

    fun encodeToByteArray(
        document: ReplayDocument,
        runId: String = "",
        maxChunkBytes: Int = ProtocolConstants.MAX_CHUNK_BYTES,
    ): ByteArray {
        val buffer = ByteArrayOutputStream()
        encode(document, buffer, runId = runId, maxChunkBytes = maxChunkBytes)
        return buffer.toByteArray()
    }

    private fun decodeOrThrow(
        input: InputStream,
        maxChunkBytes: Int,
    ): ReplayDocument {
        ProtoChunkReader(input, maxChunkBytes = maxChunkBytes).use { reader ->
            val container = reader.readAll()
            if (container.footer == null) {
                throw ReplayDecodeError.InvalidProtobuf("ASRP container is missing footer")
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
                            PlayerResourceDeduper.verifyAndIndex(resource, resourcesByHash),
                        )
                    }
                    ChunkType.METADATA,
                    ChunkType.FOOTER,
                    ChunkType.CHUNK_TYPE_UNSPECIFIED,
                    ChunkType.UNRECOGNIZED,
                    null,
                    -> throw ReplayDecodeError.InvalidProtobuf(
                        "unexpected content chunk type ${chunk.type}",
                    )
                }
            }

            val document = ReplayDocument(
                format = ReplayValidator.SUPPORTED_FORMAT,
                version = ReplayValidator.VERSION_V2,
                header = container.header.toModel(),
                frames = frames,
                events = events,
                resources = resources,
            )
            ReplayValidator.validate(document)?.let { throw it }
            return document
        }
    }

    private fun mapWireException(error: ProtoWireException): ReplayDecodeError =
        when (error) {
            is ProtoWireException.OversizedRecord,
            is ProtoWireException.OversizedPayload,
            ->
                ReplayDecodeError.LimitExceeded(error.message ?: "oversized ASRP record")
            else ->
                ReplayDecodeError.InvalidProtobuf(error.message ?: "invalid ASRP container", error)
        }

    /**
     * Counts bytes consumed from [delegate] and fails fast once [maxBytes] is exceeded.
     * Protects unbounded [InputStream] callers (pipes / network) that skip File/ByteArray size checks.
     */
    internal class BoundedInputStream(
        delegate: InputStream,
        private val maxBytes: Long,
    ) : FilterInputStream(delegate) {
        private var readCount = 0L

        override fun read(): Int {
            val value = super.read()
            if (value >= 0) {
                account(1)
            }
            return value
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = super.read(b, off, len)
            if (n > 0) {
                account(n.toLong())
            }
            return n
        }

        override fun skip(n: Long): Long {
            val skipped = super.skip(n)
            if (skipped > 0L) {
                account(skipped)
            }
            return skipped
        }

        private fun account(n: Long) {
            val next = readCount + n
            if (next > maxBytes) {
                throw ReplayDecodeError.LimitExceeded(
                    "protobuf stream size exceeds maxFileBytes=$maxBytes",
                )
            }
            readCount = next
        }
    }

    const val DEFAULT_MAX_FILE_BYTES: Long = JsonReplayDecoder.DEFAULT_MAX_FILE_BYTES
}

