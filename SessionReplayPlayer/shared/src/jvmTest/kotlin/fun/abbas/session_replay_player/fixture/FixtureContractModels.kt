package `fun`.abbas.session_replay_player.fixture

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
    /** Minimum Diff frames (synthetic Diff packages set this > 0). */
    val minimumDiffFrames: Int = 0,
    /** Minimum Screenshot frames. */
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
    /** Optional: Full | Diff | Recovery | Screenshot | None */
    val requiredFrameKind: String? = null,
    val requiredScreenId: String? = null,
)

@Serializable
data class PositionWindowMs(
    val min: Long,
    val max: Long,
)

enum class FixtureFailureKind {
    ContractFailed,
    DecodeFailed,
    TimelineFailed,
    ExpectationFailed,
    PrivacyFailed,
}

class FixtureAssertionException(
    val kind: FixtureFailureKind,
    val fixtureId: String,
    val scenario: String?,
    val checkpoint: String?,
    val positionMs: Long?,
    detail: String,
) : AssertionError(buildMessage(kind, fixtureId, scenario, checkpoint, positionMs, detail)) {
    companion object {
        private fun buildMessage(
            kind: FixtureFailureKind,
            fixtureId: String,
            scenario: String?,
            checkpoint: String?,
            positionMs: Long?,
            detail: String,
        ): String = buildString {
            append(kind.name)
            append(": fixtureId=").append(fixtureId)
            if (!scenario.isNullOrBlank()) append(" scenario=").append(scenario)
            if (!checkpoint.isNullOrBlank()) append(" checkpoint=").append(checkpoint)
            if (positionMs != null) append(" positionMs=").append(positionMs)
            append(" — ").append(detail)
        }
    }
}
