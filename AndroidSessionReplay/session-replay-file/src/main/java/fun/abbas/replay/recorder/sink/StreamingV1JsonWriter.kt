package `fun`.abbas.replay.recorder.sink

import `fun`.abbas.replay.recorder.api.RecorderError
import `fun`.abbas.replay.recorder.sink.SegmentCodec.Type
import `fun`.abbas.replay.recorder.writer.ReplayJson
import `fun`.abbas.replay.recorder.writer.ReplayWriterValidator
import `fun`.abbas.replay.recorder.writer.model.FullSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayEvent
import `fun`.abbas.replay.recorder.writer.model.ReplayFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayHeader
import `fun`.abbas.replay.recorder.writer.model.ReplayResource
import kotlinx.serialization.builtins.ListSerializer
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets

/**
 * Streams Replay Format JSON (modern default: Format v2) from on-disk segments
 * without building a full ReplayDocument.
 *
 * Output shape:
 * `{"format":...,"version":...,"header":{...},"frames":[...],"events":[...],"resources":[...]}`
 *
 * Only one segment payload is retained at a time; array contents are spliced from segment JSON.
 */
class StreamingV1JsonWriter(
    private val maxFileBytes: Long,
) {
    data class Report(
        val bytesWritten: Long,
        val frameCount: Int,
        val eventCount: Int,
        val resourceCount: Int,
        val hasFullSnapshot: Boolean,
    )

    fun write(workDir: File, target: File): Result<Report> {
        val headerFile = File(workDir, "header.json")
        if (!headerFile.isFile) {
            return Result.failure(RecorderError.WriteFailed("Missing header.json in segment work dir"))
        }
        val header = try {
            ReplayJson.format.decodeFromString(
                ReplayHeader.serializer(),
                headerFile.readText(Charsets.UTF_8),
            )
        } catch (error: Exception) {
            return Result.failure(RecorderError.WriteFailed("Invalid header.json", error))
        }

        val indexed = indexSegments(workDir)
            ?: return Result.failure(RecorderError.WriteFailed("Segment sequence gap or duplicate"))

        if (target.exists() && !target.delete()) {
            return Result.failure(RecorderError.WriteFailed("Cannot clear staged json: ${target.absolutePath}"))
        }
        target.parentFile?.let { parent ->
            if (!parent.exists() && !parent.mkdirs()) {
                return Result.failure(RecorderError.WriteFailed("Cannot create staged json dir"))
            }
        }

        return try {
            CountingWriter(target).use { out ->
                out.write("""{"format":"${ReplayWriterValidator.FORMAT}","version":${ReplayWriterValidator.VERSION},"header":""")
                out.write(ReplayJson.format.encodeToString(ReplayHeader.serializer(), header))
                out.write(""","frames":[""")
                val frames = writeArraySplicing(
                    out = out,
                    files = indexed.frames,
                    serializer = ListSerializer(ReplayFrame.serializer()),
                ) { item -> item is FullSnapshotFrame || item is `fun`.abbas.replay.recorder.writer.model.SceneSnapshotFrame }
                out.write("""],"events":[""")
                val events = writeArraySplicing(
                    out = out,
                    files = indexed.events,
                    serializer = ListSerializer(ReplayEvent.serializer()),
                )
                out.write("""],"resources":[""")
                val resources = writeArraySplicing(
                    out = out,
                    files = indexed.resources,
                    serializer = ListSerializer(ReplayResource.serializer()),
                )
                out.write("]}")
                out.sync()

                if (out.bytesWritten > maxFileBytes) {
                    return Result.failure(
                        RecorderError.LimitExceeded(
                            "Streamed replay size ${out.bytesWritten} exceeds maxFileBytes=$maxFileBytes",
                        ),
                    )
                }
                if (!frames.hasMatch) {
                    return Result.failure(RecorderError.WriteFailed("Recording has no Full Snapshot"))
                }
                Result.success(
                    Report(
                        bytesWritten = out.bytesWritten,
                        frameCount = frames.count,
                        eventCount = events.count,
                        resourceCount = resources.count,
                        hasFullSnapshot = frames.hasMatch,
                    ),
                )
            }
        } catch (error: Exception) {
            target.delete()
            Result.failure(RecorderError.WriteFailed("Streaming v1 JSON write failed", error))
        }
    }

    private data class ArrayStats(val count: Int, val hasMatch: Boolean)

    private fun <T> writeArraySplicing(
        out: CountingWriter,
        files: List<File>,
        serializer: kotlinx.serialization.KSerializer<List<T>>,
        match: ((T) -> Boolean)? = null,
    ): ArrayStats {
        var count = 0
        var hasMatch = false
        var firstItem = true
        for (file in files) {
            val record = SegmentCodec.decode(file)
                ?: error("Corrupt segment while streaming: ${file.name}")
            val payloadText = record.payload.toString(StandardCharsets.UTF_8).trim()
            val items = ReplayJson.format.decodeFromString(serializer, payloadText)
            count += items.size
            if (match != null && items.any(match)) {
                hasMatch = true
            }
            val inner = unwrapJsonArray(payloadText)
            if (inner.isEmpty()) continue
            if (!firstItem) {
                out.write(",")
            }
            out.write(inner)
            firstItem = false
        }
        return ArrayStats(count = count, hasMatch = hasMatch)
    }

    private data class SegmentIndex(
        val frames: List<File>,
        val events: List<File>,
        val resources: List<File>,
    )

    private fun indexSegments(workDir: File): SegmentIndex? {
        val files = StreamingV1Assembler.listSegmentFiles(workDir)
        if (files.isEmpty()) {
            return SegmentIndex(emptyList(), emptyList(), emptyList())
        }
        data class Entry(val sequence: Long, val type: Type, val file: File)
        val entries = ArrayList<Entry>(files.size)
        for (file in files) {
            val sequence = file.nameWithoutExtension.toLongOrNull() ?: return null
            val type = when (file.parentFile?.name) {
                "frames" -> Type.FRAME
                "events" -> Type.EVENT
                "resources" -> Type.RESOURCE
                else -> return null
            }
            entries += Entry(sequence, type, file)
        }
        if (entries.map { it.sequence }.toSet().size != entries.size) return null
        val ordered = entries.sortedBy { it.sequence }
        for (i in ordered.indices) {
            if (ordered[i].sequence != i.toLong()) return null
        }
        return SegmentIndex(
            frames = ordered.filter { it.type == Type.FRAME }.map { it.file },
            events = ordered.filter { it.type == Type.EVENT }.map { it.file },
            resources = ordered.filter { it.type == Type.RESOURCE }.map { it.file },
        )
    }

    private fun unwrapJsonArray(payload: String): String {
        val trimmed = payload.trim()
        require(trimmed.startsWith("[") && trimmed.endsWith("]")) {
            "Segment payload must be a JSON array"
        }
        return trimmed.substring(1, trimmed.length - 1).trim()
    }

    private class CountingWriter(
        target: File,
    ) : AutoCloseable {
        private val fileStream = FileOutputStream(target)
        private val stream = BufferedOutputStream(fileStream)
        var bytesWritten: Long = 0L
            private set

        fun write(text: String) {
            val bytes = text.toByteArray(StandardCharsets.UTF_8)
            stream.write(bytes)
            bytesWritten += bytes.size.toLong()
        }

        fun sync() {
            stream.flush()
            fileStream.fd.sync()
        }

        override fun close() {
            stream.flush()
            stream.close()
        }
    }
}
