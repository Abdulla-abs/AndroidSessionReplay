package `fun`.abbas.session_replay_player.fixture

import `fun`.abbas.session_replay_player.replay.decoder.JsonReplayDecoder
import `fun`.abbas.session_replay_player.replay.model.DiffFrame
import `fun`.abbas.session_replay_player.replay.model.FullSnapshotFrame
import `fun`.abbas.session_replay_player.replay.model.ReplayDocument
import `fun`.abbas.session_replay_player.replay.model.ScreenshotFrame
import `fun`.abbas.session_replay_player.replay.timeline.FullSnapshotTimeline
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Loads committed cross-project fixtures and asserts decoder/timeline/expected contracts.
 * Uses the formal [JsonReplayDecoder] and [FullSnapshotTimeline] — never raw JSON field poking.
 */
class CrossProjectFixtureRunner(
    private val decoder: JsonReplayDecoder = JsonReplayDecoder(),
    private val json: Json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        isLenient = false
    },
) {
    fun runAllFromClasspath(rootResourcePath: String = "fixtures/v1"): List<String> {
        val rootUrl = Thread.currentThread().contextClassLoader.getResource(rootResourcePath)
            ?: javaClass.classLoader.getResource(rootResourcePath)
            ?: return emptyList()
        val root = File(rootUrl.toURI())
        if (!root.isDirectory) return emptyList()
        return root.listFiles()
            ?.filter { it.isDirectory && !it.name.startsWith(".") }
            ?.sortedBy { it.name }
            ?.map { dir ->
                runDirectory(dir)
                dir.name
            }
            .orEmpty()
    }

    fun runDirectory(fixtureDir: File) {
        val manifestFile = File(fixtureDir, "manifest.json")
        val expectedFile = File(fixtureDir, "expected.json")
        if (!manifestFile.isFile || !expectedFile.isFile) {
            throw FixtureAssertionException(
                kind = FixtureFailureKind.ContractFailed,
                fixtureId = fixtureDir.name,
                scenario = null,
                checkpoint = null,
                positionMs = null,
                detail = "manifest.json or expected.json missing",
            )
        }

        val manifest = json.decodeFromString(FixtureManifest.serializer(), manifestFile.readText(StandardCharsets.UTF_8))
        val expected = json.decodeFromString(FixtureExpected.serializer(), expectedFile.readText(StandardCharsets.UTF_8))

        validateManifestShape(fixtureDir, manifest)
        if (expected.fixtureId != manifest.fixtureId) {
            fail(
                FixtureFailureKind.ContractFailed,
                manifest,
                detail = "expected.fixtureId mismatch: ${expected.fixtureId}",
            )
        }

        val replayFile = File(fixtureDir, manifest.replayFile)
        if (!replayFile.isFile || replayFile.length() <= 0L) {
            fail(
                FixtureFailureKind.ContractFailed,
                manifest,
                detail = "replay file missing or empty: ${manifest.replayFile}",
            )
        }
        if (replayFile.parentFile?.canonicalFile != fixtureDir.canonicalFile) {
            fail(
                FixtureFailureKind.ContractFailed,
                manifest,
                detail = "replayFile must stay inside fixture directory",
            )
        }

        val document = decoder.decode(replayFile.readText(StandardCharsets.UTF_8)).getOrElse { error ->
            fail(
                FixtureFailureKind.DecodeFailed,
                manifest,
                detail = error.message ?: error.toString(),
            )
        }

        if (document.format != manifest.format || document.version != manifest.version) {
            fail(
                FixtureFailureKind.ContractFailed,
                manifest,
                detail = "format/version mismatch with replay",
            )
        }

        assertRequirements(manifest, document)
        assertForbiddenTexts(manifest, expected, document, replayFile)

        val timeline = FullSnapshotTimeline.create(document).getOrElse { error ->
            fail(
                FixtureFailureKind.TimelineFailed,
                manifest,
                detail = error.message ?: error.toString(),
            )
        }

        for (eventType in expected.requiredEventTypes) {
            if (document.events.none { it.type == eventType }) {
                fail(
                    FixtureFailureKind.ExpectationFailed,
                    manifest,
                    detail = "requiredEventType missing: $eventType",
                )
            }
        }

        for (checkpoint in expected.checkpoints) {
            assertCheckpoint(manifest, timeline, checkpoint)
        }
    }

    private fun validateManifestShape(fixtureDir: File, manifest: FixtureManifest) {
        val expectedId = "v1/${fixtureDir.name}"
        if (manifest.fixtureId != expectedId) {
            fail(
                FixtureFailureKind.ContractFailed,
                manifest,
                detail = "fixtureId must equal $expectedId",
            )
        }
        if (!NAME_REGEX.matches(fixtureDir.name)) {
            fail(
                FixtureFailureKind.ContractFailed,
                manifest,
                detail = "directory name must be lowercase letters, digits, hyphens",
            )
        }
        if (manifest.replayFile != "${fixtureDir.name}.replay") {
            fail(
                FixtureFailureKind.ContractFailed,
                manifest,
                detail = "replayFile must equal ${fixtureDir.name}.replay",
            )
        }
        if (manifest.producer.project.isBlank() ||
            manifest.producer.recorderVersion.isBlank() ||
            manifest.producer.scenario.isBlank()
        ) {
            fail(
                FixtureFailureKind.ContractFailed,
                manifest,
                detail = "producer fields must be non-blank",
            )
        }
    }

    private fun assertRequirements(manifest: FixtureManifest, document: ReplayDocument) {
        val fullCount = document.frames.count { it is FullSnapshotFrame }
        if (fullCount < manifest.requirements.minimumFullSnapshots) {
            fail(
                FixtureFailureKind.ContractFailed,
                manifest,
                detail = "fullSnapshots=$fullCount minimum=${manifest.requirements.minimumFullSnapshots}",
            )
        }
        val diffCount = document.frames.count { it is DiffFrame }
        if (diffCount < manifest.requirements.minimumDiffFrames) {
            fail(
                FixtureFailureKind.ContractFailed,
                manifest,
                detail = "diffFrames=$diffCount minimum=${manifest.requirements.minimumDiffFrames}",
            )
        }
        val screenshotCount = document.frames.count { it is ScreenshotFrame }
        if (screenshotCount < manifest.requirements.minimumScreenshotFrames) {
            fail(
                FixtureFailureKind.ContractFailed,
                manifest,
                detail = "screenshotFrames=$screenshotCount minimum=${manifest.requirements.minimumScreenshotFrames}",
            )
        }
        val types = document.events.map { it.type }.toSet()
        val missing = manifest.requirements.requiredEvents.filterNot { it in types }
        if (missing.isNotEmpty()) {
            fail(
                FixtureFailureKind.ContractFailed,
                manifest,
                detail = "missing requiredEvents=$missing",
            )
        }
        if (manifest.requirements.timestampsNonDecreasing) {
            assertNonDecreasing(manifest, document)
        }
    }

    private fun assertNonDecreasing(manifest: FixtureManifest, document: ReplayDocument) {
        var prev = -1L
        document.frames.forEachIndexed { index, frame ->
            if (frame.timestampMs < prev) {
                fail(
                    FixtureFailureKind.TimelineFailed,
                    manifest,
                    detail = "frame[$index] timestamp decreased",
                )
            }
            prev = frame.timestampMs
        }
        prev = -1L
        document.events.forEachIndexed { index, event ->
            if (event.timestampMs < prev) {
                fail(
                    FixtureFailureKind.TimelineFailed,
                    manifest,
                    detail = "event[$index] timestamp decreased",
                )
            }
            prev = event.timestampMs
        }
    }

    private fun assertForbiddenTexts(
        manifest: FixtureManifest,
        expected: FixtureExpected,
        document: ReplayDocument,
        replayFile: File,
    ) {
        if (expected.forbiddenPlainTexts.isEmpty()) return
        val texts = LinkedHashSet<String>()
        for (frame in document.frames) {
            if (frame is FullSnapshotFrame) {
                frame.nodes.mapNotNullTo(texts) { it.text }
            }
        }
        for (resource in document.resources) {
            resource.data?.let { texts.add(it) }
        }
        val raw = replayFile.readText(StandardCharsets.UTF_8)
        for (forbidden in expected.forbiddenPlainTexts) {
            if (texts.any { it.contains(forbidden) } || raw.contains(forbidden)) {
                fail(
                    FixtureFailureKind.PrivacyFailed,
                    manifest,
                    detail = "forbidden plaintext present in decoded model or replay bytes",
                )
            }
        }
    }

    private fun assertCheckpoint(
        manifest: FixtureManifest,
        timeline: FullSnapshotTimeline,
        checkpoint: FixtureCheckpoint,
    ) {
        val positions = resolvePositions(checkpoint)
        if (positions.isEmpty()) {
            fail(
                FixtureFailureKind.ContractFailed,
                manifest,
                checkpoint = checkpoint.name,
                detail = "checkpoint requires positionMs or positionWindowMs",
            )
        }

        var lastError: String? = null
        for (positionMs in positions) {
            val resolved = timeline.resolveAt(positionMs).getOrElse { error ->
                fail(
                    FixtureFailureKind.TimelineFailed,
                    manifest,
                    checkpoint = checkpoint.name,
                    positionMs = positionMs,
                    detail = error.message ?: error.toString(),
                )
            }
            val state = resolved.state
            val nodeTexts = state.nodes.values.mapNotNull { it.text }.toSet()
            val nodeTypes = state.nodes.values.map { it.type }.toSet()
            val missingTexts = checkpoint.requiredNodeTexts.filterNot { it in nodeTexts }
            val missingTypes = checkpoint.requiredNodeTypes.filterNot { it in nodeTypes }
            val frameKindMismatch = checkpoint.requiredFrameKind?.let { required ->
                val actual = resolved.frameKind.name
                if (!actual.equals(required, ignoreCase = true)) {
                    "frameKind expected=$required actual=$actual"
                } else {
                    null
                }
            }
            val screenIdMismatch = checkpoint.requiredScreenId?.let { required ->
                if (state.screenId != required) {
                    "screenId expected=$required actual=${state.screenId}"
                } else {
                    null
                }
            }
            if (missingTexts.isEmpty() &&
                missingTypes.isEmpty() &&
                frameKindMismatch == null &&
                screenIdMismatch == null
            ) {
                return
            }
            lastError = buildString {
                if (missingTexts.isNotEmpty() || missingTypes.isNotEmpty()) {
                    append("missingTexts=$missingTexts missingTypes=$missingTypes")
                }
                frameKindMismatch?.let {
                    if (isNotEmpty()) append(' ')
                    append(it)
                }
                screenIdMismatch?.let {
                    if (isNotEmpty()) append(' ')
                    append(it)
                }
            }
        }

        fail(
            FixtureFailureKind.ExpectationFailed,
            manifest,
            checkpoint = checkpoint.name,
            positionMs = positions.first(),
            detail = lastError ?: "checkpoint not satisfied",
        )
    }

    private fun resolvePositions(checkpoint: FixtureCheckpoint): List<Long> {
        val exact = checkpoint.positionMs
        val window = checkpoint.positionWindowMs
        return when {
            exact != null -> listOf(exact)
            window != null -> {
                require(window.min <= window.max) { "positionWindowMs.min must be <= max" }
                // Sample endpoints and midpoint; generation prefers exact positionMs.
                listOf(window.min, (window.min + window.max) / 2, window.max).distinct()
            }
            else -> emptyList()
        }
    }

    private fun fail(
        kind: FixtureFailureKind,
        manifest: FixtureManifest,
        checkpoint: String? = null,
        positionMs: Long? = null,
        detail: String,
    ): Nothing {
        throw FixtureAssertionException(
            kind = kind,
            fixtureId = manifest.fixtureId,
            scenario = manifest.producer.scenario,
            checkpoint = checkpoint,
            positionMs = positionMs,
            detail = detail,
        )
    }

    companion object {
        private val NAME_REGEX = Regex("^[a-z0-9]+(?:-[a-z0-9]+)*$")
    }
}
