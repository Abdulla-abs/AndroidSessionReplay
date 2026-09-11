package `fun`.abbas.session_replay_player.replay.decoder

import `fun`.abbas.session_replay_player.replay.model.FullSnapshotFrame
import `fun`.abbas.session_replay_player.replay.model.NodeChanges
import `fun`.abbas.session_replay_player.replay.model.ReplayDocument
import `fun`.abbas.session_replay_player.replay.model.ReplayHeader
import `fun`.abbas.session_replay_player.replay.model.ReplayNode
import `fun`.abbas.session_replay_player.replay.model.ReplayWindowSnapshot
import `fun`.abbas.session_replay_player.replay.model.SceneSnapshotFrame
import `fun`.abbas.session_replay_player.replay.model.UpdateNode
import `fun`.abbas.session_replay_player.replay.model.WindowDiffFrame
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReplayValidatorWindowDiffTest {

    @Test
    fun acceptsValidSceneThenWindowDiffOnV2() {
        val error = ReplayValidator.validate(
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
        )
        assertNull(error)
    }

    @Test
    fun rejectsSceneOnV1() {
        val error = ReplayValidator.validate(
            document(
                version = 1,
                frames = listOf(SceneSnapshotFrame(0, listOf(window("dialog")))),
            ),
        )
        val invalid = assertIs<ReplayDecodeError.InvalidFrame>(error)
        assertTrue(invalid.reason.contains("scene"))
    }

    @Test
    fun rejectsWindowDiffOnV1() {
        val error = ReplayValidator.validate(
            document(
                version = 1,
                frames = listOf(
                    FullSnapshotFrame(0, nodes = listOf(node(1)), windowId = "dialog"),
                    WindowDiffFrame(10, "dialog", emptyList()),
                ),
            ),
        )
        val invalid = assertIs<ReplayDecodeError.InvalidFrame>(error)
        assertTrue(invalid.reason.contains("windowDiff"))
    }

    @Test
    fun rejectsBlankWindowId() {
        val error = ReplayValidator.validate(
            document(
                version = 2,
                frames = listOf(
                    SceneSnapshotFrame(0, listOf(window("dialog"))),
                    WindowDiffFrame(10, "  ", emptyList()),
                ),
            ),
        )
        val invalid = assertIs<ReplayDecodeError.InvalidFrame>(error)
        assertTrue(invalid.reason.contains("windowId"))
    }

    @Test
    fun rejectsUnknownTargetWindow() {
        val error = ReplayValidator.validate(
            document(
                version = 2,
                frames = listOf(
                    SceneSnapshotFrame(0, listOf(window("activity"))),
                    WindowDiffFrame(10, "dialog", emptyList()),
                ),
            ),
        )
        val invalid = assertIs<ReplayDecodeError.InvalidFrame>(error)
        assertTrue(invalid.reason.contains("does not exist"))
    }

    @Test
    fun rejectsWindowDiffBeforeRecoveryPoint() {
        val error = ReplayValidator.validate(
            document(
                version = 2,
                frames = listOf(
                    WindowDiffFrame(0, "dialog", emptyList()),
                    SceneSnapshotFrame(10, listOf(window("dialog"))),
                ),
            ),
        )
        val invalid = assertIs<ReplayDecodeError.InvalidFrame>(error)
        assertTrue(invalid.reason.contains("recovery point"))
    }

    @Test
    fun acceptsVersion2() {
        assertNull(
            ReplayValidator.validate(
                document(
                    version = 2,
                    frames = listOf(FullSnapshotFrame(0, nodes = listOf(node(1)))),
                ),
            ),
        )
    }

    private fun document(
        version: Int,
        frames: List<`fun`.abbas.session_replay_player.replay.model.ReplayFrame>,
    ) = ReplayDocument(
        format = "android-session-replay",
        version = version,
        header = ReplayHeader(0, 1080, 1920, 2.0, "portrait", "test"),
        frames = frames,
    )

    private fun window(id: String) = ReplayWindowSnapshot(
        id = id,
        name = id,
        windowType = "dialog",
        zIndex = 1,
        nodes = listOf(node(1)),
    )

    private fun node(id: Long) = ReplayNode(
        id = id,
        type = "text",
        left = 0.0,
        top = 0.0,
        right = 10.0,
        bottom = 10.0,
        visibility = "visible",
        alpha = 1.0,
        text = "t",
    )
}
