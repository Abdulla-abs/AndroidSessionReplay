package `fun`.abbas.session_replay_player.player.model

import `fun`.abbas.session_replay_player.replay.model.ReplayEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EventListModelsTest {

    @Test
    fun buildsItemsWithNearAndSelectedFlags() {
        val events = listOf(
            ReplayEvent("click", 100),
            ReplayEvent("scroll", 500),
            ReplayEvent("click", 900),
            ReplayEvent("click", 1200),
        )
        val items = buildEventListItems(
            events = events,
            positionMs = 1000,
            selectedEventIndex = 2,
            lookbackMs = 800,
        )
        assertEquals(4, items.size)
        assertFalse(items[0].isNearPosition)
        assertTrue(items[1].isNearPosition)
        assertTrue(items[2].isNearPosition)
        assertTrue(items[2].isSelected)
        assertFalse(items[3].isNearPosition)
        assertEquals("scroll", items[1].type)
        assertEquals(500L, items[1].timestampMs)
    }

    @Test
    fun emptyEventsProduceEmptyList() {
        assertTrue(
            buildEventListItems(
                events = emptyList(),
                positionMs = 0,
                selectedEventIndex = null,
            ).isEmpty(),
        )
    }
}
