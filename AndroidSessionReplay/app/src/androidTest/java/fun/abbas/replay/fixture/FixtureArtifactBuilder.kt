package `fun`.abbas.replay.fixture

import `fun`.abbas.replay.recorder.writer.ReplayJson
import `fun`.abbas.replay.recorder.writer.ReplayWriterValidator
import `fun`.abbas.replay.recorder.writer.model.FullSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayDocument
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/**
 * Builds and validates fixture sidecar files from a real Recorder `.replay`.
 * Device absolute paths are never written into manifest/expected.
 */
object FixtureArtifactBuilder {
    private val prettyJson = Json(ReplayJson.format) {
        prettyPrint = true
        encodeDefaults = true
    }

    fun decodeAndValidate(replayFile: File): ReplayDocument {
        require(replayFile.exists() && replayFile.length() > 0L) {
            "GenerationFailed: replay missing or empty: ${replayFile.name}"
        }
        val document = ReplayJson.format.decodeFromString(
            ReplayDocument.serializer(),
            replayFile.readText(Charsets.UTF_8),
        )
        val error = ReplayWriterValidator.validate(document)
        if (error != null) {
            error("ContractFailed: replay validation failed for ${replayFile.name}: $error")
        }
        return document
    }

    fun writeArtifacts(
        outputDir: File,
        scenario: FixtureScenario,
        document: ReplayDocument,
        replayFileName: String,
        freshness: FixtureFreshness,
    ) {
        require(FIXTURE_NAME_REGEX.matches(scenario.name)) {
            "ContractFailed: invalid fixture name '${scenario.name}'"
        }
        if (!outputDir.exists() && !outputDir.mkdirs()) {
            error("GenerationFailed: cannot create output dir")
        }

        val fullCount = document.frames.count { it is FullSnapshotFrame }
        if (fullCount < scenario.minimumFullSnapshots) {
            error(
                "ContractFailed: fixtureId=v1/${scenario.name} fullSnapshots=$fullCount " +
                    "minimum=${scenario.minimumFullSnapshots}",
            )
        }

        val eventTypes = document.events.map { it.type }.toSet()
        val missingEvents = scenario.requiredEvents.filterNot { it in eventTypes }
        if (missingEvents.isNotEmpty()) {
            error(
                "ContractFailed: fixtureId=v1/${scenario.name} missing events=$missingEvents",
            )
        }

        assertTimestampsNonDecreasing(document)

        val replayFile = File(outputDir, replayFileName)
        val replaySha256 = sha256Hex(replayFile.readBytes())
        val recorderVersion = document.header.recorderVersion

        val manifest = FixtureManifest(
            fixtureId = "v1/${scenario.name}",
            format = document.format,
            version = document.version,
            producer = FixtureProducer(
                project = "AndroidSessionReplay",
                recorderVersion = recorderVersion,
                scenario = scenario.name,
            ),
            replayFile = replayFileName,
            requirements = FixtureRequirements(
                minimumFullSnapshots = scenario.minimumFullSnapshots,
                requiredEvents = scenario.requiredEvents,
                timestampsNonDecreasing = true,
            ),
        )

        val expected = scenario.buildExpected(document)
        File(outputDir, "manifest.json").writeText(prettyJson.encodeToString(manifest), Charsets.UTF_8)
        File(outputDir, "expected.json").writeText(prettyJson.encodeToString(expected), Charsets.UTF_8)

        val summary = FixtureGenerationSummary(
            fixtureId = manifest.fixtureId,
            scenario = scenario.name,
            status = "ok",
            runId = freshness.runId,
            generatedAtMs = freshness.generatedAtMs,
            deviceFingerprint = freshness.deviceFingerprint,
            recorderVersion = recorderVersion,
            replaySha256 = replaySha256,
            replayBytes = replayFile.length(),
            frameCount = document.frames.size,
            eventCount = document.events.size,
            deviceOutputDir = "app-specific-files/fixtures/${scenario.name}",
        )
        File(outputDir, "summary.json").writeText(prettyJson.encodeToString(summary), Charsets.UTF_8)
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { byte -> "%02x".format(byte) }
    }

    private fun assertTimestampsNonDecreasing(document: ReplayDocument) {
        var prevFrame = -1L
        document.frames.forEachIndexed { index, frame ->
            if (frame.timestampMs < prevFrame) {
                error("ContractFailed: frame[$index] timestamp decreased")
            }
            prevFrame = frame.timestampMs
        }
        var prevEvent = -1L
        document.events.forEachIndexed { index, event ->
            if (event.timestampMs < prevEvent) {
                error("ContractFailed: event[$index] timestamp decreased")
            }
            prevEvent = event.timestampMs
        }
    }

    val FIXTURE_NAME_REGEX = Regex("^[a-z0-9]+(?:-[a-z0-9]+)*$")
}

data class FixtureFreshness(
    val runId: String = UUID.randomUUID().toString(),
    val generatedAtMs: Long = System.currentTimeMillis(),
    val deviceFingerprint: String,
)

data class FixtureScenario(
    val name: String,
    val minimumFullSnapshots: Int,
    val requiredEvents: List<String>,
    val buildExpected: (ReplayDocument) -> FixtureExpected,
)

object FixtureScenarios {
    val basicView = FixtureScenario(
        name = "basic-view",
        minimumFullSnapshots = 3,
        requiredEvents = listOf(
            "recordingStarted",
            "click",
            "scroll",
            "recordingStopped",
        ),
        buildExpected = { document ->
            val initialAt = firstTimestampWithText(document, "Dynamic text: 0")
                ?: error("ContractFailed: basic-view missing Dynamic text: 0")
            val afterBumpAt = firstTimestampWithText(document, "Dynamic text: 1")
                ?: error("ContractFailed: basic-view missing Dynamic text: 1")
            FixtureExpected(
                fixtureId = "v1/basic-view",
                checkpoints = listOf(
                    FixtureCheckpoint(
                        name = "initial",
                        positionMs = initialAt,
                        requiredNodeTexts = listOf("Dynamic text: 0"),
                    ),
                    FixtureCheckpoint(
                        name = "after-text-change",
                        positionMs = afterBumpAt,
                        requiredNodeTexts = listOf("Dynamic text: 1"),
                    ),
                ),
                requiredEventTypes = listOf("click", "scroll"),
                forbiddenPlainTexts = emptyList(),
            )
        },
    )

    val pauseResume = FixtureScenario(
        name = "pause-resume",
        minimumFullSnapshots = 3,
        requiredEvents = listOf(
            "recordingStarted",
            "recordingPaused",
            "recordingResumed",
            "recordingStopped",
        ),
        buildExpected = { document ->
            val pausedAt = document.events.firstOrNull { it.type == "recordingPaused" }?.timestampMs
                ?: error("ContractFailed: pause-resume missing recordingPaused")
            val resumedAt = document.events.firstOrNull { it.type == "recordingResumed" }?.timestampMs
                ?: error("ContractFailed: pause-resume missing recordingResumed")
            FixtureExpected(
                fixtureId = "v1/pause-resume",
                checkpoints = listOf(
                    FixtureCheckpoint(
                        name = "before-pause",
                        positionMs = pausedAt,
                        requiredNodeTexts = listOf("Dynamic text: 0"),
                    ),
                    FixtureCheckpoint(
                        name = "after-resume",
                        positionMs = resumedAt,
                        requiredNodeTexts = listOf("Dynamic text: 0"),
                    ),
                ),
                requiredEventTypes = listOf(
                    "recordingPaused",
                    "recordingResumed",
                ),
                forbiddenPlainTexts = emptyList(),
            )
        },
    )

    val privacyEditText = FixtureScenario(
        name = "privacy-edit-text",
        minimumFullSnapshots = 2,
        requiredEvents = listOf(
            "recordingStarted",
            "recordingStopped",
        ),
        buildExpected = { document ->
            val hasEditText = document.frames
                .filterIsInstance<FullSnapshotFrame>()
                .any { frame -> frame.nodes.any { it.type == "editText" } }
            if (!hasEditText) {
                error("ContractFailed: privacy-edit-text missing editText nodes")
            }
            val endAt = document.frames.lastOrNull()?.timestampMs ?: 0L
            FixtureExpected(
                fixtureId = "v1/privacy-edit-text",
                checkpoints = listOf(
                    FixtureCheckpoint(
                        name = "final",
                        positionMs = endAt,
                        requiredNodeTypes = listOf("editText"),
                    ),
                ),
                requiredEventTypes = emptyList(),
                forbiddenPlainTexts = listOf("secret-password", "plain-secret-value"),
            )
        },
    )

    private fun firstTimestampWithText(document: ReplayDocument, text: String): Long? {
        for (frame in document.frames) {
            if (frame !is FullSnapshotFrame) continue
            if (frame.nodes.any { it.text == text }) return frame.timestampMs
        }
        return null
    }
}
