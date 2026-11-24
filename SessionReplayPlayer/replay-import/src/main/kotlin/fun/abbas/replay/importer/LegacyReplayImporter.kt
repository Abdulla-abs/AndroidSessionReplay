package `fun`.abbas.replay.importer

import `fun`.abbas.replay.crypto.VisualAesGcm
import `fun`.abbas.replay.format.VisualEndReason
import `fun`.abbas.replay.format.VisualPaint
import `fun`.abbas.replay.format.VisualRecordingWriter
import `fun`.abbas.replay.format.VisualScene
import `fun`.abbas.session_replay_player.replay.crypto.ReplayEnvelopeError
import `fun`.abbas.session_replay_player.replay.crypto.ReplayPortableKey
import `fun`.abbas.session_replay_player.replay.decoder.JsonReplayDecoder
import `fun`.abbas.session_replay_player.replay.model.ReplayDocument
import `fun`.abbas.session_replay_player.replay.source.ReplayContainerDetector
import `fun`.abbas.session_replay_player.replay.source.ReplayContainerKind
import `fun`.abbas.session_replay_player.replay.source.ReplaySource
import `fun`.abbas.session_replay_player.replay.source.fromFile
import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive

data class LegacyImportReport(
    val scenes: Int,
    val events: Int,
    val encrypted: Boolean,
    val unavailableImageResources: Int,
    val imagesWithoutReference: Boolean,
    val framesWithoutVisualState: Int,
    val estimatedTextAppearance: Boolean,
)

object LegacyReplayImporter {
    /** Publishes a new file after complete conversion. The caller owns [portableKey]. */
    suspend fun convert(
        source: File,
        destination: File,
        portableKey: ReplayPortableKey? = null,
        maxOutputBytes: Long = 512L * 1024 * 1024,
    ): LegacyImportReport {
        val target = destination.toPath().toAbsolutePath().normalize()
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) throw FileAlreadyExistsException(target.toString())
        if (!Files.isDirectory(target.parent)) throw IOException("Output directory does not exist")
        val kind = ReplayContainerDetector.detect(source)
        val encrypted = kind == ReplayContainerKind.EncryptedEnvelopeV1
        if (!encrypted && source.extension.equals("enc", ignoreCase = true)) {
            throw ReplayEnvelopeError.MalformedEnvelope("Expected an ASRENC01 or ASRENC02 envelope")
        }
        val encryption = if (encrypted) VisualAesGcm((portableKey ?: throw ReplayEnvelopeError.PortableKeyRequired())::copyBytes)
            else null
        val document = when (kind) {
            ReplayContainerKind.PlaintextJson, ReplayContainerKind.PlaintextProtobuf,
            ReplayContainerKind.EncryptedEnvelopeV1 -> ReplayContainerDetector.decodeDocument(source, portableKey).getOrThrow()
            is ReplayContainerKind.Unknown -> readJsonWithPreamble(source, kind.reason)
            ReplayContainerKind.PlaintextVisual -> throw IOException("Unsupported legacy container. Expected JSON, ASRP, or ASRENC01/02.")
        }
        if (document.frames.isEmpty()) throw IOException("Legacy recording contains no frames")
        coroutineContext.ensureActive()
        val temporary = Files.createTempFile(target.parent, ".vsc3-", ".importing")
        try {
            val report = VisualRecordingWriter(temporary.toFile(), maxOutputBytes, encryption).use { writer ->
                writeDocument(document, writer, encrypted).also { writer.finish(VisualEndReason.Stopped) }
            }
            coroutineContext.ensureActive()
            Files.move(temporary, target)
            return report
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    private fun readJsonWithPreamble(source: File, reason: String): ReplayDocument {
        if (!source.isFile || source.length() > JsonReplayDecoder.DEFAULT_MAX_FILE_BYTES) throw IOException(reason)
        val text = ReplaySource.fromFile(source, JsonReplayDecoder.DEFAULT_MAX_FILE_BYTES).readText().removePrefix("\uFEFF")
        if (!text.trimStart().startsWith('{')) throw IOException(reason)
        return JsonReplayDecoder().decode(text).getOrThrow()
    }

    private suspend fun writeDocument(
        document: ReplayDocument, writer: VisualRecordingWriter, encrypted: Boolean,
    ): LegacyImportReport {
        val resources = document.resources.associateBy { it.id }
        val timeline = LegacyTimeline()
        val mapper = LegacyVisualMapper(document.header, resources)
        val scenes = ImportedSceneWriter(writer, LegacyImages(resources))
        var frameIndex = 0
        var eventIndex = 0
        var sceneCount = 0
        while (frameIndex < document.frames.size) {
            coroutineContext.ensureActive()
            val time = document.frames[frameIndex].timestampMs
            while (eventIndex < document.events.size && document.events[eventIndex].timestampMs <= time) {
                val event = document.events[eventIndex++]
                writer.appendEvent(event.timestampMs, event.type, event.payload?.toString())
            }
            do {
                timeline.apply(document.frames[frameIndex], frameIndex)
                frameIndex++
            } while (frameIndex < document.frames.size && document.frames[frameIndex].timestampMs == time)
            scenes.append(time, mapper.map(timeline, time))
            sceneCount++
        }
        while (eventIndex < document.events.size) {
            coroutineContext.ensureActive()
            val event = document.events[eventIndex++]
            writer.appendEvent(event.timestampMs, event.type, event.payload?.toString())
        }
        return LegacyImportReport(sceneCount, eventIndex, encrypted, mapper.unavailableResources.size,
            mapper.imagesWithoutReference, timeline.framesWithoutVisualState, mapper.estimatedTextAppearance)
    }
}

private class ImportedSceneWriter(private val writer: VisualRecordingWriter, private val images: LegacyImages) {
    private val active = HashMap<ImageTile, Long>()

    suspend fun append(time: Long, frame: MappedScene) {
        active.keys.retainAll(frame.tiles.values.toHashSet())
        for ((element, tile) in frame.tiles) {
            if (tile in active) continue
            coroutineContext.ensureActive()
            active[tile] = checkNotNull(writer.appendScene(time, resolve(frame),
                VisualRecordingWriter.NewImage(element, images.png(tile))))
        }
        // All image bindings at this timestamp are visible together on the published timeline.
        writer.appendScene(time, resolve(frame))
    }

    private fun resolve(frame: MappedScene): VisualScene {
        if (active.isEmpty()) return frame.scene
        return frame.scene.copy(windows = frame.scene.windows.map { window ->
            window.copy(elements = window.elements.map { element ->
                val offset = frame.tiles[element.id]?.let(active::get)
                if (offset == null) element else element.copy(paint = VisualPaint.Image(offset))
            })
        })
    }
}
