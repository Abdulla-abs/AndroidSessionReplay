package `fun`.abbas.session_replay_player.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import `fun`.abbas.replay.crypto.VisualAesGcm
import `fun`.abbas.replay.format.VisualEndReason
import `fun`.abbas.replay.format.VisualRecordingWriter
import `fun`.abbas.replay.format.VisualScene
import `fun`.abbas.session_replay_player.file.DesktopReplayFilePicker
import `fun`.abbas.session_replay_player.player.viewmodel.ReplayPlayerViewModel
import java.util.Base64
import kotlin.test.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalTestApi::class)
class VisualEncryptedOpenUiTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun pickerPromptsForKeyAndRetriesFailedAuthentication() = runComposeUiTest {
        val file = folder.newFile("protected.vsc3.enc")
        val fixtureKey = { ByteArray(32) { it.toByte() } }
        VisualRecordingWriter(file, 4096, VisualAesGcm(fixtureKey)).use {
            it.appendScene(0, VisualScene(32, 32, emptyList()))
            it.appendScene(100, VisualScene(32, 32, emptyList()))
            it.finish(VisualEndReason.Stopped)
        }
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry.createUnsafe(this).apply {
                currentState = Lifecycle.State.STARTED
            }
        }
        val viewModel = ReplayPlayerViewModel()
        setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                ReplayPlayerScreen(viewModel, pickReplayFile = { DesktopReplayFilePicker.PickedPath(file.name, file) })
            }
        }
        val encoder = Base64.getUrlEncoder().withoutPadding()
        onNodeWithTag(PlayerUiTags.OPEN).performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodes(hasText("Encrypted replay")).fetchSemanticsNodes().size == 1 }
        onNodeWithTag(PlayerUiTags.PORTABLE_KEY_FIELD).performTextInput(encoder.encodeToString(ByteArray(32)))
        onNodeWithTag(PlayerUiTags.PORTABLE_KEY_CONFIRM).performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodes(hasText("Try another key")).fetchSemanticsNodes().size == 1 }
        onNodeWithText("Try another key").performClick()
        onNodeWithTag(PlayerUiTags.PORTABLE_KEY_FIELD).performTextInput(encoder.encodeToString(fixtureKey()))
        onNodeWithTag(PlayerUiTags.PORTABLE_KEY_CONFIRM).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodes(hasContentDescription("Recorded visual scene")).fetchSemanticsNodes().size == 1
        }
        onNodeWithText("Encrypted").assertIsDisplayed()
        onNodeWithContentDescription("Recorded visual scene").assertIsDisplayed()
    }
}
