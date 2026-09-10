package `fun`.abbas.replay.recorder.crypto

import `fun`.abbas.replay.protocol.ReplayPayloadFormat
import `fun`.abbas.replay.recorder.writer.IntegrityReport
import `fun`.abbas.replay.recorder.writer.ProtoReplayIntegrityChecker
import `fun`.abbas.replay.recorder.writer.ReplayJson
import `fun`.abbas.replay.recorder.writer.ReplaySha256
import `fun`.abbas.replay.recorder.writer.ReplayWriterValidator
import `fun`.abbas.replay.recorder.writer.StreamingReplayIntegrityChecker
import `fun`.abbas.replay.recorder.writer.model.FullSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayDocument
import `fun`.abbas.replay.recorder.writer.protobuf.ProtoFramedDocumentCodec
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Encodes a [ReplayDocument] to bytes and validates already-encoded payload bytes/files.
 * Envelope crypto must stay format-agnostic and only encrypt the resulting bytes.
 */
interface ReplayPayloadCodec {
    val format: ReplayPayloadFormat

    fun encode(document: ReplayDocument): Result<ByteArray>

    fun validate(bytes: ByteArray, maxBytes: Long): Result<IntegrityReport>

    fun validateFile(file: File, maxBytes: Long): Result<IntegrityReport>
}

object ReplayPayloadCodecs {
    fun forFormat(format: ReplayPayloadFormat): ReplayPayloadCodec = when (format) {
        ReplayPayloadFormat.JSON_V1 -> JsonReplayPayloadCodec
        ReplayPayloadFormat.PROTOBUF_V1 -> ProtoReplayPayloadCodec
    }
}

object JsonReplayPayloadCodec : ReplayPayloadCodec {
    override val format: ReplayPayloadFormat = ReplayPayloadFormat.JSON_V1

    override fun encode(document: ReplayDocument): Result<ByteArray> = try {
        val json = ReplayJson.format.encodeToString(ReplayDocument.serializer(), document)
        Result.success(json.toByteArray(Charsets.UTF_8))
    } catch (error: Exception) {
        Result.failure(error)
    }

    override fun validate(bytes: ByteArray, maxBytes: Long): Result<IntegrityReport> {
        if (bytes.isEmpty()) {
            return Result.failure(IllegalArgumentException("empty JSON payload"))
        }
        if (bytes.size.toLong() > maxBytes) {
            return Result.failure(
                IllegalArgumentException("JSON payload ${bytes.size} exceeds maxBytes=$maxBytes"),
            )
        }
        val text = try {
            String(bytes, Charsets.UTF_8)
        } catch (error: Exception) {
            return Result.failure(IllegalArgumentException("inner content not UTF-8", error))
        }
        val document = try {
            ReplayJson.format.decodeFromString(ReplayDocument.serializer(), text)
        } catch (error: Exception) {
            return Result.failure(IllegalArgumentException("inner content not Replay JSON", error))
        }
        val structureError = ReplayWriterValidator.validate(document, maxBytes)
        if (structureError != null) {
            return Result.failure(IllegalArgumentException(structureError))
        }
        return Result.success(
            IntegrityReport(
                fileBytes = bytes.size.toLong(),
                fileSha256 = ReplaySha256.hex(bytes),
                frameCount = document.frames.size,
                eventCount = document.events.size,
                resourceCount = document.resources.size,
                fullSnapshotCount = document.frames.count { it is FullSnapshotFrame },
            ),
        )
    }

    override fun validateFile(file: File, maxBytes: Long): Result<IntegrityReport> =
        StreamingReplayIntegrityChecker(maxBytes).check(file)
}

object ProtoReplayPayloadCodec : ReplayPayloadCodec {
    override val format: ReplayPayloadFormat = ReplayPayloadFormat.PROTOBUF_V1

    override fun encode(document: ReplayDocument): Result<ByteArray> {
        return try {
            val structureError = ReplayWriterValidator.validate(document, Long.MAX_VALUE)
            if (structureError != null) {
                return Result.failure(IllegalArgumentException(structureError))
            }
            val bytes = ByteArrayOutputStream().use { out ->
                ProtoFramedDocumentCodec.encode(document, out)
                out.toByteArray()
            }
            Result.success(bytes)
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    override fun validate(bytes: ByteArray, maxBytes: Long): Result<IntegrityReport> =
        ProtoReplayIntegrityChecker(maxBytes).checkBytes(bytes, requireStoppedEvent = true)

    override fun validateFile(file: File, maxBytes: Long): Result<IntegrityReport> =
        ProtoReplayIntegrityChecker(maxBytes).check(file, requireStoppedEvent = true)
}
