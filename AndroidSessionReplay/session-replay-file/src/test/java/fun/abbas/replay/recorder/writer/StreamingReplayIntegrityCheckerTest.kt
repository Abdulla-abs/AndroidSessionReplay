package `fun`.abbas.replay.recorder.writer

import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.writer.model.FullSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayDocument
import `fun`.abbas.replay.recorder.writer.model.ReplayEvent
import `fun`.abbas.replay.recorder.writer.model.ReplayHeader
import `fun`.abbas.replay.recorder.writer.model.ReplayNode
import `fun`.abbas.replay.recorder.writer.model.ReplayResource
import `fun`.abbas.replay.recorder.writer.model.ReplayWindowSnapshot
import `fun`.abbas.replay.recorder.writer.model.SceneSnapshotFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

class StreamingReplayIntegrityCheckerTest {
    @Test
    fun acceptsMinimalLegalReplay() {
        val report = checkOk(validDocument())
        assertEquals(1, report.frameCount)
        assertEquals(1, report.fullSnapshotCount)
        assertEquals(1, report.eventCount)
        assertEquals(0, report.resourceCount)
        assertEquals(64, report.fileSha256.length)
        assertTrue(report.fileBytes > 0)
    }

    @Test
    fun acceptsSceneSnapshotAsFullSnapshotEquivalent() {
        val doc = validDocument().copy(
            version = ReplayWriterValidator.VERSION_V2,
            frames = listOf(
                SceneSnapshotFrame(
                    timestampMs = 0,
                    windows = listOf(
                        ReplayWindowSnapshot(
                            id = "activity:home",
                            name = "Home",
                            windowType = "activity",
                            zIndex = 0,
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
                                ),
                            ),
                        ),
                        ReplayWindowSnapshot(
                            id = "popup:menu:1",
                            name = "menu",
                            windowType = "popup",
                            zIndex = 1,
                            left = 10.0,
                            top = 20.0,
                            right = 10.0,
                            bottom = 20.0,
                            nodes = emptyList(),
                        ),
                    ),
                ),
            ),
        )
        val report = checkOk(doc)
        assertEquals(1, report.frameCount)
        assertEquals(1, report.fullSnapshotCount)
    }

    @Test
    fun acceptsChineseTextAndEscapes() {
        val doc = validDocument().copy(
            frames = listOf(
                FullSnapshotFrame(
                    timestampMs = 0,
                    nodes = listOf(
                        ReplayNode(
                            id = 1,
                            parentId = null,
                            type = "text",
                            left = 0.0,
                            top = 0.0,
                            right = 10.0,
                            bottom = 10.0,
                            visibility = "visible",
                            alpha = 1.0,
                            text = "你好\"\\\n世界",
                        ),
                    ),
                ),
            ),
        )
        assertTrue(check(doc).isSuccess)
    }

    @Test
    fun acceptsEmptyEventsAndResources() {
        val doc = validDocument().copy(events = emptyList(), resources = emptyList())
        val report = checkOk(doc)
        assertEquals(0, report.eventCount)
        assertEquals(0, report.resourceCount)
    }

    @OptIn(ExperimentalEncodingApi::class)
    @Test
    fun acceptsMultipleFramesEventsResources() {
        val bytes = byteArrayOf(1, 2, 3)
        val doc = validDocument().copy(
            frames = listOf(
                fullFrame(0, 1),
                fullFrame(10, 2),
            ),
            events = listOf(
                ReplayEvent(type = "recordingStarted", timestampMs = 0),
                ReplayEvent(type = "click", timestampMs = 5),
                ReplayEvent(type = "recordingStopped", timestampMs = 10),
            ),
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
        val report = checkOk(doc)
        assertEquals(2, report.frameCount)
        assertEquals(2, report.fullSnapshotCount)
        assertEquals(3, report.eventCount)
        assertEquals(1, report.resourceCount)
        assertEquals(10L, report.durationMs)
    }

    @Test
    fun matchesFullCheckerOnValidDocument() {
        val dir = kotlin.io.path.createTempDirectory(prefix = "stream-vs-full").toFile()
        try {
            val file = writeJson(dir, validDocument())
            val streaming = StreamingReplayIntegrityChecker(1024 * 1024).check(file).getOrThrow()
            val full = FullReplayIntegrityChecker(1024 * 1024).check(file).getOrThrow()
            assertEquals(full.frameCount, streaming.frameCount)
            assertEquals(full.eventCount, streaming.eventCount)
            assertEquals(full.resourceCount, streaming.resourceCount)
            assertEquals(full.fileSha256, streaming.fileSha256)
            assertEquals(full.fileBytes, streaming.fileBytes)
            assertEquals(full.fullSnapshotCount, streaming.fullSnapshotCount)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun productionFacadeUsesStreamingPath() {
        val dir = kotlin.io.path.createTempDirectory(prefix = "facade").toFile()
        try {
            val output = ReplayOutput(dir, "sample.replay")
            AtomicReplayFileWriter(1024 * 1024).write(validDocument(), output).getOrThrow()
            val check = ReplayFileIntegrityChecker(1024 * 1024).check(output.finalFile)
            assertTrue(check.isSuccess)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun rejectsEmptyFile() {
        assertFailsWith("empty") { writeRaw("") }
    }

    @Test
    fun rejectsMissingHeader() {
        assertFailsWith("header") {
            writeRaw(
                """
                {"format":"android-session-replay","version":1,"frames":[],"events":[],"resources":[]}
                """.trimIndent(),
            )
        }
    }

    @Test
    fun rejectsMissingTopLevelField() {
        assertFailsWith("frames") {
            writeRaw(
                """
                {"format":"android-session-replay","version":1,
                "header":{"createdAtMs":1,"screenWidthPx":1,"screenHeightPx":1,"density":1.0,"orientation":"p","recorderVersion":"1"}}
                """.trimIndent(),
            )
        }
    }

    @Test
    fun rejectsDuplicateTopLevelField() {
        assertFailsWith("duplicate") {
            writeRaw(
                """
                {"format":"android-session-replay","format":"android-session-replay","version":1,
                "header":{"createdAtMs":1,"screenWidthPx":1,"screenHeightPx":1,"density":1.0,"orientation":"p","recorderVersion":"1"},
                "frames":[{"type":"full","timestampMs":0,"nodes":[{"id":1,"type":"c","left":0,"top":0,"right":1,"bottom":1,"visibility":"visible","alpha":1.0}]}],
                "events":[],"resources":[]}
                """.trimIndent(),
            )
        }
    }

    @Test
    fun rejectsFramesNotArray() {
        assertFailsWith("JSON") {
            writeRaw(
                """
                {"format":"android-session-replay","version":1,
                "header":{"createdAtMs":1,"screenWidthPx":1,"screenHeightPx":1,"density":1.0,"orientation":"p","recorderVersion":"1"},
                "frames":{},"events":[],"resources":[]}
                """.trimIndent(),
            )
        }
    }

    @Test
    fun rejectsTruncatedArray() {
        assertFailsWith("JSON") {
            writeRaw(
                """
                {"format":"android-session-replay","version":1,
                "header":{"createdAtMs":1,"screenWidthPx":1,"screenHeightPx":1,"density":1.0,"orientation":"p","recorderVersion":"1"},
                "frames":[{"type":"full","timestampMs":0,"nodes":[
                """.trimIndent(),
            )
        }
    }

    @Test
    fun rejectsTruncatedString() {
        assertFailsWith("JSON") {
            writeRaw("""{"format":"android-session-replay""")
        }
    }

    @Test
    fun rejectsTruncatedUtf8() {
        val dir = kotlin.io.path.createTempDirectory(prefix = "utf8-trunc").toFile()
        try {
            val file = File(dir, "bad.replay")
            // Incomplete 3-byte UTF-8 sequence inside a string.
            file.writeBytes(
                """{"format":"""".toByteArray(Charsets.UTF_8) +
                    byteArrayOf(0xE4.toByte(), 0xB8.toByte()),
            )
            val result = StreamingReplayIntegrityChecker(1024 * 1024).check(file)
            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull()!!.message!!.contains("UTF-8"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun rejectsTrailingCommaInTopLevelObject() {
        assertFailsWith("Trailing comma") {
            writeRaw(
                """
                {"format":"android-session-replay","version":1,
                "header":{"createdAtMs":1,"screenWidthPx":1,"screenHeightPx":1,"density":1.0,"orientation":"p","recorderVersion":"1"},
                "frames":[{"type":"full","timestampMs":0,"nodes":[{"id":1,"type":"c","left":0,"top":0,"right":1,"bottom":1,"visibility":"visible","alpha":1.0}]}],
                "events":[],"resources":[],}
                """.trimIndent(),
            )
        }
    }

    @Test
    fun rejectsTrailingCommaInFramesArray() {
        assertFailsWith("Trailing comma") {
            writeRaw(
                """
                {"format":"android-session-replay","version":1,
                "header":{"createdAtMs":1,"screenWidthPx":1,"screenHeightPx":1,"density":1.0,"orientation":"p","recorderVersion":"1"},
                "frames":[{"type":"full","timestampMs":0,"nodes":[{"id":1,"type":"c","left":0,"top":0,"right":1,"bottom":1,"visibility":"visible","alpha":1.0}]},],
                "events":[],"resources":[]}
                """.trimIndent(),
            )
        }
    }

    @Test
    fun rejectsTrailingCommaInUnknownSkippedObject() {
        assertFailsWith("Trailing comma") {
            writeRaw(
                """
                {"format":"android-session-replay","version":1,
                "header":{"createdAtMs":1,"screenWidthPx":1,"screenHeightPx":1,"density":1.0,"orientation":"p","recorderVersion":"1"},
                "extra":{"x":1,},
                "frames":[{"type":"full","timestampMs":0,"nodes":[{"id":1,"type":"c","left":0,"top":0,"right":1,"bottom":1,"visibility":"visible","alpha":1.0}]}],
                "events":[],"resources":[]}
                """.trimIndent(),
            )
        }
    }

    @Test
    fun rejectsTrailingCommaInHeader() {
        assertFailsWith("Trailing comma") {
            writeRaw(
                """
                {"format":"android-session-replay","version":1,
                "header":{"createdAtMs":1,"screenWidthPx":1,"screenHeightPx":1,"density":1.0,"orientation":"p","recorderVersion":"1",},
                "frames":[{"type":"full","timestampMs":0,"nodes":[{"id":1,"type":"c","left":0,"top":0,"right":1,"bottom":1,"visibility":"visible","alpha":1.0}]}],
                "events":[],"resources":[]}
                """.trimIndent(),
            )
        }
    }

    @Test
    fun rejectsTrailingTokens() {
        assertFailsWith("trailing") {
            val json = ReplayJson.format.encodeToString(ReplayDocument.serializer(), validDocument())
            writeRaw("$json 0")
        }
    }

    @Test
    fun rejectsIllegalJson() {
        assertFailsWith("JSON") { writeRaw("{]") }
    }

    @Test
    fun rejectsExceedingMaxFileBytes() {
        val dir = kotlin.io.path.createTempDirectory(prefix = "oversize").toFile()
        try {
            val file = File(dir, "big.replay")
            file.writeBytes(ByteArray(64) { '{'.code.toByte() })
            val result = StreamingReplayIntegrityChecker(maxFileBytes = 16).check(file)
            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull()!!.message!!.contains("maxFileBytes"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun rejectsMissingFullSnapshot() {
        assertFailsWith("Full/Scene Snapshot") {
            validDocument().copy(frames = emptyList())
        }
    }

    @Test
    fun rejectsDecreasingFrameTimestamp() {
        assertFailsWith("non-decreasing") {
            validDocument().copy(
                frames = listOf(fullFrame(10, 1), fullFrame(5, 2)),
            )
        }
    }

    @Test
    fun rejectsDuplicateRecordingStopped() {
        assertFailsWith("recordingStopped") {
            validDocument().copy(
                events = listOf(
                    ReplayEvent(type = "recordingStopped", timestampMs = 0),
                    ReplayEvent(type = "recordingStopped", timestampMs = 1),
                ),
            )
        }
    }

    @Test
    fun rejectsEventAfterRecordingStopped() {
        assertFailsWith("last event") {
            validDocument().copy(
                events = listOf(
                    ReplayEvent(type = "recordingStopped", timestampMs = 0),
                    ReplayEvent(type = "click", timestampMs = 1),
                ),
            )
        }
    }

    @OptIn(ExperimentalEncodingApi::class)
    @Test
    fun rejectsDuplicateResourceId() {
        val bytes = byteArrayOf(1)
        val resource = ReplayResource(
            id = "img",
            type = "image",
            mimeType = "image/png",
            width = 1,
            height = 1,
            byteSize = 1,
            data = Base64.encode(bytes),
        )
        assertFailsWith("duplicate resource") {
            validDocument().copy(resources = listOf(resource, resource.copy()))
        }
    }

    @Test
    fun rejectsWhenResourceCountExceedsLimit() {
        val dir = kotlin.io.path.createTempDirectory(prefix = "res-limit").toFile()
        try {
            val file = File(dir, "many.replay")
            file.writeText(buildReplayWithResourceCount(3), Charsets.UTF_8)
            val result = StreamingReplayIntegrityChecker(
                maxFileBytes = 1024 * 1024,
                maxResources = 2,
            ).check(file)
            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull()!!.message!!.contains("maxResources"))
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun check(document: ReplayDocument): Result<IntegrityReport> {
        val dir = kotlin.io.path.createTempDirectory(prefix = "stream-check").toFile()
        return try {
            val file = writeJson(dir, document)
            StreamingReplayIntegrityChecker(16L * 1024 * 1024).check(file)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun checkOk(document: ReplayDocument): IntegrityReport = check(document).getOrThrow()

    private fun assertFailsWith(messagePart: String, build: () -> Any) {
        val value = build()
        val result = when (value) {
            is ReplayDocument -> check(value)
            is String -> {
                val dir = kotlin.io.path.createTempDirectory(prefix = "stream-fail").toFile()
                try {
                    val file = File(dir, "bad.replay")
                    file.writeText(value, Charsets.UTF_8)
                    StreamingReplayIntegrityChecker(16L * 1024 * 1024).check(file)
                } finally {
                    dir.deleteRecursively()
                }
            }
            else -> error("unsupported")
        }
        assertTrue("expected failure containing '$messagePart', got ${result.exceptionOrNull()?.message}", result.isFailure)
        assertTrue(
            "expected message containing '$messagePart', got ${result.exceptionOrNull()?.message}",
            result.exceptionOrNull()!!.message!!.contains(messagePart, ignoreCase = true),
        )
    }

    private fun writeRaw(json: String): String = json

    private fun writeJson(dir: File, document: ReplayDocument): File {
        val file = File(dir, "sample.replay")
        file.writeText(ReplayJson.format.encodeToString(ReplayDocument.serializer(), document))
        return file
    }

    private fun fullFrame(timestampMs: Long, id: Long) = FullSnapshotFrame(
        timestampMs = timestampMs,
        nodes = listOf(
            ReplayNode(
                id = id,
                parentId = null,
                type = "container",
                left = 0.0,
                top = 0.0,
                right = 100.0,
                bottom = 200.0,
                visibility = "visible",
                alpha = 1.0,
            ),
        ),
    )

    private fun buildReplayWithResourceCount(count: Int): String {
        val resources = (0 until count).joinToString(",") { index ->
            """{"id":"r$index","type":"image","mimeType":"image/png","width":1,"height":1,"byteSize":0}"""
        }
        return """
            {"format":"android-session-replay","version":1,
            "header":{"createdAtMs":1,"screenWidthPx":1,"screenHeightPx":1,"density":1.0,"orientation":"p","recorderVersion":"1"},
            "frames":[{"type":"full","timestampMs":0,"nodes":[{"id":1,"type":"c","left":0,"top":0,"right":1,"bottom":1,"visibility":"visible","alpha":1.0}]}],
            "events":[],"resources":[$resources]}
        """.trimIndent()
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
        frames = listOf(fullFrame(0, 1)),
        events = listOf(ReplayEvent(type = "recordingStarted", timestampMs = 0)),
    )
}
