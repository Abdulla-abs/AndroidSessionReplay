package `fun`.abbas.session_replay_player.player

import `fun`.abbas.session_replay_player.replay.model.ReplayEvent
import `fun`.abbas.session_replay_player.replay.model.ReplayNode
import `fun`.abbas.session_replay_player.replay.model.ReplayState
import `fun`.abbas.session_replay_player.replay.model.ReplayWindowSnapshot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

class EventWindowTest {

    @Test
    fun filtersEventsWithinLookbackWindow() {
        val events = listOf(
            ReplayEvent("click", 100),
            ReplayEvent("click", 500),
            ReplayEvent("click", 900),
            ReplayEvent("click", 1200),
        )
        val visible = EventWindow.filterVisible(events, positionMs = 1000, lookbackMs = 800)
        assertEquals(listOf(500L, 900L), visible.map { it.timestampMs })
    }

    @Test
    fun isNearPositionMatchesLookbackWindow() {
        assertTrue(EventWindow.isNearPosition(500, positionMs = 1000, lookbackMs = 800))
        assertTrue(EventWindow.isNearPosition(1000, positionMs = 1000, lookbackMs = 800))
        assertFalse(EventWindow.isNearPosition(100, positionMs = 1000, lookbackMs = 800))
        assertFalse(EventWindow.isNearPosition(1200, positionMs = 1000, lookbackMs = 800))
    }

    @Test
    fun parsesClickPayloadCoordinates() {
        val event = ReplayEvent(
            type = "click",
            timestampMs = 10,
            payload = buildJsonObject {
                put("x", JsonPrimitive(12.5))
                put("y", JsonPrimitive(40.0))
            },
        )
        val point = event.sourcePointOrNull()
        assertEquals(12.5, point?.x)
        assertEquals(40.0, point?.y)
    }

    @Test
    fun hitTestSelectsDeepestChild() {
        val state = ReplayState(
            timestampMs = 0,
            screenId = "home",
            nodes = mapOf(
                1L to ReplayNode(
                    id = 1,
                    type = "container",
                    left = 0.0,
                    top = 0.0,
                    right = 100.0,
                    bottom = 100.0,
                    visibility = "visible",
                    alpha = 1.0,
                    children = listOf(2),
                ),
                2L to ReplayNode(
                    id = 2,
                    parentId = 1,
                    type = "button",
                    left = 10.0,
                    top = 10.0,
                    right = 50.0,
                    bottom = 40.0,
                    visibility = "visible",
                    alpha = 1.0,
                ),
            ),
            rootIds = listOf(1),
            visibleEvents = emptyList(),
        )
        assertEquals(2L, state.hitTest(20.0, 20.0)?.node?.id)
        assertEquals(1L, state.hitTest(80.0, 80.0)?.node?.id)
        assertNull(state.hitTest(200.0, 200.0))
    }

    @Test
    fun hitTestIgnoresChildrenWhenAncestorInvisibleOrTransparent() {
        val invisibleParent = ReplayState(
            timestampMs = 0,
            screenId = null,
            nodes = mapOf(
                1L to ReplayNode(
                    id = 1,
                    type = "container",
                    left = 0.0,
                    top = 0.0,
                    right = 100.0,
                    bottom = 100.0,
                    visibility = "gone",
                    alpha = 1.0,
                    children = listOf(2),
                ),
                2L to ReplayNode(
                    id = 2,
                    parentId = 1,
                    type = "button",
                    left = 10.0,
                    top = 10.0,
                    right = 50.0,
                    bottom = 40.0,
                    visibility = "visible",
                    alpha = 1.0,
                ),
            ),
            rootIds = listOf(1),
            visibleEvents = emptyList(),
        )
        assertNull(invisibleParent.hitTest(20.0, 20.0))

        val transparentParent = invisibleParent.copy(
            nodes = invisibleParent.nodes + (
                1L to invisibleParent.nodes.getValue(1).copy(visibility = "visible", alpha = 0.0)
                ),
        )
        assertNull(transparentParent.hitTest(20.0, 20.0))
    }

    @Test
    fun hitTestClipsToAncestorBoundsAndPrefersLaterSibling() {
        val state = ReplayState(
            timestampMs = 0,
            screenId = null,
            nodes = mapOf(
                1L to ReplayNode(
                    id = 1,
                    type = "container",
                    left = 0.0,
                    top = 0.0,
                    right = 50.0,
                    bottom = 50.0,
                    visibility = "visible",
                    alpha = 1.0,
                    children = listOf(2, 3),
                ),
                2L to ReplayNode(
                    id = 2,
                    parentId = 1,
                    type = "button",
                    left = 0.0,
                    top = 0.0,
                    right = 40.0,
                    bottom = 40.0,
                    visibility = "visible",
                    alpha = 1.0,
                    text = "back",
                ),
                3L to ReplayNode(
                    id = 3,
                    parentId = 1,
                    type = "button",
                    left = 20.0,
                    top = 20.0,
                    right = 80.0,
                    bottom = 80.0,
                    visibility = "visible",
                    alpha = 1.0,
                    text = "front",
                ),
            ),
            rootIds = listOf(1),
            visibleEvents = emptyList(),
        )
        // Overlap prefers later sibling (3), but clipped to parent so only up to 50.
        assertEquals(3L, state.hitTest(30.0, 30.0)?.node?.id)
        // Outside parent clip — child 3's own bounds extend here but must not hit.
        assertNull(state.hitTest(60.0, 60.0))
    }

    @Test
    fun reportsUnreachableNodes() {
        val state = ReplayState(
            timestampMs = 0,
            screenId = null,
            nodes = mapOf(
                1L to ReplayNode(
                    id = 1,
                    type = "container",
                    left = 0.0,
                    top = 0.0,
                    right = 10.0,
                    bottom = 10.0,
                    visibility = "visible",
                    alpha = 1.0,
                ),
                99L to ReplayNode(
                    id = 99,
                    parentId = 1,
                    type = "text",
                    left = 0.0,
                    top = 0.0,
                    right = 5.0,
                    bottom = 5.0,
                    visibility = "visible",
                    alpha = 1.0,
                    text = "orphan",
                ),
            ),
            rootIds = listOf(1),
            visibleEvents = emptyList(),
        )
        assertEquals(listOf(99L), state.unreachableNodeIds())
    }

    @Test
    fun hitTestPrefersHigherZIndexWindowAndScopesNodeRef() {
        val activityNode = ReplayNode(
            id = 1,
            type = "button",
            left = 0.0,
            top = 0.0,
            right = 100.0,
            bottom = 100.0,
            visibility = "visible",
            alpha = 1.0,
            text = "activity",
        )
        val dialogNode = ReplayNode(
            id = 1,
            type = "button",
            left = 20.0,
            top = 20.0,
            right = 80.0,
            bottom = 80.0,
            visibility = "visible",
            alpha = 1.0,
            text = "dialog",
        )
        val state = ReplayState(
            timestampMs = 0,
            screenId = null,
            nodes = emptyMap(),
            rootIds = emptyList(),
            visibleEvents = emptyList(),
            windows = listOf(
                ReplayWindowSnapshot(
                    id = "activity",
                    zIndex = 0,
                    nodes = listOf(activityNode),
                ),
                ReplayWindowSnapshot(
                    id = "dialog",
                    windowType = "dialog",
                    zIndex = 1,
                    nodes = listOf(dialogNode),
                ),
            ),
        )
        val hit = state.hitTest(50.0, 50.0)
        assertEquals("dialog", hit?.ref?.windowId)
        assertEquals(1L, hit?.ref?.nodeId)
        assertEquals("dialog", hit?.node?.text)
    }
}
