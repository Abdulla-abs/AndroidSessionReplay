package `fun`.abbas.session_replay_player.perf

import `fun`.abbas.session_replay_player.replay.decoder.JsonReplayDecoder
import `fun`.abbas.session_replay_player.replay.decoder.ReplayDecodeError
import `fun`.abbas.session_replay_player.replay.timeline.FullSnapshotTimeline
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File
import kotlin.math.roundToLong
import kotlin.system.measureNanoTime
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.test.fail

class PlayerPerformanceBenchmarkTest {
    private val decoder = JsonReplayDecoder()

    @Test
    fun committedFixtures_decodeTimelineResolve_reportColdAndWarm() {
        val fixtures = loadCommittedFixtures()
        assertTrue(fixtures.isNotEmpty(), "expected committed fixtures under fixtures/v1")

        val outDir = File("build/performance-summaries").also { it.mkdirs() }
        for (fixture in fixtures) {
            val runs = ArrayList<PlayerRunMetrics>()
            repeat(RUN_COUNT) { index ->
                runs += measureFixture(fixture, cold = index == 0)
            }
            val warm = runs.drop(1)
            val summary = PlayerPerformanceSummary(
                suite = "player-performance",
                scenario = "fixture-${fixture.name}",
                runId = "fixture-${fixture.name}",
                kind = "real-fixture",
                fileBytes = fixture.file.length(),
                cold = runs.first(),
                warm = aggregate(warm),
                status = "pass",
            )
            File(outDir, "performance-summary-${fixture.name}.json")
                .writeText(JsonReplayDecoder.defaultJson.encodeToString(summary), Charsets.UTF_8)

            assertTrue(summary.warm.decodeTimeMs.p95 <= 2_000.0 || fixture.file.length() > 10L * 1024 * 1024)
            assertTrue(summary.warm.firstResolveTimeMs.p95 <= 200.0 || fixture.file.length() > 10L * 1024 * 1024)
            assertTrue(summary.warm.seekTimeMs.p95 <= 200.0 || fixture.file.length() > 10L * 1024 * 1024)
        }
    }

    @Test
    fun syntheticMedium_decodeTimelineSeekWithinBaseline() {
        val (_, json) = SyntheticReplayGenerator.buildAtLeastBytes(minBytes = 256 * 1024, seed = 11L)
        val fileBytes = json.encodeToByteArray().size.toLong()
        val runs = (0 until RUN_COUNT).map { index ->
            measureJson(json, fileBytes, cold = index == 0)
        }
        val warm = aggregate(runs.drop(1))
        assertTrue(fileBytes < 10L * 1024 * 1024)
        assertTrue(warm.decodeTimeMs.p95 + warm.timelineBuildTimeMs.p95 <= 2_000.0)
        assertTrue(warm.seekTimeMs.p95 <= 200.0)

        val outDir = File("build/performance-summaries").also { it.mkdirs() }
        File(outDir, "performance-summary-synthetic-medium.json").writeText(
            JsonReplayDecoder.defaultJson.encodeToString(
                PlayerPerformanceSummary(
                    suite = "player-performance",
                    scenario = "synthetic-medium-256kib",
                    runId = "synthetic-medium",
                    kind = "synthetic",
                    fileBytes = fileBytes,
                    cold = runs.first(),
                    warm = warm,
                    status = "pass",
                ),
            ),
            Charsets.UTF_8,
        )
    }

    private fun loadCommittedFixtures(): List<NamedFixture> {
        val rootUrl = Thread.currentThread().contextClassLoader.getResource("fixtures/v1")
            ?: return emptyList()
        val root = File(rootUrl.toURI())
        if (!root.isDirectory) return emptyList()
        return root.listFiles()
            ?.filter { it.isDirectory }
            ?.mapNotNull { dir ->
                val replay = dir.listFiles()?.firstOrNull { it.extension == "replay" } ?: return@mapNotNull null
                NamedFixture(dir.name, replay)
            }
            .orEmpty()
            .sortedBy { it.name }
    }

    private fun measureFixture(fixture: NamedFixture, cold: Boolean): PlayerRunMetrics {
        val json: String
        val readNs = measureNanoTime {
            json = fixture.file.readText(Charsets.UTF_8)
        }
        return measureJson(json, fixture.file.length(), cold).copy(
            readTimeMs = nsToMs(readNs),
        )
    }

    private fun measureJson(json: String, fileBytes: Long, cold: Boolean): PlayerRunMetrics {
        val document: `fun`.abbas.session_replay_player.replay.model.ReplayDocument
        val decodeNs = measureNanoTime {
            document = decoder.decode(json).getOrElse { fail(it.message ?: "decode failed") }
        }
        val timeline: FullSnapshotTimeline
        val timelineNs = measureNanoTime {
            timeline = FullSnapshotTimeline.create(document).getOrElse { fail(it.message ?: "timeline failed") }
        }
        val firstResolveNs = measureNanoTime {
            timeline.resolveAt(0).getOrElse { fail(it.message ?: "resolve failed") }
        }
        val mid = timeline.durationMs / 2
        val end = timeline.durationMs
        val seekNs = measureNanoTime {
            repeat(5) {
                timeline.resolveAt(mid).getOrElse { fail("mid seek failed") }
                timeline.resolveAt(end).getOrElse { fail("end seek failed") }
            }
        }
        val state = timeline.resolveAt(end).getOrElse { fail("state count failed") }.state
        return PlayerRunMetrics(
            cold = cold,
            readTimeMs = 0.0,
            decodeTimeMs = nsToMs(decodeNs),
            timelineBuildTimeMs = nsToMs(timelineNs),
            firstResolveTimeMs = nsToMs(firstResolveNs),
            seekTimeMs = nsToMs(seekNs) / 10.0,
            stateNodeCount = state.nodes.size,
            resourceBytes = document.resources.sumOf { it.byteSize },
            fileBytes = fileBytes,
        )
    }

    private fun aggregate(runs: List<PlayerRunMetrics>): AggregatedMetrics {
        require(runs.isNotEmpty())
        fun values(selector: (PlayerRunMetrics) -> Double) = runs.map(selector).sorted()
        fun stats(values: List<Double>) = MetricStats(
            min = values.first(),
            median = percentile(values, 0.50),
            p95 = percentile(values, 0.95),
            max = values.last(),
        )
        return AggregatedMetrics(
            decodeTimeMs = stats(values { it.decodeTimeMs }),
            timelineBuildTimeMs = stats(values { it.timelineBuildTimeMs }),
            firstResolveTimeMs = stats(values { it.firstResolveTimeMs }),
            seekTimeMs = stats(values { it.seekTimeMs }),
            stateNodeCount = runs.maxOf { it.stateNodeCount },
            resourceBytes = runs.maxOf { it.resourceBytes },
        )
    }

    private fun percentile(sorted: List<Double>, p: Double): Double {
        if (sorted.isEmpty()) return 0.0
        val index = ((sorted.size - 1) * p).roundToLong().toInt().coerceIn(0, sorted.lastIndex)
        return sorted[index]
    }

    private fun nsToMs(ns: Long): Double = ns / 1_000_000.0

    private data class NamedFixture(val name: String, val file: File)

    companion object {
        private const val RUN_COUNT = 5
    }
}

class SyntheticInvalidAndLimitTest {
    @Test
    fun oversizedJsonFailsFastWithLimitExceeded() {
        val json = SyntheticReplayGenerator.encodeJson(
            SyntheticReplayGenerator.buildDocument(
                SyntheticReplayGenerator.Spec(nodeCount = 40, fullSnapshotCount = 2),
            ),
        )
        val tiny = JsonReplayDecoder(maxFileBytes = 64)
        val started = System.nanoTime()
        val error = tiny.decode(json).exceptionOrNull()
        val elapsedMs = (System.nanoTime() - started) / 1_000_000.0
        assertIs<ReplayDecodeError.LimitExceeded>(error)
        assertTrue(elapsedMs < 5_000.0, "failureTimeMs=$elapsedMs")
    }

    @Test
    fun syntheticInvalidCasesReturnStructuredErrors() {
        val decoder = JsonReplayDecoder()

        assertIs<ReplayDecodeError.InvalidFrame>(
            decoder.decode(SyntheticReplayGenerator.invalidOutOfOrderFrames()).exceptionOrNull(),
        )
        assertIs<ReplayDecodeError.InvalidFrame>(
            decoder.decode(SyntheticReplayGenerator.invalidCyclicNodes()).exceptionOrNull(),
        )

        val missing = decoder.decode(SyntheticReplayGenerator.invalidMissingFullSnapshot())
        // Empty frames may decode; resolve must fail with NoFullSnapshot (no partial success state).
        val document = missing.getOrElse {
            assertTrue(it is ReplayDecodeError)
            return
        }
        val timeline = FullSnapshotTimeline.create(document).getOrThrow()
        val resolveError = timeline.resolveAt(0).exceptionOrNull()
        assertIs<ReplayDecodeError.NoFullSnapshot>(resolveError)
    }

    @Test
    fun resourceOverSingleLimitFailsValidation() {
        val over = SyntheticReplayGenerator.buildDocument(
            SyntheticReplayGenerator.Spec(fullSnapshotCount = 1, nodeCount = 4),
        ).let { document ->
            val huge = document.copy(
                resources = listOf(
                    `fun`.abbas.session_replay_player.replay.model.ReplayResource(
                        id = "huge",
                        type = "image",
                        mimeType = "image/png",
                        width = 1,
                        height = 1,
                        byteSize = 33L * 1024L * 1024L,
                        data = null,
                    ),
                ),
            )
            SyntheticReplayGenerator.encodeJson(huge)
        }
        val error = JsonReplayDecoder().decode(over).exceptionOrNull()
        assertIs<ReplayDecodeError.InvalidJson>(error)
        assertTrue(error.message!!.contains("maxSingleResourceBytes"))
    }
}

@Serializable
data class PlayerPerformanceSummary(
    val suite: String,
    val scenario: String,
    val runId: String,
    val kind: String,
    val fileBytes: Long,
    val cold: PlayerRunMetrics,
    val warm: AggregatedMetrics,
    val status: String,
)

@Serializable
data class PlayerRunMetrics(
    val cold: Boolean,
    val readTimeMs: Double,
    val decodeTimeMs: Double,
    val timelineBuildTimeMs: Double,
    val firstResolveTimeMs: Double,
    val seekTimeMs: Double,
    val stateNodeCount: Int,
    val resourceBytes: Long,
    val fileBytes: Long,
)

@Serializable
data class AggregatedMetrics(
    val decodeTimeMs: MetricStats,
    val timelineBuildTimeMs: MetricStats,
    val firstResolveTimeMs: MetricStats,
    val seekTimeMs: MetricStats,
    val stateNodeCount: Int,
    val resourceBytes: Long,
)

@Serializable
data class MetricStats(
    val min: Double,
    val median: Double,
    val p95: Double,
    val max: Double,
)
