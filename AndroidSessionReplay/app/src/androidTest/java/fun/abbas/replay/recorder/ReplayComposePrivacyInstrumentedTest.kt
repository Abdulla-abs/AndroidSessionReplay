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
import `fun`.abbas.replay.ComposeControlsActivity
import `fun`.abbas.replay.ComposeDemoSecrets
import `fun`.abbas.replay.MixedViewComposeActivity
import `fun`.abbas.replay.R
import `fun`.abbas.replay.recorder.writer.ReplayJson
import `fun`.abbas.replay.recorder.writer.ReplayWriterValidator
import `fun`.abbas.replay.recorder.writer.model.FullSnapshotFrame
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
        val intent = Intent(context, ComposeControlsActivity::class.java).apply {
            putExtra(ComposeControlsActivity.EXTRA_USE_EXTERNAL_FILES, true)
            putExtra(ComposeControlsActivity.EXTRA_REPLAY_SUBDIR, "fixtures/compose-privacy-test")
            putExtra(ComposeControlsActivity.EXTRA_REPLAY_FILE_NAME, "compose-controls.replay")
            putExtra(ComposeControlsActivity.EXTRA_PLAINTEXT_RECORDING, true)
            putExtra(ComposeControlsActivity.EXTRA_SEED_SECRETS, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }

        try {
        ActivityScenario.launch<ComposeControlsActivity>(intent).use {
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
        val frames = document.frames.filterIsInstance<FullSnapshotFrame>()
        assertTrue(frames.size >= 2)
        val blocked = frames.flatMap { it.nodes }.filter { it.type == "blocked" }
        assertTrue(blocked.isNotEmpty())
        for (node in blocked) {
            assertNull(node.text)
            assertNull(node.resourceId)
            assertTrue(node.children.isEmpty())
            assertTrue(node.right > node.left && node.bottom > node.top)
        }
        assertTrue(frames.any { frame -> frame.nodes.any { it.type == "editText" } })
        assertTrue(frames.any { frame -> frame.nodes.any { it.type == "recyclerView" } })
        assertTrue(frames.any { frame -> frame.nodes.any { it.type == "button" } })
        assertTrue(frames.any { frame -> frame.nodes.any { it.text == "ComposePublicAlias" } })
        assertTrue(frames.any { frame -> frame.nodes.any { it.text == "••••" } })
        assertTrue(
            frames.any { frame -> frame.nodes.any { it.text == "ComposeDynamic: 1" } },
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
        val intent = Intent(context, MixedViewComposeActivity::class.java).apply {
            putExtra(MixedViewComposeActivity.EXTRA_USE_EXTERNAL_FILES, true)
            putExtra(MixedViewComposeActivity.EXTRA_REPLAY_SUBDIR, "fixtures/mixed-privacy-test")
            putExtra(MixedViewComposeActivity.EXTRA_REPLAY_FILE_NAME, "mixed-view-compose.replay")
            putExtra(MixedViewComposeActivity.EXTRA_PLAINTEXT_RECORDING, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }

        try {
            ActivityScenario.launch<MixedViewComposeActivity>(intent).use {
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
            val frame = document.frames.filterIsInstance<FullSnapshotFrame>().last()
            val byId = frame.nodes.associateBy { it.id }
            val composeLabel = frame.nodes.first { it.text == "ComposeUnderView" }
            val parentId = composeLabel.parentId
            assertNotNull(parentId)
            val parent = byId[parentId]
            assertNotNull(parent)
            assertNotNull(parent!!.parentId)
            assertTrue(frame.nodes.any { it.type == "blocked" })
        } finally {
            SessionReplayTestSupport.restoreDemo()
        }
    }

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
