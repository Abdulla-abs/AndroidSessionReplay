package `fun`.abbas.session_replay_player.ui

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import `fun`.abbas.session_replay_player.player.model.PlayerAction
import `fun`.abbas.session_replay_player.player.model.PlayerLoadState
import `fun`.abbas.session_replay_player.player.renderer.ReplayCoordinateMapper
import `fun`.abbas.session_replay_player.player.viewmodel.ReplayPlayerViewModel
import `fun`.abbas.session_replay_player.replay.model.ReplayFrameKind
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers

/**
 * Desktop Compose UI automation for the primary analysis loop.
 * Loads fixtures via [PlayerAction.FileSelected] (no Swing file picker).
 */
@OptIn(ExperimentalTestApi::class)
class ReplayPlayerComposeUiTest {

    @Test
    fun openReplayShowsSourceAndReadyControls() = runComposeUiTest {
        val viewModel = newViewModel()
        setPlayerContent(viewModel)

        loadFixture(viewModel, "basic-view")
        waitUntilReady(viewModel)

        onNodeWithTag(PlayerUiTags.SOURCE_NAME).assertTextEquals("basic-view.replay")
        onNodeWithTag(PlayerUiTags.PLAY).assertIsEnabled()
        onNodeWithTag(PlayerUiTags.NEXT_FRAME).assertIsEnabled()
        onNodeWithTag(PlayerUiTags.APP_BACKGROUND).assertIsDisplayed()
        onNodeWithTag(PlayerUiTags.FRAME_STATUS).assertTextContains("Full", substring = true)
        onNodeWithTag(PlayerUiTags.CANVAS).assertIsDisplayed()
        onNodeWithTag(PlayerUiTags.TIMELINE).assertIsDisplayed()
        onNodeWithTag(PlayerUiTags.ANALYSIS_PANEL).assertIsDisplayed()
        onNodeWithTag(PlayerUiTags.TIMELINE_LEGEND).assertIsDisplayed()
    }

    @Test
    fun playPauseTogglesControlLabel() = runComposeUiTest {
        val viewModel = newViewModel()
        setPlayerContent(viewModel)
        loadFixture(viewModel, "basic-view")
        waitUntilReady(viewModel)

        onNodeWithTag(PlayerUiTags.PLAY).performClick()
        waitForIdle()
        assertTrue(viewModel.state.value.isPlaying)
        onNodeWithTag(PlayerUiTags.PAUSE).assertIsDisplayed()

        onNodeWithTag(PlayerUiTags.PAUSE).performClick()
        waitForIdle()
        assertFalse(viewModel.state.value.isPlaying)
        onNodeWithTag(PlayerUiTags.PLAY).assertIsDisplayed()
    }

    @Test
    fun previousAndNextFrameStepAlongTimeline() = runComposeUiTest {
        val viewModel = newViewModel()
        setPlayerContent(viewModel)
        loadFixture(viewModel, "full-then-diff")
        waitUntilReady(viewModel)

        val start = viewModel.state.value.positionMs
        onNodeWithTag(PlayerUiTags.NEXT_FRAME).performClick()
        waitForIdle()
        val afterNext = viewModel.state.value.positionMs
        assertTrue(afterNext > start, "expected next frame to advance position")
        onNodeWithTag(PlayerUiTags.FRAME_STATUS).assertTextContains("Diff", substring = true)

        onNodeWithTag(PlayerUiTags.PREV_FRAME).performClick()
        waitForIdle()
        assertEquals(start, viewModel.state.value.positionMs)
        onNodeWithTag(PlayerUiTags.FRAME_STATUS).assertTextContains("Full", substring = true)
    }

    @Test
    fun timelineSeekMovesPositionLabel() = runComposeUiTest {
        val viewModel = newViewModel()
        setPlayerContent(viewModel)
        loadFixture(viewModel, "basic-view")
        waitUntilReady(viewModel)

        val duration = viewModel.state.value.durationMs
        assertTrue(duration > 0L)

        // Click near the right third of the timeline track area.
        onNodeWithTag(PlayerUiTags.TIMELINE).performTouchInput {
            click(percentOffset(0.75f, 0.25f))
        }
        waitForIdle()

        assertTrue(
            viewModel.state.value.positionMs > duration / 2,
            "seek should move past midpoint; position=${viewModel.state.value.positionMs} duration=$duration",
        )
        onNodeWithTag(PlayerUiTags.TIMELINE_POSITION).assertIsDisplayed()
    }

    @Test
    fun speedMenuChangesPlaybackSpeed() = runComposeUiTest {
        val viewModel = newViewModel()
        setPlayerContent(viewModel)
        loadFixture(viewModel, "basic-view")
        waitUntilReady(viewModel)

        onNodeWithTag(PlayerUiTags.SPEED).performClick()
        waitForIdle()
        onNodeWithTag(PlayerUiTags.speedOption(2f)).performClick()
        waitForIdle()

        assertEquals(2f, viewModel.state.value.speed)
        onNodeWithTag(PlayerUiTags.SPEED).assertTextContains("2x", substring = true)
    }

    @Test
    fun eventListJumpSeeksAndPauses() = runComposeUiTest {
        val viewModel = newViewModel()
        setPlayerContent(viewModel)
        loadFixture(viewModel, "basic-view")
        waitUntilReady(viewModel)

        val events = viewModel.state.value.events
        assertTrue(events.isNotEmpty(), "basic-view should contain events")
        val targetIndex = events.indexOfFirst { it.timestampMs > 0L }.takeIf { it >= 0 } ?: 0
        val targetTs = events[targetIndex].timestampMs

        onNodeWithTag(PlayerUiTags.EVENT_LIST).assertIsDisplayed()

        viewModel.onAction(PlayerAction.JumpToEvent(targetIndex))
        waitForIdle()

        assertEquals(targetTs, viewModel.state.value.positionMs)
        assertFalse(viewModel.state.value.isPlaying)
        assertEquals(targetIndex, viewModel.state.value.selectedEventIndex)
    }

    @Test
    fun canvasClickUpdatesInspector() = runComposeUiTest {
        val viewModel = newViewModel()
        setPlayerContent(viewModel)
        loadFixture(viewModel, "full-then-diff")
        waitUntilReady(viewModel)

        val ready = assertIs<PlayerLoadState.Ready>(viewModel.state.value.loadState)
        val node = viewModel.state.value.currentState?.nodes?.values
            ?.firstOrNull { !it.text.isNullOrBlank() }
        assertNotNull(node, "fixture should expose a text node")

        onNodeWithTag(PlayerUiTags.CANVAS).performTouchInput {
            val mapper = ReplayCoordinateMapper(
                sourceWidth = ready.screenWidthPx.toFloat(),
                sourceHeight = ready.screenHeightPx.toFloat(),
                viewportWidth = width.toFloat(),
                viewportHeight = height.toFloat(),
            )
            val center = mapper.mapPoint(
                (node.left + node.right) / 2.0,
                (node.top + node.bottom) / 2.0,
            )
            click(Offset(center.x, center.y))
        }
        waitForIdle()

        assertEquals(node.id, viewModel.state.value.selectedNode?.nodeId)
        onNodeWithTag(PlayerUiTags.INSPECTOR_ID).assertTextEquals(node.id.toString())
        onNodeWithTag(PlayerUiTags.INSPECTOR_TYPE).assertTextEquals(node.type)
        onNodeWithTag(PlayerUiTags.INSPECTOR_TEXT).assertTextEquals(node.text!!)
        onNodeWithTag(PlayerUiTags.INSPECTOR_FRAME).assertTextEquals("Full")
    }

    @Test
    fun recoveryStatusAndBannerAppearAfterBadDiff() = runComposeUiTest {
        val viewModel = newViewModel()
        setPlayerContent(viewModel)
        loadFixture(viewModel, "diff-recovery")
        waitUntilReady(viewModel)

        viewModel.onAction(PlayerAction.SeekTo(200))
        waitForIdle()
        waitUntil(timeoutMillis = 5_000) {
            viewModel.state.value.frameKind == ReplayFrameKind.Recovery
        }
        waitForIdle()

        onNodeWithTag(PlayerUiTags.FRAME_STATUS).assertTextContains("Recovery", substring = true)
        onNodeWithTag(PlayerUiTags.RECOVERY_BANNER).assertIsDisplayed()
        onNodeWithTag(PlayerUiTags.INSPECTOR_FRAME).assertTextEquals("Recovery")

        onNodeWithTag(PlayerUiTags.RECOVERY_DISMISS).performClick()
        waitForIdle()
        assertEquals(0, onAllNodesWithTag(PlayerUiTags.RECOVERY_BANNER).fetchSemanticsNodes().size)
    }

    @Test
    fun screenshotOnlyStatusShowsOnScreenshotFrame() = runComposeUiTest {
        val viewModel = newViewModel()
        setPlayerContent(viewModel)
        loadFixture(viewModel, "screenshot-only")
        waitUntilReady(viewModel)

        viewModel.onAction(PlayerAction.SeekTo(500))
        waitForIdle()
        waitUntil(timeoutMillis = 5_000) {
            viewModel.state.value.frameKind == ReplayFrameKind.Screenshot
        }
        waitForIdle()

        onNodeWithTag(PlayerUiTags.FRAME_STATUS).assertTextContains("Screenshot", substring = true)
        onNodeWithTag(PlayerUiTags.INSPECTOR_FRAME).assertTextEquals("Screenshot")
    }

    @Test
    fun blockedNodeShowsPlaceholderInspectorWithoutHiddenContent() = runComposeUiTest {
        val viewModel = newViewModel()
        setPlayerContent(viewModel)
        loadFixture(viewModel, "privacy-controls")
        waitUntilReady(viewModel)

        // Real Recorder files may begin a few milliseconds after t=0. Advance to
        // the first frame when the initial t=0 state is intentionally empty.
        if (viewModel.state.value.currentState?.nodes.isNullOrEmpty()) {
            viewModel.onAction(PlayerAction.NextFrame)
            waitUntil(timeoutMillis = 5_000) {
                viewModel.state.value.currentState?.nodes.isNullOrEmpty().not()
            }
        }

        val blocked = viewModel.state.value.currentState?.nodes?.values
            ?.firstOrNull { it.type.equals("blocked", ignoreCase = true) }
        assertNotNull(blocked, "privacy-controls fixture must include a blocked node")
        val blockedNode = blocked
        assertTrue(blockedNode.children.isEmpty())
        assertTrue(blockedNode.text.isNullOrEmpty())

        viewModel.onAction(
            PlayerAction.SelectAtSource(
                x = (blockedNode.left + blockedNode.right) / 2.0,
                y = (blockedNode.top + blockedNode.bottom) / 2.0,
            ),
        )
        waitForIdle()

        assertEquals(blockedNode.id, viewModel.state.value.selectedNode?.nodeId)
        onNodeWithTag(PlayerUiTags.INSPECTOR_ID).assertTextEquals(blockedNode.id.toString())
        onNodeWithTag(PlayerUiTags.INSPECTOR_TYPE).assertTextEquals("Blocked content")
        onNodeWithTag(PlayerUiTags.INSPECTOR_TEXT).assertTextEquals("\u2014")

        val exported = viewModel.state.value.currentState?.nodes?.values
            ?.joinToString { "${it.type}:${it.text}" }
            .orEmpty()
        assertFalse(exported.contains("SECRET_"))
    }

    @Test
    fun composeControlsBlockedAndPublicAliasRenderInInspector() = runComposeUiTest {
        val viewModel = newViewModel()
        setPlayerContent(viewModel)
        loadFixture(viewModel, "compose-controls")
        waitUntilReady(viewModel)

        waitUntil(timeoutMillis = 8_000) {
            val nodes = viewModel.state.value.currentState?.nodes?.values.orEmpty()
            if (nodes.any { it.type.equals("blocked", ignoreCase = true) }) {
                true
            } else {
                viewModel.onAction(PlayerAction.NextFrame)
                waitForIdle()
                false
            }
        }

        val nodes = viewModel.state.value.currentState?.nodes?.values.orEmpty()
        val blocked = nodes.firstOrNull { it.type.equals("blocked", ignoreCase = true) }
        assertNotNull(blocked, "compose-controls fixture must include a blocked node")
        assertTrue(blocked.children.isEmpty())
        assertTrue(blocked.text.isNullOrEmpty())

        viewModel.onAction(
            PlayerAction.SelectAtSource(
                x = (blocked.left + blocked.right) / 2.0,
                y = (blocked.top + blocked.bottom) / 2.0,
            ),
        )
        waitForIdle()
        assertEquals(blocked.id, viewModel.state.value.selectedNode?.nodeId)
        onNodeWithTag(PlayerUiTags.INSPECTOR_TYPE).assertTextEquals("Blocked content")
        onNodeWithTag(PlayerUiTags.INSPECTOR_TEXT).assertTextEquals("\u2014")

        // Seek forward until the unmasked alias is present in the current state.
        waitUntil(timeoutMillis = 8_000) {
            val current = viewModel.state.value.currentState?.nodes?.values.orEmpty()
            if (current.any { it.text == "ComposePublicAlias" }) {
                true
            } else {
                viewModel.onAction(PlayerAction.NextFrame)
                waitForIdle()
                false
            }
        }
        val publicAlias = viewModel.state.value.currentState?.nodes?.values
            ?.firstOrNull { it.text == "ComposePublicAlias" }
        assertNotNull(publicAlias, "compose-controls must keep unmasked ComposePublicAlias")
        viewModel.onAction(
            PlayerAction.SelectAtSource(
                x = (publicAlias.left + publicAlias.right) / 2.0,
                y = (publicAlias.top + publicAlias.bottom) / 2.0,
            ),
        )
        waitForIdle()
        onNodeWithTag(PlayerUiTags.INSPECTOR_TEXT).assertTextEquals("ComposePublicAlias")

        val exported = viewModel.state.value.currentState?.nodes?.values
            ?.joinToString { "${it.type}:${it.text}" }
            .orEmpty()
        assertFalse(exported.contains("SECRET_"))
        assertFalse(exported.contains("ComposeBlockedSecret"))
        assertFalse(exported.contains("ComposeMaskedName"))
    }

    @Test
    fun transparentOverlayDoesNotPaintOverButton() = runComposeUiTest {
        val viewModel = newViewModel()
        setPlayerContent(viewModel)
        loadFixture(viewModel, "transparent-overlay")
        waitUntilReady(viewModel)

        val ready = assertIs<PlayerLoadState.Ready>(viewModel.state.value.loadState)
        val replayState = assertNotNull(viewModel.state.value.currentState)
        val button = assertNotNull(
            replayState.nodes.values.firstOrNull { it.type.equals("button", ignoreCase = true) },
        )

        onNodeWithTag(PlayerUiTags.CANVAS).assertIsDisplayed()
        val bitmap = onNodeWithTag(PlayerUiTags.CANVAS).captureToImage()
        val pixels = bitmap.toPixelMap()
        val sourceWidth = replayState.renderViewportWidth ?: ready.screenWidthPx
        val sourceHeight = replayState.renderViewportHeight ?: ready.screenHeightPx
        val mapper = ReplayCoordinateMapper(
            sourceWidth = sourceWidth.toFloat(),
            sourceHeight = sourceHeight.toFloat(),
            viewportWidth = bitmap.width.toFloat(),
            viewportHeight = bitmap.height.toFloat(),
        )
        val center = mapper.mapPoint(
            (button.left + button.right) / 2.0,
            (button.top + button.bottom) / 2.0,
        )
        val x = center.x.roundToInt().coerceIn(0, pixels.width - 1)
        val y = center.y.roundToInt().coerceIn(0, pixels.height - 1)
        val pixel = pixels[x, y]
        val expected = Color(0xFF90CAF9)
        val coveredByContainer = Color(0xFFE8E8E8)
        assertTrue(
            colorNear(pixel, expected),
            "button center should stay button blue, was $pixel (container gray would be $coveredByContainer)",
        )
        assertFalse(
            colorNear(pixel, coveredByContainer),
            "fullscreen overlay container must not cover the button with #E8E8E8",
        )
    }

    @Test
    fun appBackgroundToggleUsesWhiteBaseUntilEnabled() = runComposeUiTest {
        val viewModel = newViewModel()
        setPlayerContent(viewModel)
        loadFixture(viewModel, "transparent-overlay")
        waitUntilReady(viewModel)

        fun canvasPixelAt(sourceX: Double, sourceY: Double): Color {
            val ready = assertIs<PlayerLoadState.Ready>(viewModel.state.value.loadState)
            val replayState = assertNotNull(viewModel.state.value.currentState)
            val bitmap = onNodeWithTag(PlayerUiTags.CANVAS).captureToImage()
            val mapper = ReplayCoordinateMapper(
                sourceWidth = (replayState.renderViewportWidth ?: ready.screenWidthPx).toFloat(),
                sourceHeight = (replayState.renderViewportHeight ?: ready.screenHeightPx).toFloat(),
                viewportWidth = bitmap.width.toFloat(),
                viewportHeight = bitmap.height.toFloat(),
            )
            val point = mapper.mapPoint(sourceX, sourceY)
            return bitmap.toPixelMap()[
                point.x.roundToInt().coerceIn(0, bitmap.width - 1),
                point.y.roundToInt().coerceIn(0, bitmap.height - 1),
            ]
        }

        assertFalse(viewModel.state.value.useAppBackgroundColor)
        assertTrue(colorNear(canvasPixelAt(1_000.0, 800.0), Color.White))

        onNodeWithTag(PlayerUiTags.APP_BACKGROUND).performClick()
        waitForIdle()

        assertTrue(viewModel.state.value.useAppBackgroundColor)
        assertTrue(colorNear(canvasPixelAt(1_000.0, 800.0), Color.Black))
    }

    private fun colorNear(actual: Color, expected: Color, tolerance: Float = 0.08f): Boolean {
        return kotlin.math.abs(actual.red - expected.red) <= tolerance &&
            kotlin.math.abs(actual.green - expected.green) <= tolerance &&
            kotlin.math.abs(actual.blue - expected.blue) <= tolerance &&
            kotlin.math.abs(actual.alpha - expected.alpha) <= tolerance
    }

    private fun androidx.compose.ui.test.ComposeUiTest.setPlayerContent(
        viewModel: ReplayPlayerViewModel,
    ) {
        setContent {
            val state by viewModel.state.collectAsState()
            ReplayPlayerContent(
                state = state,
                onAction = viewModel::onAction,
            )
        }
    }

    private fun androidx.compose.ui.test.ComposeUiTest.waitUntilReady(
        viewModel: ReplayPlayerViewModel,
    ) {
        waitUntil(timeoutMillis = 10_000) { viewModel.state.value.isReady }
        waitForIdle()
    }

    private fun newViewModel(): ReplayPlayerViewModel =
        ReplayPlayerViewModel(loadDispatcher = Dispatchers.Default)

    private fun loadFixture(viewModel: ReplayPlayerViewModel, name: String) {
        val content = readClasspathFixture(name)
        viewModel.onAction(
            PlayerAction.FileSelected(
                sourceName = "$name.replay",
                content = content,
            ),
        )
    }

    private fun readClasspathFixture(name: String): String {
        val path = "fixtures/v1/$name/$name.replay"
        val stream = requireNotNull(javaClass.classLoader.getResourceAsStream(path)) {
            "Missing classpath fixture: $path"
        }
        return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }
}
