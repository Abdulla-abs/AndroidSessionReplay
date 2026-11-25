package `fun`.abbas.replay.recorder

import android.content.Intent
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import `fun`.abbas.replay.LegacyComposeControlsActivity
import `fun`.abbas.replay.ComposeDemoSecrets
import `fun`.abbas.replay.LegacyMixedViewComposeActivity
import `fun`.abbas.replay.R
import `fun`.abbas.replay.recorder.writer.ReplayJson
import `fun`.abbas.replay.recorder.writer.ReplayWriterValidator
import `fun`.abbas.replay.recorder.writer.model.FullSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.SceneSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayNode
import `fun`.abbas.replay.recorder.writer.model.ReplayDocument
import org.hamcrest.Matchers.containsString
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class ReplayComposePrivacyInstrumentedTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    @Test
    fun recording_composePrivacyModes_produceSafeReplayFile() {
        SessionReplayTestSupport.install(SessionReplayTestSupport.jsonDemoConfig())
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val outDir = File(context.getExternalFilesDir(null), "fixtures/compose-privacy-test").also {
            it.mkdirs()
            it.listFiles()?.forEach { child -> if (child.isFile) child.delete() }
        }
        val intent = Intent(context, LegacyComposeControlsActivity::class.java).apply {
            putExtra(LegacyComposeControlsActivity.EXTRA_USE_EXTERNAL_FILES, true)
            putExtra(LegacyComposeControlsActivity.EXTRA_REPLAY_SUBDIR, "fixtures/compose-privacy-test")
            putExtra(LegacyComposeControlsActivity.EXTRA_REPLAY_FILE_NAME, "compose-controls.replay")
            putExtra(LegacyComposeControlsActivity.EXTRA_PLAINTEXT_RECORDING, true)
            putExtra(LegacyComposeControlsActivity.EXTRA_SEED_SECRETS, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }

        try {
        ActivityScenario.launch<LegacyComposeControlsActivity>(intent).use { scenario ->
            scenario.onActivity { it.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            clickStart()
            awaitMs(400)
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("compose-plain-input").performTextClearance()
            composeRule.onNodeWithTag("compose-plain-input")
                .performTextInput(ComposeDemoSecrets.EDIT_SECRET)
            composeRule.onNodeWithTag("compose-password-input").performTextClearance()
            composeRule.onNodeWithTag("compose-password-input")
                .performTextInput(ComposeDemoSecrets.PASSWORD_SECRET)
            composeRule.waitForIdle()
            onView(withId(R.id.btnBumpComposeText)).perform(click())
            awaitMs(500)
            composeRule.onNodeWithTag("compose-lazy-list").performTouchInput { swipeUp() }
            awaitMs(500)
            clickStopAndAwait()
            // Do not let the device password manager open a save dialog over the next fixture.
            scenario.onActivity { activity ->
                if (android.os.Build.VERSION.SDK_INT >= 26) {
                    activity.getSystemService(android.view.autofill.AutofillManager::class.java)?.cancel()
                }
            }
        }

        val replayFile = File(outDir, "compose-controls.replay")
        assertTrue(replayFile.exists() && replayFile.length() > 0L)
        val bytes = replayFile.readText(Charsets.UTF_8)
        for (secret in listOf(
            ComposeDemoSecrets.EDIT_SECRET,
            ComposeDemoSecrets.PASSWORD_SECRET,
            ComposeDemoSecrets.BLOCKED_CHILD,
            ComposeDemoSecrets.MASKED_NAME,
        )) {
            assertFalse("leaked $secret", bytes.contains(secret))
        }
        assertTrue(bytes.contains("ComposePublicAlias"))
        assertTrue(bytes.contains("ComposeDynamic: 1") || bytes.contains("ComposeDynamic: 0"))

        val document = ReplayJson.format.decodeFromString(
            ReplayDocument.serializer(),
            bytes,
        )
        assertNull(ReplayWriterValidator.validate(document))
        val frames = snapshotNodes(document)
        assertTrue(frames.size >= 2)
        val blocked = frames.flatten().filter { it.type == "blocked" }
        assertTrue(blocked.isNotEmpty())
        for (node in blocked) {
            assertNull(node.text)
            assertNull(node.resourceId)
            assertTrue(node.children.isEmpty())
            assertTrue(node.right > node.left && node.bottom > node.top)
        }
        assertTrue(frames.any { frame -> frame.any { it.type == "editText" } })
        assertTrue(frames.any { frame -> frame.any { it.type == "recyclerView" } })
        assertTrue(frames.any { frame -> frame.any { it.type == "button" } })
        assertTrue(frames.any { frame -> frame.any { it.text == "ComposePublicAlias" } })
        assertTrue(frames.any { frame -> frame.any { it.text == "••••" } })
        assertTrue(
            frames.any { frame -> frame.any { it.text == "ComposeDynamic: 1" } },
        )
        } finally {
            SessionReplayTestSupport.restoreDemo()
        }
    }

    @Test
    fun recording_mixedViewCompose_hangsComposeUnderComposeView() {
        SessionReplayTestSupport.install(SessionReplayTestSupport.jsonDemoConfig())
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val outDir = File(context.getExternalFilesDir(null), "fixtures/mixed-privacy-test").also {
            it.mkdirs()
            it.listFiles()?.forEach { child -> if (child.isFile) child.delete() }
        }
        val intent = Intent(context, LegacyMixedViewComposeActivity::class.java).apply {
            putExtra(LegacyMixedViewComposeActivity.EXTRA_USE_EXTERNAL_FILES, true)
            putExtra(LegacyMixedViewComposeActivity.EXTRA_REPLAY_SUBDIR, "fixtures/mixed-privacy-test")
            putExtra(LegacyMixedViewComposeActivity.EXTRA_REPLAY_FILE_NAME, "mixed-view-compose.replay")
            putExtra(LegacyMixedViewComposeActivity.EXTRA_PLAINTEXT_RECORDING, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }

        try {
            ActivityScenario.launch<LegacyMixedViewComposeActivity>(intent).use { scenario ->
                scenario.onActivity { it.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
                clickStart()
                awaitMs(700)
                clickStopAndAwait()
            }

            val replayFile = File(outDir, "mixed-view-compose.replay")
            assertTrue(replayFile.exists() && replayFile.length() > 0L)
            val bytes = replayFile.readText(Charsets.UTF_8)
            assertFalse(bytes.contains("MixedBlockedSecret"))
            assertTrue(bytes.contains("ViewSidePublic"))
            assertTrue(bytes.contains("ComposeUnderView"))

            val document = ReplayJson.format.decodeFromString(
                ReplayDocument.serializer(),
                bytes,
            )
            assertNull(ReplayWriterValidator.validate(document))
            val nodes = snapshotNodes(document).last()
            val byId = nodes.associateBy { it.id }
            val composeLabel = nodes.first { it.text == "ComposeUnderView" }
            val parentId = composeLabel.parentId
            assertNotNull(parentId)
            val parent = byId[parentId]
            assertNotNull(parent)
            assertNotNull(parent!!.parentId)
            assertTrue(nodes.any { it.type == "blocked" })
        } finally {
            SessionReplayTestSupport.restoreDemo()
        }
    }

    private fun snapshotNodes(document: ReplayDocument): List<List<ReplayNode>> =
        document.frames.mapNotNull { frame -> when (frame) {
            is FullSnapshotFrame -> frame.nodes
            is SceneSnapshotFrame -> frame.windows.flatMap { it.nodes }
            else -> null
        } }

    private fun clickStart() {
        onView(withId(R.id.btnStart)).perform(click())
        waitUntil(5_000) { statusContains("Recording") }
    }

    private fun clickStopAndAwait() {
        onView(withId(R.id.btnStop)).perform(click())
        waitUntil(20_000) { statusContains("Stopped") }
    }

    private fun statusContains(fragment: String): Boolean = try {
        onView(withId(R.id.statusText)).check(matches(withText(containsString(fragment))))
        true
    } catch (_: Throwable) {
        false
    }

    private fun awaitMs(ms: Long) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            composeRule.waitForIdle()
            Thread.sleep(50)
        }
    }

    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
            if (condition()) return
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            Thread.sleep(50)
        }
        error("timed out after ${timeoutMs}ms")
    }
}
