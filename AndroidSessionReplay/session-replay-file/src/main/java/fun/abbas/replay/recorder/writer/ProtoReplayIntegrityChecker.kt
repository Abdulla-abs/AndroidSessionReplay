package `fun`.abbas.replay.recorder.writer

import `fun`.abbas.replay.protocol.ProtocolConstants
import `fun`.abbas.replay.protocol.ProtoChunkReader
import `fun`.abbas.replay.protocol.v1.ChunkType
import `fun`.abbas.replay.protocol.v1.ReplayEventPayload
import `fun`.abbas.replay.protocol.v1.ReplayFramePayload
import `fun`.abbas.replay.protocol.v1.ReplayResourcePayload
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream

/**
 * Validates a finished `.replay.pb` (ASRP) file: magic/header, CRC, footer, and at least one Full Snapshot.
 */
class ProtoReplayIntegrityChecker(
    val maxFileBytes: Long,
) {
    fun check(file: File, requireStoppedEvent: Boolean = false): Result<IntegrityReport> {
        if (!file.isFile) {
            return Result.failure(IllegalArgumentException("not a file: ${file.path}"))
        }
        if (file.length() <= 0L) {
            return Result.failure(IllegalArgumentException("empty protobuf replay"))
        }
        if (file.length() > maxFileBytes) {
            return Result.failure(
                IllegalArgumentException("file size ${file.length()} exceeds maxFileBytes=$maxFileBytes"),
            )
        }
        return FileInputStream(file).use { input ->
            checkStream(input, fileBytes = file.length(), requireStoppedEvent = requireStoppedEvent)
        }
    }

    fun checkBytes(
        bytes: ByteArray,
        requireStoppedEvent: Boolean = false,
    ): Result<IntegrityReport> {
        if (bytes.isEmpty()) {
            return Result.failure(IllegalArgumentException("empty protobuf replay"))
        }
        if (bytes.size.toLong() > maxFileBytes) {
            return Result.failure(
                IllegalArgumentException("file size ${bytes.size} exceeds maxFileBytes=$maxFileBytes"),
            )
        }
        return ByteArrayInputStream(bytes).use { input ->
            checkStream(input, fileBytes = bytes.size.toLong(), requireStoppedEvent = requireStoppedEvent)
        }
    }

    /**
     * Stream-validates an ASRP protobuf payload.
     * Does not close [input] — encrypted finalize must drain decrypting streams afterward.
     */
    fun check(
        input: InputStream,
        requireStoppedEvent: Boolean = false,
    ): Result<IntegrityReport> =
        checkStream(
            input = NonClosingInputStream(input),
            fileBytes = 0L,
            requireStoppedEvent = requireStoppedEvent,
        )

    private fun checkStream(
        input: InputStream,
        fileBytes: Long,
        requireStoppedEvent: Boolean,
    ): Result<IntegrityReport> {
        return try {
            ProtoChunkReader(input).use { reader ->
                val container = reader.readAll()
                val header = container.header
                if (header.getFormat() != ProtocolConstants.FORMAT) {
                    return Result.failure(
                        IllegalArgumentException("unexpected protobuf format ${header.getFormat()}"),
                    )
                }
                if (header.getVersion() != ProtocolConstants.VERSION) {
                    return Result.failure(
                        IllegalArgumentException("unexpected protobuf version ${header.getVersion()}"),
                    )
                }
                val footer = container.footer ?: run {
                    return Result.failure(IllegalArgumentException("missing ASRP footer"))
                }
                val fullSnapshotCount = container.chunks.count {
                    it.type == ChunkType.FULL_SNAPSHOT || it.type == ChunkType.SCENE_SNAPSHOT
                }
                if (fullSnapshotCount <= 0) {
                    return Result.failure(IllegalArgumentException("no Full Snapshot chunk"))
                }

                var hasStopped = false
                for (chunk in container.chunks) {
                    val payload = reader.decodePayload(chunk)
                    when (chunk.type) {
                        ChunkType.FULL_SNAPSHOT,
                        ChunkType.SCENE_SNAPSHOT,
                        ChunkType.DIFF_FRAME,
                        ChunkType.SCREENSHOT_FRAME,
                        -> ReplayFramePayload.parseFrom(payload)
                        ChunkType.EVENT -> {
                            val event = ReplayEventPayload.parseFrom(payload)
                            if (event.type == "recordingStopped") {
                                hasStopped = true
                            }
                        }
                        ChunkType.RESOURCE -> ReplayResourcePayload.parseFrom(payload)
                        ChunkType.METADATA -> {
                            // Optional metadata; ensure payload is parseable length-bounded already.
                        }
                        ChunkType.FOOTER,
                        ChunkType.UNRECOGNIZED,
                        ChunkType.CHUNK_TYPE_UNSPECIFIED,
                        -> return Result.failure(
                            IllegalArgumentException("unsupported chunk type ${chunk.type}"),
                        )
                    }
                }
                if (requireStoppedEvent && !hasStopped) {
                    return Result.failure(IllegalArgumentException("missing recordingStopped event"))
                }

                Result.success(
                    IntegrityReport(
                        fileBytes = fileBytes,
                        fileSha256 = footer.sha256.toByteArray()
                            .joinToString("") { byte -> "%02x".format(byte) },
                        frameCount = container.chunks.count {
                            it.type == ChunkType.FULL_SNAPSHOT ||
                                it.type == ChunkType.SCENE_SNAPSHOT ||
                                it.type == ChunkType.DIFF_FRAME ||
                                it.type == ChunkType.SCREENSHOT_FRAME
                        },
                        eventCount = container.chunks.count { it.type == ChunkType.EVENT },
                        resourceCount = container.chunks.count { it.type == ChunkType.RESOURCE },
                        fullSnapshotCount = fullSnapshotCount,
                        durationMs = footer.durationMs,
                    ),
                )
            }
        } catch (error: Exception) {
            Result.failure(error)
        }
    }
}
