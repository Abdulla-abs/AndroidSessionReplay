package `fun`.abbas.session_replay_player.replay.timeline

import `fun`.abbas.session_replay_player.replay.model.ReplayWindowSnapshot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReplaySceneReducerTest {
    @Test
    fun appliesLifecycleAndStableZOrder() {
        val reducer = ReplaySceneReducer()
        reducer.applyFull(listOf(ReplayWindowSnapshot("activity", zIndex = 0)))
        reducer.attach(ReplayWindowSnapshot("dialog", windowType = "dialog", zIndex = 2))
        assertEquals(listOf("activity", "dialog"), reducer.snapshot().map { it.id })
        assertTrue(reducer.update("dialog", visible = false))
        assertFalse(reducer.update("missing", visible = true))
        reducer.detach("dialog")
        assertEquals(listOf("activity"), reducer.snapshot().map { it.id })
    }
}
