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

    val privacyControls = FixtureScenario(
        name = "privacy-controls",
        minimumFullSnapshots = 2,
        requiredEvents = listOf(
            "recordingStarted",
            "recordingStopped",
        ),
        buildExpected = { document ->
            val frames = document.frames.filterIsInstance<FullSnapshotFrame>()
            val blockedNodes = frames.flatMap { frame ->
                frame.nodes.filter { it.type == "blocked" }
            }
            if (blockedNodes.isEmpty()) {
                error("ContractFailed: privacy-controls missing blocked node")
            }
            for (node in blockedNodes) {
                if (node.text != null) {
                    error("ContractFailed: blocked node ${node.id} must have text=null")
                }
                if (node.resourceId != null) {
                    error("ContractFailed: blocked node ${node.id} must have resourceId=null")
                }
                if (node.children.isNotEmpty()) {
                    error("ContractFailed: blocked node ${node.id} must have empty children")
                }
                if (!(node.right > node.left && node.bottom > node.top)) {
                    error("ContractFailed: blocked node ${node.id} must have non-zero bounds")
                }
                if (!node.left.isFinite() || !node.top.isFinite() ||
                    !node.right.isFinite() || !node.bottom.isFinite()
                ) {
                    error("ContractFailed: blocked node ${node.id} bounds must be finite")
                }
            }
            val hasEditText = frames.any { frame -> frame.nodes.any { it.type == "editText" } }
            if (!hasEditText) {
                error("ContractFailed: privacy-controls missing editText nodes")
            }
            val hasPublic = frames.any { frame ->
                frame.nodes.any { it.text == "PublicAlias" }
            }
            if (!hasPublic) {
                error("ContractFailed: privacy-controls missing PublicAlias unmask text")
            }
            val endAt = document.frames.lastOrNull()?.timestampMs ?: 0L
            FixtureExpected(
                fixtureId = "v1/privacy-controls",
                checkpoints = listOf(
                    FixtureCheckpoint(
                        name = "final",
                        positionMs = endAt,
                        requiredNodeTexts = listOf("PublicAlias", "••••"),
                        requiredNodeTypes = listOf("editText", "blocked"),
                    ),
                ),
                requiredEventTypes = emptyList(),
                forbiddenPlainTexts = listOf(
                    "SECRET_EDIT_TEXT_9F31",
                    "SECRET_PASSWORD_7A22",
                    "SECRET_BLOCKED_CHILD_4C18",
                    "BlockedChildSecret",
                    "MaskedAccountName",
                ),
            )
        },
    )

    val recyclerScroll = FixtureScenario(
        name = "recycler-scroll",
        minimumFullSnapshots = 3,
        requiredEvents = listOf(
            "recordingStarted",
            "scroll",
            "recordingStopped",
        ),
        buildExpected = { document ->
            val initialAt = firstTimestampWithText(document, "Item 1")
                ?: error("ContractFailed: recycler-scroll missing Item 1")
            val afterScrollText = sequenceOf("Item 20", "Item 18", "Item 15", "Item 12")
                .firstOrNull { firstTimestampWithText(document, it) != null }
                ?: error("ContractFailed: recycler-scroll missing post-scroll item text")
            val afterScrollAt = firstTimestampWithText(document, afterScrollText)!!
            FixtureExpected(
                fixtureId = "v1/recycler-scroll",
                checkpoints = listOf(
                    FixtureCheckpoint(
                        name = "initial-list",
                        positionMs = initialAt,
                        requiredNodeTexts = listOf("Item 1"),
                        requiredScreenId = "MainActivity",
                    ),
                    FixtureCheckpoint(
                        name = "after-scroll",
                        positionMs = afterScrollAt,
                        requiredNodeTexts = listOf(afterScrollText),
                        requiredScreenId = "MainActivity",
                    ),
                ),
                requiredEventTypes = listOf("scroll"),
                forbiddenPlainTexts = emptyList(),
            )
        },
    )

    val screenNavigation = FixtureScenario(
        name = "screen-navigation",
        minimumFullSnapshots = 4,
        requiredEvents = listOf(
            "recordingStarted",
            "activityChanged",
            "recordingStopped",
        ),
        buildExpected = { document ->
            val homeAt = firstTimestampWithScreenId(document, "MainActivity")
                ?: error("ContractFailed: screen-navigation missing MainActivity Full")
            val detailAt = firstTimestampWithScreenId(document, "DetailActivity")
                ?: error("ContractFailed: screen-navigation missing DetailActivity Full")
            val homeReturnAt = document.frames
                .filterIsInstance<FullSnapshotFrame>()
                .filter { it.screenId == "MainActivity" && it.timestampMs > detailAt }
                .minByOrNull { it.timestampMs }
                ?.timestampMs
                ?: error("ContractFailed: screen-navigation missing return-to-Main Full")
            FixtureExpected(
                fixtureId = "v1/screen-navigation",
                checkpoints = listOf(
                    FixtureCheckpoint(
                        name = "home",
                        positionMs = homeAt,
                        requiredNodeTexts = listOf("Screen: Home"),
                        requiredScreenId = "MainActivity",
                    ),
                    FixtureCheckpoint(
                        name = "detail",
                        positionMs = detailAt,
                        requiredNodeTexts = listOf("Screen: Detail"),
                        requiredScreenId = "DetailActivity",
                    ),
                    FixtureCheckpoint(
                        name = "home-return",
                        positionMs = homeReturnAt,
                        requiredNodeTexts = listOf("Screen: Home"),
                        requiredScreenId = "MainActivity",
                    ),
                ),
                requiredEventTypes = listOf("activityChanged"),
                forbiddenPlainTexts = emptyList(),
            )
        },
    )

    val composeControls = FixtureScenario(
        name = "compose-controls",
        minimumFullSnapshots = 2,
        requiredEvents = listOf(
            "recordingStarted",
            "recordingStopped",
        ),
        buildExpected = { document ->
            val frames = document.frames.filterIsInstance<FullSnapshotFrame>()
            val blockedNodes = frames.flatMap { frame ->
                frame.nodes.filter { it.type == "blocked" }
            }
            if (blockedNodes.isEmpty()) {
                error("ContractFailed: compose-controls missing blocked node")
            }
            for (node in blockedNodes) {
                if (node.text != null) {
                    error("ContractFailed: blocked node ${node.id} must have text=null")
                }
                if (node.resourceId != null) {
                    error("ContractFailed: blocked node ${node.id} must have resourceId=null")
                }
                if (node.children.isNotEmpty()) {
                    error("ContractFailed: blocked node ${node.id} must have empty children")
                }
                if (!(node.right > node.left && node.bottom > node.top)) {
                    error("ContractFailed: blocked node ${node.id} must have non-zero bounds")
                }
            }
            val requiredTypes = listOf("text", "button", "editText", "recyclerView", "blocked")
            for (type in requiredTypes) {
                if (frames.none { frame -> frame.nodes.any { it.type == type } }) {
                    error("ContractFailed: compose-controls missing type=$type")
                }
            }
            if (frames.none { frame -> frame.nodes.any { it.text == "ComposePublicAlias" } }) {
                error("ContractFailed: compose-controls missing ComposePublicAlias")
            }
            val dynamic0 = firstTimestampWithText(document, "ComposeDynamic: 0")
                ?: error("ContractFailed: compose-controls missing ComposeDynamic: 0")
            val dynamic1 = firstTimestampWithText(document, "ComposeDynamic: 1")
                ?: error("ContractFailed: compose-controls missing ComposeDynamic: 1 after bump")
            if (dynamic1 < dynamic0) {
                error("ContractFailed: compose-controls dynamic timestamps out of order")
            }
            val endAt = document.frames.lastOrNull()?.timestampMs ?: 0L
            FixtureExpected(
                fixtureId = "v1/compose-controls",
                checkpoints = listOf(
                    FixtureCheckpoint(
                        name = "initial",
                        positionMs = dynamic0,
                        requiredNodeTexts = listOf("ComposeDynamic: 0", "ComposePublicAlias", "••••"),
                        requiredNodeTypes = listOf("editText", "blocked", "recyclerView", "button"),
                    ),
                    FixtureCheckpoint(
                        name = "after-state-bump",
                        positionMs = dynamic1,
                        requiredNodeTexts = listOf("ComposeDynamic: 1", "ComposePublicAlias"),
                    ),
                    FixtureCheckpoint(
                        name = "final",
                        positionMs = endAt,
                        requiredNodeTypes = listOf("editText", "blocked"),
                    ),
                ),
                requiredEventTypes = emptyList(),
                forbiddenPlainTexts = listOf(
                    "SECRET_EDIT_TEXT_9F31",
                    "SECRET_PASSWORD_7A22",
                    "ComposeBlockedSecret",
                    "ComposeMaskedName",
                ),
            )
        },
    )

    val mixedViewCompose = FixtureScenario(
        name = "mixed-view-compose",
        minimumFullSnapshots = 2,
        requiredEvents = listOf(
            "recordingStarted",
            "recordingStopped",
        ),
        buildExpected = { document ->
            val frames = document.frames.filterIsInstance<FullSnapshotFrame>()
            val frame = frames.lastOrNull()
                ?: error("ContractFailed: mixed-view-compose missing Full Snapshot")
            val byId = frame.nodes.associateBy { it.id }
            val viewLabel = frame.nodes.firstOrNull { it.text == "ViewSidePublic" }
                ?: error("ContractFailed: mixed-view-compose missing ViewSidePublic")
            val composeLabel = frame.nodes.firstOrNull { it.text == "ComposeUnderView" }
                ?: error("ContractFailed: mixed-view-compose missing ComposeUnderView")
            val composeParentId = composeLabel.parentId
                ?: error("ContractFailed: ComposeUnderView must hang under ComposeView container")
            val composeParent = byId[composeParentId]
                ?: error("ContractFailed: ComposeUnderView parent missing from frame")
            if (composeParent.id == viewLabel.id) {
                error("ContractFailed: Compose node must not use the View label as parent")
            }
            // Compose label should not be a root sibling-only tree; parent must itself have a parent
            // (ComposeView under the activity content hierarchy).
            if (composeParent.parentId == null) {
                error("ContractFailed: ComposeView host must not be an unbound root")
            }
            if (frame.nodes.none { it.type == "blocked" }) {
                error("ContractFailed: mixed-view-compose missing blocked node")
            }
            val endAt = frame.timestampMs
            FixtureExpected(
                fixtureId = "v1/mixed-view-compose",
                checkpoints = listOf(
                    FixtureCheckpoint(
                        name = "final",
                        positionMs = endAt,
                        requiredNodeTexts = listOf("ViewSidePublic", "ComposeUnderView"),
                        requiredNodeTypes = listOf("blocked", "text"),
                        requiredScreenId = "MixedViewComposeActivity",
                    ),
                ),
                requiredEventTypes = emptyList(),
                forbiddenPlainTexts = listOf("MixedBlockedSecret"),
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

    private fun firstTimestampWithScreenId(document: ReplayDocument, screenId: String): Long? {
        for (frame in document.frames) {
            if (frame !is FullSnapshotFrame) continue
            if (frame.screenId == screenId) return frame.timestampMs
        }
        return null
    }
}
