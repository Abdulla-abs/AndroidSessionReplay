package `fun`.abbas.session_replay_player.replay.timeline

import `fun`.abbas.session_replay_player.replay.decoder.JsonReplayDecoder
import `fun`.abbas.session_replay_player.replay.model.FullSnapshotFrame
import `fun`.abbas.session_replay_player.replay.model.ReplayDocument
import `fun`.abbas.session_replay_player.replay.model.ReplayHeader
import `fun`.abbas.session_replay_player.replay.model.ReplayNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InvalidFullSnapshotTimelineTest {

    private val decoder = JsonReplayDecoder()

    @Test
    fun skipsZeroSizedFullBetweenRenderableSnapshots() {
        val document = ReplayDocument(
            format = "android-session-replay",
            version = 1,
            header = ReplayHeader(
                createdAtMs = 1L,
                screenWidthPx = 1920,
                screenHeightPx = 1080,
                density = 1.0,
                orientation = "landscape",
                recorderVersion = "test",
            ),
            frames = listOf(
                full(timestampMs = 0, rootId = 1, width = 1920.0, height = 1080.0, screenId = "a"),
                full(timestampMs = 40_204, rootId = 10, width = 0.0, height = 0.0, screenId = "blank"),
                full(timestampMs = 50_000, rootId = 20, width = 1920.0, height = 1080.0, screenId = "b"),
            ),
        )
        val timeline = FullSnapshotTimeline.create(document).getOrThrow()

        val atBlank = timeline.resolveAt(40_204).getOrThrow()
        // Hold previous visual tree, but adopt the skipped frame's screenId.
        assertEquals("blank", atBlank.state.screenId)
        assertEquals(listOf(1L), atBlank.state.rootIds)
        assertEquals(0L, atBlank.activeFullSnapshotTimestampMs)
        assertNotNull(atBlank.skippedInvalidSnapshotMessage)
        assertTrue(
            atBlank.skippedInvalidSnapshotMessage.contains("00:40.204"),
            atBlank.skippedInvalidSnapshotMessage,
        )

        val afterBlank = timeline.resolveAt(45_000).getOrThrow()
        assertEquals("blank", afterBlank.state.screenId)

        val atNext = timeline.resolveAt(50_000).getOrThrow()
        assertEquals("b", atNext.state.screenId)
        assertNull(atNext.skippedInvalidSnapshotMessage)
    }

    @Test
    fun usesRootBoundsWhenHeaderViewportMismatches() {
        val document = ReplayDocument(
            format = "android-session-replay",
            version = 1,
            header = ReplayHeader(
                createdAtMs = 1L,
                screenWidthPx = 1920,
                screenHeightPx = 1032,
                density = 1.0,
                orientation = "landscape",
                recorderVersion = "test",
            ),
            frames = listOf(
                full(timestampMs = 0, rootId = 1, width = 1920.0, height = 1080.0, screenId = "hall"),
            ),
        )
        val timeline = FullSnapshotTimeline.create(document).getOrThrow()
        val state = timeline.stateAt(0).getOrThrow()
        assertEquals(1920, state.renderViewportWidth)
        assertEquals(1080, state.renderViewportHeight)
    }

    @Test
    fun keepsHeaderViewportWhenRootMatches() {
        val document = decoder.decode(
            """
            {
              "format":"android-session-replay","version":1,
              "header":{"createdAtMs":1,"screenWidthPx":1080,"screenHeightPx":2400,"density":1.0,"orientation":"portrait","recorderVersion":"t"},
              "frames":[{"type":"full","timestampMs":0,"screenId":"home","nodes":[
                {"id":1,"parentId":null,"type":"container","left":0,"top":0,"right":1080,"bottom":2400,"visibility":"visible","alpha":1.0,"children":[]}
              ]}],
              "events":[]
            }
            """.trimIndent(),
        ).getOrThrow()
        val state = FullSnapshotTimeline.create(document).getOrThrow().stateAt(0).getOrThrow()
        assertNull(state.renderViewportWidth)
        assertNull(state.renderViewportHeight)
    }

    @Test
    fun keepsEmptyNodesFullAsRenderableProtocolSemantics() {
        val document = ReplayDocument(
            format = "android-session-replay",
            version = 1,
            header = ReplayHeader(
                createdAtMs = 1L,
                screenWidthPx = 100,
                screenHeightPx = 100,
                density = 1.0,
                orientation = "portrait",
                recorderVersion = "test",
            ),
            frames = listOf(
                full(timestampMs = 0, rootId = 1, width = 100.0, height = 100.0, screenId = "a"),
                FullSnapshotFrame(
                    timestampMs = 50,
                    screenId = "empty",
                    nodes = emptyList(),
                ),
            ),
        )
        val timeline = FullSnapshotTimeline.create(document).getOrThrow()
        val atEmpty = timeline.resolveAt(50).getOrThrow()
        assertEquals("empty", atEmpty.state.screenId)
        assertTrue(atEmpty.state.rootIds.isEmpty())
        assertNull(atEmpty.skippedInvalidSnapshotMessage)
    }

    private fun full(
        timestampMs: Long,
        rootId: Long,
        width: Double,
        height: Double,
        screenId: String,
    ): FullSnapshotFrame = FullSnapshotFrame(
        timestampMs = timestampMs,
        screenId = screenId,
        nodes = listOf(
            ReplayNode(
                id = rootId,
                parentId = null,
                type = "container",
                left = 0.0,
                top = 0.0,
                right = width,
                bottom = height,
                visibility = "visible",
                alpha = 1.0,
                children = emptyList(),
            ),
        ),
    )
}
