package `fun`.abbas.session_replay_player.player.renderer

import `fun`.abbas.session_replay_player.replay.model.ReplayNode
import androidx.compose.ui.geometry.Offset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ReplayCoordinateMapperTest {

    @Test
    fun letterboxesPortraitIntoLandscapeViewport() {
        val mapper = ReplayCoordinateMapper(
            sourceWidth = 100f,
            sourceHeight = 200f,
            viewportWidth = 400f,
            viewportHeight = 200f,
        )
        // Fit height: scale = 1, content 100x200, offsetX = 150
        assertEquals(1f, mapper.scale)
        assertEquals(150f, mapper.offsetX)
        assertEquals(0f, mapper.offsetY)
        assertEquals(Offset(150f, 0f), mapper.mapPoint(0.0, 0.0))
        assertEquals(Offset(250f, 200f), mapper.mapPoint(100.0, 200.0))
    }

    @Test
    fun letterboxesLandscapeIntoPortraitViewport() {
        val mapper = ReplayCoordinateMapper(
            sourceWidth = 200f,
            sourceHeight = 100f,
            viewportWidth = 100f,
            viewportHeight = 400f,
        )
        // Fit width: scale = 0.5, content 100x50, offsetY = 175
        assertEquals(0.5f, mapper.scale)
        assertEquals(0f, mapper.offsetX)
        assertEquals(175f, mapper.offsetY)
    }

    @Test
    fun mapsNodeRectWithScaleAndOffset() {
        val mapper = ReplayCoordinateMapper(
            sourceWidth = 100f,
            sourceHeight = 100f,
            viewportWidth = 200f,
            viewportHeight = 200f,
        )
        val node = ReplayNode(
            id = 1,
            type = "text",
            left = 10.0,
            top = 20.0,
            right = 30.0,
            bottom = 40.0,
            visibility = "visible",
            alpha = 1.0,
        )
        val rect = mapper.mapRect(node)
        assertEquals(20f, rect.left)
        assertEquals(40f, rect.top)
        assertEquals(60f, rect.right)
        assertEquals(80f, rect.bottom)
    }

    @Test
    fun sourcePositionRoundTrips() {
        val mapper = ReplayCoordinateMapper(
            sourceWidth = 1080f,
            sourceHeight = 2400f,
            viewportWidth = 540f,
            viewportHeight = 1200f,
        )
        val mapped = mapper.mapPoint(108.0, 240.0)
        val source = mapper.sourcePosition(mapped)
        assertEquals(108.0, source.x, absoluteTolerance = 0.01)
        assertEquals(240.0, source.y, absoluteTolerance = 0.01)
    }

    @Test
    fun zeroViewportYieldsZeroScale() {
        val mapper = ReplayCoordinateMapper(
            sourceWidth = 1080f,
            sourceHeight = 2400f,
            viewportWidth = 0f,
            viewportHeight = 100f,
        )
        assertEquals(0f, mapper.scale)
        assertTrue(mapper.contentWidth == 0f)
    }
}
