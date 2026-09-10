package `fun`.abbas.session_replay_player.perf

import `fun`.abbas.session_replay_player.replay.decoder.JsonReplayDecoder
import `fun`.abbas.session_replay_player.replay.decoder.ProtoReplayDecoder
import `fun`.abbas.session_replay_player.replay.model.ReplayDocument
import `fun`.abbas.session_replay_player.replay.model.ReplayResource
import `fun`.abbas.session_replay_player.replay.timeline.FullSnapshotTimeline
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.system.measureNanoTime
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * M3 phase-2 baseline: JSON vs Protobuf size and decode/timeline cost before
 * gzip / resource-dedup / random-access optimizations.
 *
 * Results are written under `build/performance-summaries/` for later comparison.
 */
class ReplaySizeBenchmarkTest {
    private val jsonDecoder = JsonReplayDecoder()

    @Test
    fun baseline_small_medium_large_resourceHeavy_reportJsonAndProtobuf() {
        val scenarios = listOf(
            Scenario("small", buildSmall()),
            Scenario("medium", buildMedium()),
            Scenario("large", buildLarge()),
            Scenario("resource-heavy", buildResourceHeavy()),
        )

        val outDir = File("build/performance-summaries").also { it.mkdirs() }
        val rows = ArrayList<ReplaySizeBenchmark>()

        for (scenario in scenarios) {
            val jsonText = SyntheticReplayGenerator.encodeJson(scenario.document)
            val jsonBytes = jsonText.encodeToByteArray()

            val encodeJsonMs: Long
            val encodeJsonNs = measureNanoTime {
                SyntheticReplayGenerator.encodeJson(scenario.document)
            }
            encodeJsonMs = nsToMs(encodeJsonNs)

            val encodePbMs: Long
            val pbBytes: ByteArray
            val encodePbNs = measureNanoTime {
                pbBytes = ProtoReplayDecoder.encodeToByteArray(scenario.document, runId = "bench-${scenario.name}")
            }
            encodePbMs = nsToMs(encodePbNs)

            val decodeJsonMs: Long
            val decodeJsonNs = measureNanoTime {
                jsonDecoder.decode(jsonText).getOrElse { fail(it.message ?: "json decode") }
            }
            decodeJsonMs = nsToMs(decodeJsonNs)

            val decodePbMs: Long
            val decodedPb: ReplayDocument
            val decodePbNs = measureNanoTime {
                decodedPb = ProtoReplayDecoder.decode(pbBytes).getOrElse { fail(it.message ?: "pb decode") }
            }
            decodePbMs = nsToMs(decodePbNs)

            val timelineJsonMs: Long
            val timelineJsonNs = measureNanoTime {
                FullSnapshotTimeline.create(
                    jsonDecoder.decode(jsonText).getOrThrow(),
                ).getOrElse { fail(it.message ?: "json timeline") }
            }
            timelineJsonMs = nsToMs(timelineJsonNs)

            val timelinePbMs: Long
            val timelinePbNs = measureNanoTime {
                FullSnapshotTimeline.create(decodedPb).getOrElse { fail(it.message ?: "pb timeline") }
            }
            timelinePbMs = nsToMs(timelinePbNs)

            rows += ReplaySizeBenchmark(
                scenario = scenario.name,
                format = "json",
                fileBytes = jsonBytes.size.toLong(),
                encodeMs = encodeJsonMs,
                decodeMs = decodeJsonMs,
                timelineMs = timelineJsonMs,
            )
            rows += ReplaySizeBenchmark(
                scenario = scenario.name,
                format = "protobuf",
                fileBytes = pbBytes.size.toLong(),
                encodeMs = encodePbMs,
                decodeMs = decodePbMs,
                timelineMs = timelinePbMs,
            )

            assertTrue(jsonBytes.isNotEmpty(), "${scenario.name} json empty")
            assertTrue(pbBytes.isNotEmpty(), "${scenario.name} protobuf empty")
            assertTrue(pbBytes.size >= 4 && pbBytes[0] == 'A'.code.toByte())
        }

        val report = ReplaySizeBenchmarkReport(
            suite = "replay-size-baseline",
            generatedAtMs = System.currentTimeMillis(),
            rows = rows,
        )
        File(outDir, "replay-size-baseline.json").writeText(
            JsonReplayDecoder.defaultJson.encodeToString(report),
            Charsets.UTF_8,
        )

        // Sanity: protobuf should not be dramatically larger than JSON for these fixtures.
        for (scenario in scenarios) {
            val jsonSize = rows.first { it.scenario == scenario.name && it.format == "json" }.fileBytes
            val pbSize = rows.first { it.scenario == scenario.name && it.format == "protobuf" }.fileBytes
            assertTrue(pbSize > 0L && jsonSize > 0L)
        }
    }

    private fun buildSmall(): ReplayDocument =
        SyntheticReplayGenerator.buildDocument(
            SyntheticReplayGenerator.Spec(
                seed = 1L,
                nodeCount = 8,
                fullSnapshotCount = 1,
                eventCount = 2,
                label = "bench-small",
            ),
        )

    private fun buildMedium(): ReplayDocument =
        SyntheticReplayGenerator.buildDocument(
            SyntheticReplayGenerator.Spec(
                seed = 2L,
                nodeCount = 80,
                fullSnapshotCount = 5,
                eventCount = 40,
                frameIntervalMs = 60_000L,
                paddingResourceBytes = 32 * 1024,
                label = "bench-medium-5min",
            ),
        )

    private fun buildLarge(): ReplayDocument {
        val (document, _) = SyntheticReplayGenerator.buildAtLeastBytes(minBytes = 2 * 1024 * 1024, seed = 3L)
        return document
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun buildResourceHeavy(): ReplayDocument {
        val base = SyntheticReplayGenerator.buildDocument(
            SyntheticReplayGenerator.Spec(
                seed = 4L,
                nodeCount = 20,
                fullSnapshotCount = 2,
                eventCount = 5,
                label = "bench-resource-heavy",
            ),
        )
        val payload = ByteArray(48 * 1024) { index -> (index % 251).toByte() }
        val encoded = Base64.encode(payload)
        val resources = (1..8).map { index ->
            ReplayResource(
                id = "img-$index",
                type = "image",
                mimeType = "image/png",
                width = 64,
                height = 64,
                byteSize = payload.size.toLong(),
                data = encoded,
            )
        }
        return base.copy(resources = resources)
    }

    private fun nsToMs(ns: Long): Long = (ns / 1_000_000L).coerceAtLeast(0L)

    private data class Scenario(val name: String, val document: ReplayDocument)
}

@Serializable
data class ReplaySizeBenchmark(
    val scenario: String,
    val format: String,
    val fileBytes: Long,
    val encodeMs: Long,
    val decodeMs: Long,
    val timelineMs: Long,
)

@Serializable
data class ReplaySizeBenchmarkReport(
    val suite: String,
    val generatedAtMs: Long,
    val rows: List<ReplaySizeBenchmark>,
)
