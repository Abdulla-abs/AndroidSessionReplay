package `fun`.abbas.replay.recorder.writer

import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.sink.FileReplaySink
import `fun`.abbas.replay.recorder.sink.FileReplaySinkConfig
import `fun`.abbas.replay.recorder.writer.model.FullSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayDocument
import `fun`.abbas.replay.recorder.writer.model.ReplayEvent
import `fun`.abbas.replay.recorder.writer.model.ReplayHeader
import `fun`.abbas.replay.recorder.writer.model.ReplayNode
import `fun`.abbas.replay.recorder.writer.model.ReplayResource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

class ReplayWriterSha256Test {
    @OptIn(ExperimentalEncodingApi::class)
    @Test
    fun acceptsMatchingResourceSha256() {
        val bytes = byteArrayOf(1, 2, 3, 4)
        val doc = validDocument().copy(
            resources = listOf(
                ReplayResource(
                    id = "img",
                    type = "image",
                    mimeType = "image/png",
                    width = 1,
                    height = 1,
                    byteSize = bytes.size.toLong(),
                    sha256 = ReplaySha256.hex(bytes),
                    data = Base64.encode(bytes),
                ),
            ),
        )
        assertNull(ReplayWriterValidator.validate(doc))
    }

    @OptIn(ExperimentalEncodingApi::class)
    @Test
    fun rejectsMismatchedResourceSha256() {
        val bytes = byteArrayOf(1, 2, 3, 4)
        val doc = validDocument().copy(
            resources = listOf(
                ReplayResource(
                    id = "img",
                    type = "image",
                    mimeType = "image/png",
                    width = 1,
                    height = 1,
                    byteSize = bytes.size.toLong(),
                    sha256 = "0".repeat(64),
                    data = Base64.encode(bytes),
                ),
            ),
        )
        val error = ReplayWriterValidator.validate(doc)
        assertNotNull(error)
        assertTrue(error!!.contains("sha256 mismatch"))
        assertTrue(error.contains("img"))
    }

    @Test
    fun rejectsMissingDataWhenByteSizePositive() {
        val doc = validDocument().copy(
            resources = listOf(
                ReplayResource(
                    id = "img",
                    type = "image",
                    mimeType = "image/png",
                    width = 1,
                    height = 1,
                    byteSize = 4,
                    data = null,
                ),
            ),
        )
        val error = ReplayWriterValidator.validate(doc)
        assertNotNull(error)
        assertTrue(error!!.contains("data is missing"))
    }

    @Test
    fun acceptsZeroByteResourceWithoutData() {
        val doc = validDocument().copy(
            resources = listOf(
                ReplayResource(
                    id = "empty",
                    type = "image",
                    mimeType = "image/png",
                    width = 1,
                    height = 1,
                    byteSize = 0,
                    sha256 = ReplaySha256.hex(ByteArray(0)),
                    data = null,
                ),
            ),
        )
        assertNull(ReplayWriterValidator.validate(doc))
    }
}

class ReplayFileIntegrityCheckerTest {
    @Test
    fun acceptsWrittenReplayFile() {
        val dir = kotlin.io.path.createTempDirectory(prefix = "integrity-ok").toFile()
        try {
            val output = ReplayOutput(dir, "sample.replay")
            val document = validDocument()
            val write = AtomicReplayFileWriter(maxFileBytes = 1024 * 1024).write(document, output)
            assertTrue(write.isSuccess)
            val check = ReplayFileIntegrityChecker(maxFileBytes = 1024 * 1024).check(output.finalFile)
            assertTrue(check.isSuccess)
            val report = check.getOrThrow()
            assertEquals(1, report.frameCount)
            assertEquals(1, report.eventCount)
            assertTrue(report.fileBytes > 0)
            assertEquals(64, report.fileSha256.length)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun rejectsTruncatedJson() {
        val dir = kotlin.io.path.createTempDirectory(prefix = "integrity-trunc").toFile()
        try {
            val file = File(dir, "broken.replay")
            file.writeText("""{"format":"android-session-replay","version":1""")
            val check = ReplayFileIntegrityChecker(maxFileBytes = 1024 * 1024).check(file)
            assertTrue(check.isFailure)
            assertTrue(check.exceptionOrNull()!!.message!!.contains("JSON"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun rejectsWhenExceedingMaxFileBytes() {
        val dir = kotlin.io.path.createTempDirectory(prefix = "integrity-limit").toFile()
        try {
            val file = File(dir, "big.replay")
            file.writeBytes(ByteArray(64) { 1 })
            val check = ReplayFileIntegrityChecker(maxFileBytes = 16).check(file)
            assertTrue(check.isFailure)
            assertTrue(check.exceptionOrNull()!!.message!!.contains("maxFileBytes"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun rejectsInvalidUtf8ThatWouldOtherwiseLookLikeValidJson() {
        val dir = kotlin.io.path.createTempDirectory(prefix = "integrity-utf8").toFile()
        try {
            val validJson = ReplayJson.format.encodeToString(
                ReplayDocument.serializer(),
                validDocument(),
            )
            // Inject an illegal UTF-8 byte inside the orientation string value.
            // Lenient decoding would replace it with U+FFFD and may still parse/validate.
            val marker = "\"orientation\":\""
            val markerIndex = validJson.indexOf(marker)
            assertTrue(markerIndex >= 0)
            val insertAt = markerIndex + marker.length
            val bytes = validJson.toByteArray(Charsets.UTF_8)
            val corrupted = bytes.copyOf(bytes.size + 1)
            System.arraycopy(bytes, insertAt, corrupted, insertAt + 1, bytes.size - insertAt)
            corrupted[insertAt] = 0xFF.toByte()

            val file = File(dir, "bad-utf8.replay")
            file.writeBytes(corrupted)

            val check = ReplayFileIntegrityChecker(maxFileBytes = 1024 * 1024).check(file)
            assertTrue(check.isFailure)
            assertTrue(
                check.exceptionOrNull()!!.message!!.contains("UTF-8"),
            )
        } finally {
            dir.deleteRecursively()
        }
    }
}

class PendingReplayRecoveryTest {
    @Test
    fun recoversSyncedSegmentsAfterProcessDeath() {
        val dir = kotlin.io.path.createTempDirectory(prefix = "recover-segments").toFile()
        try {
            val output = ReplayOutput(dir, "session.replay")
            val document = validDocument()
            val sink = FileReplaySink(
                output = output,
                maxFileBytes = 1024 * 1024,
                finalizationHeadroomBytes = 8 * 1024,
                maxDurationMs = 60_000,
                config = FileReplaySinkConfig(segmentMaxItems = 1),
            )
            sink.open(document.header)
            document.frames.forEach { sink.append(`fun`.abbas.replay.recorder.sink.ReplayMessage.Frame(it)) }
            document.events.forEach { sink.append(`fun`.abbas.replay.recorder.sink.ReplayMessage.Event(it)) }
            sink.flush()

            val results = PendingReplayRecovery(ReplayFileIntegrityChecker(1024 * 1024)).recover(dir)

            assertEquals(1, results.size)
            assertTrue(results.single() is PendingReplayResult.Recovered)
            assertTrue(output.finalFile.exists())
            assertFalse(File(dir, ".session.segments").exists())
            assertTrue(ReplayFileIntegrityChecker(1024 * 1024).check(output.finalFile).isSuccess)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun recoversValidTempToFinal() {
        val dir = kotlin.io.path.createTempDirectory(prefix = "recover-ok").toFile()
        try {
            val output = ReplayOutput(dir, "session.replay")
            writeTempOnly(output, validDocument())
            assertTrue(output.tempFile.exists())
            assertFalse(output.finalFile.exists())

            val results = PendingReplayRecovery(ReplayFileIntegrityChecker(1024 * 1024))
                .recover(dir)
            assertEquals(1, results.size)
            assertTrue(results[0] is PendingReplayResult.Recovered)
            assertTrue(output.finalFile.exists())
            assertFalse(output.tempFile.exists())
            assertTrue(ReplayFileIntegrityChecker(1024 * 1024).check(output.finalFile).isSuccess)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun rejectsTruncatedTempAndRetainsIt() {
        val dir = kotlin.io.path.createTempDirectory(prefix = "recover-trunc").toFile()
        try {
            val temp = File(dir, "session.replay.tmp")
            temp.writeText("""{"format":"android-session-replay"""")
            val results = PendingReplayRecovery(ReplayFileIntegrityChecker(1024 * 1024))
                .recover(dir)
            assertEquals(1, results.size)
            assertTrue(results[0] is PendingReplayResult.Rejected)
            assertTrue(temp.exists())
            assertFalse(File(dir, "session.replay").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun rejectsStructurallyInvalidTemp() {
        val dir = kotlin.io.path.createTempDirectory(prefix = "recover-struct").toFile()
        try {
            val output = ReplayOutput(dir, "session.replay")
            writeTempOnly(output, validDocument().copy(format = "wrong-format"))
            val results = PendingReplayRecovery(ReplayFileIntegrityChecker(1024 * 1024))
                .recover(dir)
            assertEquals(1, results.size)
            assertTrue(results[0] is PendingReplayResult.Rejected)
            assertTrue(output.tempFile.exists())
            assertFalse(output.finalFile.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @OptIn(ExperimentalEncodingApi::class)
    @Test
    fun rejectsTempWithWrongResourceSha256() {
        val dir = kotlin.io.path.createTempDirectory(prefix = "recover-sha").toFile()
        try {
            val bytes = byteArrayOf(9, 8, 7)
            val bad = validDocument().copy(
                resources = listOf(
                    ReplayResource(
                        id = "img",
                        type = "image",
                        mimeType = "image/png",
                        width = 1,
                        height = 1,
                        byteSize = bytes.size.toLong(),
                        sha256 = "a".repeat(64),
                        data = Base64.encode(bytes),
                    ),
                ),
            )
            val output = ReplayOutput(dir, "session.replay")
            // Write raw JSON so the on-disk hash is wrong without going through AtomicReplayFileWriter.
            output.tempFile.writeText(
                ReplayJson.format.encodeToString(ReplayDocument.serializer(), bad),
            )
            val results = PendingReplayRecovery(ReplayFileIntegrityChecker(1024 * 1024))
                .recover(dir)
            assertEquals(1, results.size)
            val rejected = results[0] as PendingReplayResult.Rejected
            assertTrue(rejected.reason.contains("sha256"))
            assertTrue(output.tempFile.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun doesNotOverwriteValidFinalFile() {
        val dir = kotlin.io.path.createTempDirectory(prefix = "recover-keep-final").toFile()
        try {
            val output = ReplayOutput(dir, "session.replay")
            AtomicReplayFileWriter(1024 * 1024).write(validDocument(), output).getOrThrow()
            val original = output.finalFile.readText()

            val other = validDocument().copy(
                events = listOf(ReplayEvent(type = "recordingStarted", timestampMs = 0),
                    ReplayEvent(type = "click", timestampMs = 1)),
            )
            writeTempOnly(output, other)

            val results = PendingReplayRecovery(ReplayFileIntegrityChecker(1024 * 1024))
                .recover(dir)
            assertEquals(1, results.size)
            assertTrue(results[0] is PendingReplayResult.Ignored)
            assertEquals(original, output.finalFile.readText())
            assertTrue(output.tempFile.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun recoversWhenFinalIsCorruptAndTempIsValid() {
        val dir = kotlin.io.path.createTempDirectory(prefix = "recover-replace-corrupt").toFile()
        try {
            val output = ReplayOutput(dir, "session.replay")
            output.finalFile.writeText("{not-json")
            writeTempOnly(output, validDocument())

            val results = PendingReplayRecovery(ReplayFileIntegrityChecker(1024 * 1024))
                .recover(dir)
            assertEquals(1, results.size)
            assertTrue(results[0] is PendingReplayResult.Recovered)
            assertTrue(output.finalFile.exists())
            assertFalse(output.tempFile.exists())
            assertTrue(ReplayFileIntegrityChecker(1024 * 1024).check(output.finalFile).isSuccess)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun recoveryIsIdempotent() {
        val dir = kotlin.io.path.createTempDirectory(prefix = "recover-idem").toFile()
        try {
            val output = ReplayOutput(dir, "session.replay")
            writeTempOnly(output, validDocument())
            val recovery = PendingReplayRecovery(ReplayFileIntegrityChecker(1024 * 1024))
            val first = recovery.recover(dir)
            assertTrue(first.single() is PendingReplayResult.Recovered)
            val second = recovery.recover(dir)
            assertTrue(second.isEmpty())
            assertTrue(output.finalFile.exists())
            assertFalse(output.tempFile.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun safeRecoverPending_mapsThrownExceptionToFailed_notEmptyList() {
        val dir = kotlin.io.path.createTempDirectory(prefix = "recover-safe").toFile()
        try {
            val boom = IllegalStateException("simulated scan failure")
            val results = safeRecoverPending(dir) {
                throw boom
            }
            assertEquals(1, results.size)
            val failed = results.single() as PendingReplayResult.Failed
            assertEquals(dir, failed.directory)
            assertTrue(failed.reason.contains("simulated scan failure"))
            assertEquals(boom, failed.cause)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun safeRecoverPending_preservesSuccessfulResults() {
        val dir = kotlin.io.path.createTempDirectory(prefix = "recover-safe-ok").toFile()
        try {
            val output = ReplayOutput(dir, "session.replay")
            writeTempOnly(output, validDocument())
            val results = safeRecoverPending(dir) {
                PendingReplayRecovery(ReplayFileIntegrityChecker(1024 * 1024)).recover(dir)
            }
            assertEquals(1, results.size)
            assertTrue(results.single() is PendingReplayResult.Recovered)
        } finally {
            dir.deleteRecursively()
        }
    }
}

@OptIn(ExperimentalEncodingApi::class)
private fun writeTempOnly(output: ReplayOutput, document: ReplayDocument) {
    output.directory.mkdirs()
    val json = ReplayJson.format.encodeToString(ReplayDocument.serializer(), document)
    output.tempFile.writeText(json)
}

private fun validDocument(): ReplayDocument = ReplayDocument(
    format = "android-session-replay",
    version = 1,
    header = ReplayHeader(
        createdAtMs = 1,
        screenWidthPx = 1080,
        screenHeightPx = 2400,
        density = 3.0,
        orientation = "portrait",
        recorderVersion = "0.1.0",
    ),
    frames = listOf(
        FullSnapshotFrame(
            timestampMs = 0,
            nodes = listOf(
                ReplayNode(
                    id = 1,
                    parentId = null,
                    type = "container",
                    left = 0.0,
                    top = 0.0,
                    right = 100.0,
                    bottom = 200.0,
                    visibility = "visible",
                    alpha = 1.0,
                    children = emptyList(),
                ),
            ),
        ),
    ),
    events = listOf(ReplayEvent(type = "recordingStarted", timestampMs = 0)),
)
