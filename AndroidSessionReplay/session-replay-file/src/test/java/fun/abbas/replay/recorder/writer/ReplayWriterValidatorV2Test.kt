package `fun`.abbas.replay.recorder.writer

import `fun`.abbas.replay.recorder.writer.model.FullSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.NodeChanges
import `fun`.abbas.replay.recorder.writer.model.ReplayDocument
import `fun`.abbas.replay.recorder.writer.model.ReplayHeader
import `fun`.abbas.replay.recorder.writer.model.ReplayNode
import `fun`.abbas.replay.recorder.writer.model.ReplayWindowSnapshot
import `fun`.abbas.replay.recorder.writer.model.SceneSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.UpdateNode
import `fun`.abbas.replay.recorder.writer.model.WindowDiffFrame
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplayWriterValidatorV2Test {

    @Test
    fun acceptsSceneAndWindowDiffOnV2() {
        assertNull(
            ReplayWriterValidator.validate(
                document(
                    version = 2,
                    frames = listOf(
                        SceneSnapshotFrame(0, listOf(window("dialog"))),
                        WindowDiffFrame(
                            10,
                            "dialog",
                            listOf(UpdateNode(1, NodeChanges(text = "x"))),
                        ),
                    ),
                ),
            ),
        )
    }

    @Test
    fun rejectsSceneOnV1() {
        val error = ReplayWriterValidator.validate(
            document(
                version = 1,
                frames = listOf(SceneSnapshotFrame(0, listOf(window("dialog")))),
            ),
        )
        assertNotNull(error)
        assertTrue(error!!.contains("scene"))
    }

    @Test
    fun rejectsUnknownWindowDiffTarget() {
        val error = ReplayWriterValidator.validate(
            document(
                version = 2,
                frames = listOf(
                    SceneSnapshotFrame(0, listOf(window("activity"))),
                    WindowDiffFrame(10, "dialog", emptyList()),
                ),
            ),
        )
        assertNotNull(error)
        assertTrue(error!!.contains("does not exist"))
    }

    @Test
    fun rejectsWindowDiffBeforeRecoveryPoint() {
        val error = ReplayWriterValidator.validate(
            document(
                version = 2,
                frames = listOf(
                    WindowDiffFrame(0, "dialog", emptyList()),
                    SceneSnapshotFrame(10, listOf(window("dialog"))),
                ),
            ),
        )
        assertNotNull(error)
        assertTrue(error!!.contains("recovery point"))
    }

    @Test
    fun streamingIntegrityAcceptsWindowDiffOnV2() {
        val json = """
            {"format":"android-session-replay","version":2,
            "header":{"createdAtMs":1,"screenWidthPx":100,"screenHeightPx":200,"density":2.0,"orientation":"portrait","recorderVersion":"test"},
            "frames":[
              {"type":"scene","timestampMs":0,"windows":[{"id":"dialog","nodes":[{"id":1,"type":"t","left":0,"top":0,"right":1,"bottom":1,"visibility":"visible","alpha":1.0}]}]},
              {"type":"windowDiff","timestampMs":10,"windowId":"dialog","operations":[]}
            ],
            "events":[],"resources":[]}
        """.trimIndent()
        val file = kotlin.io.path.createTempFile(suffix = ".replay").toFile()
        file.writeText(json)
        val result = StreamingReplayIntegrityChecker(16L * 1024L * 1024L).check(file)
        assertTrue(result.isSuccess)
        file.delete()
    }

    @Test
    fun streamingIntegrityRejectsWindowDiffBeforeRecoveryPoint() {
        val json = """
            {"format":"android-session-replay","version":2,
            "header":{"createdAtMs":1,"screenWidthPx":100,"screenHeightPx":200,"density":2.0,"orientation":"portrait","recorderVersion":"test"},
            "frames":[
              {"type":"windowDiff","timestampMs":0,"windowId":"dialog","operations":[]},
              {"type":"scene","timestampMs":10,"windows":[{"id":"dialog","nodes":[{"id":1,"type":"t","left":0,"top":0,"right":1,"bottom":1,"visibility":"visible","alpha":1.0}]}]}
            ],
            "events":[],"resources":[]}
        """.trimIndent()
        val file = kotlin.io.path.createTempFile(suffix = ".replay").toFile()
        file.writeText(json)
        val result = StreamingReplayIntegrityChecker(16L * 1024L * 1024L).check(file)
        assertTrue(result.isFailure)
        file.delete()
    }

    private fun document(
        version: Int,
        frames: List<`fun`.abbas.replay.recorder.writer.model.ReplayFrame>,
    ) = ReplayDocument(
        format = "android-session-replay",
        version = version,
        header = ReplayHeader(0, 1080, 1920, 2.0, "portrait", "test"),
        frames = frames,
    )

    private fun window(id: String) = ReplayWindowSnapshot(
        id = id,
        nodes = listOf(
            ReplayNode(
                id = 1,
                type = "text",
                left = 0.0,
                top = 0.0,
                right = 10.0,
                bottom = 10.0,
                visibility = "visible",
                alpha = 1.0,
            ),
        ),
    )
}
