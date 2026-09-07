package `fun`.abbas.session_replay_player.perf

import `fun`.abbas.session_replay_player.replay.decoder.JsonReplayDecoder
import `fun`.abbas.session_replay_player.replay.model.FullSnapshotFrame
import `fun`.abbas.session_replay_player.replay.model.ReplayDocument
import `fun`.abbas.session_replay_player.replay.model.ReplayEvent
import `fun`.abbas.session_replay_player.replay.model.ReplayHeader
import `fun`.abbas.session_replay_player.replay.model.ReplayNode
import `fun`.abbas.session_replay_player.replay.model.ReplayResource
import kotlinx.serialization.encodeToString
import java.io.File
import java.util.Random
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * Builds reproducible synthetic replay fixtures for Player capacity / invalid cases.
 * Output must stay out of real Recorder fixture directories and be labeled by purpose.
 */
object SyntheticReplayGenerator {
    data class Spec(
        val seed: Long = 1L,
        val nodeCount: Int = 50,
        val fullSnapshotCount: Int = 3,
        val eventCount: Int = 20,
        val frameIntervalMs: Long = 1_000L,
        val screenId: String = "synthetic",
        /** Optional padding resource payload size in bytes (valid Base64). */
        val paddingResourceBytes: Int = 0,
        val label: String = "synthetic",
    )

    fun buildDocument(spec: Spec): ReplayDocument {
        require(spec.nodeCount >= 1) { "nodeCount must be >= 1" }
        require(spec.fullSnapshotCount >= 1) { "fullSnapshotCount must be >= 1" }
        val random = Random(spec.seed)
        val nodes = buildNodes(spec.nodeCount, random)
        val frames = (0 until spec.fullSnapshotCount).map { index ->
            FullSnapshotFrame(
                timestampMs = index * spec.frameIntervalMs,
                screenId = spec.screenId,
                nodes = mutateTexts(nodes, index, random),
            )
        }
        val events = (0 until spec.eventCount).map { index ->
            ReplayEvent(
                type = if (index % 3 == 0) "click" else "scroll",
                timestampMs = index * (spec.frameIntervalMs / 4).coerceAtLeast(1L),
            )
        }
        val resources = if (spec.paddingResourceBytes > 0) {
            listOf(buildPaddingResource(spec.paddingResourceBytes, spec.seed))
        } else {
            emptyList()
        }
        return ReplayDocument(
            format = "android-session-replay",
            version = 1,
            header = ReplayHeader(
                createdAtMs = 1_710_000_000_000L,
                screenWidthPx = 1080,
                screenHeightPx = 2400,
                density = 3.0,
                orientation = "portrait",
                recorderVersion = "synthetic-0.1.0",
            ),
            frames = frames,
            events = events,
            resources = resources,
        )
    }

    fun encodeJson(document: ReplayDocument): String =
        JsonReplayDecoder.defaultJson.encodeToString(ReplayDocument.serializer(), document)

    fun writeReplay(dir: File, fileName: String, spec: Spec): File {
        if (!dir.exists() && !dir.mkdirs()) {
            error("Cannot create synthetic fixture dir: $dir")
        }
        val file = File(dir, fileName)
        file.writeText(encodeJson(buildDocument(spec)), Charsets.UTF_8)
        return file
    }

    /** Grow JSON until encoded size is at least [minBytes] by adding text-heavy nodes. */
    fun buildAtLeastBytes(minBytes: Int, seed: Long = 99L): Pair<ReplayDocument, String> {
        var nodeCount = 80
        var snapshots = 4
        var json: String
        var document: ReplayDocument
        do {
            document = buildDocument(
                Spec(
                    seed = seed,
                    nodeCount = nodeCount,
                    fullSnapshotCount = snapshots,
                    eventCount = snapshots * 10,
                    label = "synthetic-large",
                ),
            )
            json = encodeJson(document)
            if (json.encodeToByteArray().size >= minBytes) break
            nodeCount = (nodeCount * 1.5).toInt().coerceAtLeast(nodeCount + 40)
            snapshots += 2
        } while (nodeCount < 20_000)
        return document to json
    }

    fun invalidOutOfOrderFrames(seed: Long = 2L): String {
        val document = buildDocument(Spec(seed = seed, fullSnapshotCount = 2, nodeCount = 8))
        val frames = document.frames.toMutableList()
        val first = frames[0] as FullSnapshotFrame
        val second = frames[1] as FullSnapshotFrame
        frames[0] = second.copy(timestampMs = 100)
        frames[1] = first.copy(timestampMs = 50)
        return encodeJson(document.copy(frames = frames))
    }

    fun invalidCyclicNodes(seed: Long = 3L): String {
        val document = buildDocument(Spec(seed = seed, fullSnapshotCount = 1, nodeCount = 2))
        val frame = document.frames.first() as FullSnapshotFrame
        val cyclic = listOf(
            ReplayNode(
                id = 1,
                parentId = 2,
                type = "container",
                left = 0.0,
                top = 0.0,
                right = 10.0,
                bottom = 10.0,
                visibility = "visible",
                alpha = 1.0,
                children = listOf(2L),
            ),
            ReplayNode(
                id = 2,
                parentId = 1,
                type = "container",
                left = 0.0,
                top = 0.0,
                right = 10.0,
                bottom = 10.0,
                visibility = "visible",
                alpha = 1.0,
                children = listOf(1L),
            ),
        )
        return encodeJson(document.copy(frames = listOf(frame.copy(nodes = cyclic))))
    }

    fun invalidMissingFullSnapshot(): String {
        val document = buildDocument(Spec(fullSnapshotCount = 1, nodeCount = 4, eventCount = 1))
        return encodeJson(document.copy(frames = emptyList()))
    }

    @OptIn(ExperimentalEncodingApi::class)
    fun invalidResourceByteSizeMismatch(): String {
        val bytes = byteArrayOf(1, 2, 3, 4)
        val document = buildDocument(Spec(fullSnapshotCount = 1, nodeCount = 4)).copy(
            resources = listOf(
                ReplayResource(
                    id = "bad",
                    type = "image",
                    mimeType = "image/png",
                    width = 1,
                    height = 1,
                    byteSize = 999,
                    data = Base64.encode(bytes),
                ),
            ),
        )
        return encodeJson(document)
    }

    private fun buildNodes(count: Int, random: Random): List<ReplayNode> {
        val nodes = ArrayList<ReplayNode>(count)
        nodes += ReplayNode(
            id = 1,
            parentId = null,
            type = "container",
            left = 0.0,
            top = 0.0,
            right = 1080.0,
            bottom = 2400.0,
            visibility = "visible",
            alpha = 1.0,
            children = if (count > 1) (2L..count.toLong()).toList() else emptyList(),
        )
        for (id in 2..count) {
            val top = ((id * 17) % 2000).toDouble()
            nodes += ReplayNode(
                id = id.toLong(),
                parentId = 1L,
                type = if (id % 5 == 0) "image" else "text",
                left = 16.0,
                top = top,
                right = 1064.0,
                bottom = top + 40.0,
                visibility = "visible",
                alpha = 1.0,
                text = "n$id-${random.nextInt(10_000)}",
                children = emptyList(),
            )
        }
        return nodes
    }

    private fun mutateTexts(
        base: List<ReplayNode>,
        snapshotIndex: Int,
        random: Random,
    ): List<ReplayNode> {
        return base.map { node ->
            if (node.type != "text" || node.text == null) node
            else node.copy(text = "${node.text}-s$snapshotIndex-${random.nextInt(1000)}")
        }
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun buildPaddingResource(byteSize: Int, seed: Long): ReplayResource {
        val bytes = ByteArray(byteSize) { index ->
            ((seed + index) % 251).toByte()
        }
        return ReplayResource(
            id = "pad-$seed",
            type = "image",
            mimeType = "application/octet-stream",
            width = 1,
            height = 1,
            byteSize = byteSize.toLong(),
            data = Base64.encode(bytes),
        )
    }
}
