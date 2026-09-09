package `fun`.abbas.replay.fixture

import kotlinx.serialization.Serializable

@Serializable
data class FixtureManifest(
    val fixtureId: String,
    val format: String,
    val version: Int,
    val producer: FixtureProducer,
    val replayFile: String,
    val requirements: FixtureRequirements,
)

@Serializable
data class FixtureProducer(
    val project: String,
    val recorderVersion: String,
    val scenario: String,
)

@Serializable
data class FixtureRequirements(
    val minimumFullSnapshots: Int,
    val requiredEvents: List<String>,
    val timestampsNonDecreasing: Boolean = true,
    val minimumDiffFrames: Int = 0,
    val minimumScreenshotFrames: Int = 0,
)

@Serializable
data class FixtureExpected(
    val fixtureId: String,
    val checkpoints: List<FixtureCheckpoint> = emptyList(),
    val requiredEventTypes: List<String> = emptyList(),
    val forbiddenPlainTexts: List<String> = emptyList(),
)

@Serializable
data class FixtureCheckpoint(
    val name: String,
    val positionMs: Long? = null,
    val positionWindowMs: PositionWindowMs? = null,
    val requiredNodeTexts: List<String> = emptyList(),
    val requiredNodeTypes: List<String> = emptyList(),
    val requiredFrameKind: String? = null,
    val requiredScreenId: String? = null,
)

@Serializable
data class PositionWindowMs(
    val min: Long,
    val max: Long,
)

@Serializable
data class FixtureGenerationSummary(
    val fixtureId: String,
    val scenario: String,
    val status: String,
    val runId: String,
    val generatedAtMs: Long,
    val deviceFingerprint: String,
    val recorderVersion: String,
    val replaySha256: String,
    val replayBytes: Long,
    val frameCount: Int,
    val eventCount: Int,
    /** Logical output location only — never a device absolute path. */
    val deviceOutputDir: String,
)
