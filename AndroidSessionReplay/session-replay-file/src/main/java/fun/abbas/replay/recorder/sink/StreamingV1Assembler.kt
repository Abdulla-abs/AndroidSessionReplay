package `fun`.abbas.replay.recorder.sink

import `fun`.abbas.replay.recorder.sink.SegmentCodec.Type
import `fun`.abbas.replay.recorder.writer.ReplayJson
import `fun`.abbas.replay.recorder.writer.model.ReplayEvent
import `fun`.abbas.replay.recorder.writer.model.ReplayFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayHeader
import `fun`.abbas.replay.recorder.writer.model.ReplayResource
import kotlinx.serialization.builtins.ListSerializer
import java.io.File

/**
 * Scans flushed segment files, keeps a contiguous prefix of valid sequences,
 * and rebuilds collections for Replay Format v1 assembly.
 */
class StreamingV1Assembler(
    private val workDir: File,
) {
    data class Assembled(
        val header: ReplayHeader,
        val frames: List<ReplayFrame>,
        val events: List<ReplayEvent>,
        val resources: List<ReplayResource>,
        val lastSequence: Long,
        val discardedTail: Boolean,
    )

    fun assemble(): Assembled {
        val headerFile = File(workDir, "header.json")
        require(headerFile.isFile) { "Missing header.json in segment work dir" }
        val header = ReplayJson.format.decodeFromString(
            ReplayHeader.serializer(),
            headerFile.readText(Charsets.UTF_8),
        )

        val decoded = ArrayList<SegmentCodec.Record>()
        var sawCorrupt = false
        for (file in listSegmentFiles(workDir)) {
            val record = SegmentCodec.decode(file)
            if (record == null) {
                sawCorrupt = true
                continue
            }
            decoded += record
        }

        val bySequence = decoded.groupBy { it.sequence }
        val frames = ArrayList<ReplayFrame>()
        val events = ArrayList<ReplayEvent>()
        val resources = ArrayList<ReplayResource>()
        var expected = 0L
        var lastSequence = -1L
        var discardedTail = sawCorrupt || bySequence.values.any { it.size > 1 }

        while (true) {
            val matches = bySequence[expected]
            if (matches == null) {
                if (bySequence.keys.any { it > expected }) {
                    discardedTail = true
                }
                break
            }
            if (matches.size != 1) {
                discardedTail = true
                break
            }
            val record = matches.first()
            when (record.type) {
                Type.FRAME -> {
                    frames += ReplayJson.format.decodeFromString(
                        ListSerializer(ReplayFrame.serializer()),
                        record.payload.decodeToString(),
                    )
                }
                Type.EVENT -> {
                    events += ReplayJson.format.decodeFromString(
                        ListSerializer(ReplayEvent.serializer()),
                        record.payload.decodeToString(),
                    )
                }
                Type.RESOURCE -> {
                    resources += ReplayJson.format.decodeFromString(
                        ListSerializer(ReplayResource.serializer()),
                        record.payload.decodeToString(),
                    )
                }
            }
            lastSequence = expected
            expected += 1L
        }

        return Assembled(
            header = header,
            frames = frames,
            events = events,
            resources = resources,
            lastSequence = lastSequence,
            discardedTail = discardedTail,
        )
    }

    companion object {
        fun listSegmentFiles(workDir: File): List<File> {
            if (!workDir.isDirectory) return emptyList()
            return workDir.walkTopDown()
                .filter { it.isFile && it.extension == "segment" }
                .toList()
        }
    }
}
