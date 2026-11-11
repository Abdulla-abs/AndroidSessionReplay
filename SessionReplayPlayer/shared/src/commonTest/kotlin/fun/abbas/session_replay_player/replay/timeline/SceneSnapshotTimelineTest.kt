package `fun`.abbas.session_replay_player.replay.timeline

import `fun`.abbas.session_replay_player.replay.model.ReplayDocument
import `fun`.abbas.session_replay_player.replay.model.ReplayHeader
import `fun`.abbas.session_replay_player.replay.model.ReplayNode
import `fun`.abbas.session_replay_player.replay.model.ReplayResource
import `fun`.abbas.session_replay_player.replay.model.ReplayWindowSnapshot
import `fun`.abbas.session_replay_player.replay.model.SceneSnapshotFrame
import `fun`.abbas.session_replay_player.replay.model.WindowDiffFrame
import `fun`.abbas.session_replay_player.replay.model.UpdateNode
import `fun`.abbas.session_replay_player.replay.model.NodeChanges
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SceneSnapshotTimelineTest {
    @Test
    fun resolveAtUsesNearestSceneAndAppliesWindowDiffOnlyToTargetWindow() {
        val activity = window("activity", 0, nodeText = "a")
        val dialog = window("dialog", 1, nodeText = "d")
        val document = ReplayDocument(
            format = "android-session-replay",
            version = 2,
            header = header(),
            frames = listOf(
                SceneSnapshotFrame(0, listOf(activity, dialog)),
                WindowDiffFrame(
                    timestampMs = 50,
                    windowId = "dialog",
                    operations = listOf(
                        UpdateNode(1L, NodeChanges(text = "updated")),
                    ),
                ),
                SceneSnapshotFrame(100, listOf(activity.copy(nodes = listOf(node(1, "a2"))), dialog)),
            ),
        )
        val timeline = FullSnapshotTimeline.create(document).getOrThrow()

        val before = timeline.resolveAt(25).getOrThrow().state
        assertEquals(listOf("activity", "dialog"), before.windows.map { it.id })
        assertEquals("d", before.windows.first { it.id == "dialog" }.nodes.single().text)

        val mid = timeline.resolveAt(50).getOrThrow().state
        assertEquals("updated", mid.windows.first { it.id == "dialog" }.nodes.single().text)
        assertEquals("a", mid.windows.first { it.id == "activity" }.nodes.single().text)

        val afterAttach = timeline.resolveAt(100).getOrThrow().state
        assertEquals("a2", afterAttach.windows.first { it.id == "activity" }.nodes.single().text)
    }

    @Test
    fun zOrderIsStableByZIndex() {
        val document = ReplayDocument(
            format = "android-session-replay",
            version = 2,
            header = header(),
            frames = listOf(
                SceneSnapshotFrame(
                    0,
                    listOf(
                        window("popup", 2),
                        window("activity", 0),
                        window("dialog", 1),
                    ),
                ),
            ),
        )
        val windows = FullSnapshotTimeline.create(document).getOrThrow()
            .resolveAt(0).getOrThrow().state.windows
        assertEquals(listOf("activity", "dialog", "popup"), windows.map { it.id })
    }

    @Test
    fun seekBeforeAttachShowsEmptyScene() {
        val document = ReplayDocument(
            format = "android-session-replay",
            version = 2,
            header = header(),
            frames = listOf(
                SceneSnapshotFrame(40, listOf(window("activity", 0))),
            ),
        )
        val before = FullSnapshotTimeline.create(document).getOrThrow().resolveAt(10).getOrThrow().state
        assertTrue(before.windows.isEmpty())
    }

    @Test
    fun seekRestoresImageContentAndClearsItAtTheRecordedTime() {
        val activity = window("activity", 0)
        val image = activity.nodes.single().copy(type = "image", text = null)
        val timeline = FullSnapshotTimeline.create(
            ReplayDocument(
                format = "android-session-replay",
                version = 2,
                header = header(),
                frames = listOf(
                    SceneSnapshotFrame(0, listOf(activity.copy(nodes = listOf(image.copy(resourceId = "a"))))),
                    WindowDiffFrame(50, activity.id, listOf(UpdateNode(image.id, NodeChanges(resourceId = "b")))),
                    SceneSnapshotFrame(100, listOf(activity.copy(nodes = listOf(image.copy(resourceId = "b"))))),
                    WindowDiffFrame(150, activity.id, listOf(UpdateNode(image.id, NodeChanges(clearResourceId = true)))),
                    SceneSnapshotFrame(200, listOf(activity.copy(nodes = listOf(image)))),
                ),
                resources = listOf(
                    ReplayResource(
                        "a", "image", "image/png", 1, 1, 69,
                        data = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGP4z8AAAAMBAQDJ/pLvAAAAAElFTkSuQmCC",
                    ),
                    ReplayResource(
                        "b", "image", "image/png", 1, 1, 69,
                        data = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGNgYPgPAAEDAQAIicLsAAAAAElFTkSuQmCC",
                    ),
                ),
            ),
        ).getOrThrow()

        val positions = listOf(150L, 49L, 100L, 50L, 200L, 149L, 0L)
        assertEquals(
            listOf(null, "a", "b", "b", null, "b", "a"),
            positions.map { position ->
                timeline.resolveAt(position).getOrThrow().state.windows.single().nodes.single().resourceId
            },
        )
    }

    private fun header() = ReplayHeader(
        createdAtMs = 0,
        screenWidthPx = 1080,
        screenHeightPx = 1920,
        density = 2.0,
        orientation = "portrait",
        recorderVersion = "test",
    )

    private fun window(id: String, zIndex: Int, nodeText: String = id) =
        ReplayWindowSnapshot(
            id = id,
            name = id,
            windowType = id,
            zIndex = zIndex,
            nodes = listOf(node(1, nodeText)),
        )

    private fun node(id: Long, text: String) = ReplayNode(
        id = id,
        type = "TextView",
        left = 0.0,
        top = 0.0,
        right = 10.0,
        bottom = 10.0,
        visibility = "visible",
        alpha = 1.0,
        text = text,
    )
}
