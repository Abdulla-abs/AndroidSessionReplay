package `fun`.abbas.replay

import android.content.Intent
import android.view.View
import android.widget.Button
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import `fun`.abbas.replay.compose.visualCapture
import `fun`.abbas.replay.crypto.VisualAesGcm
import `fun`.abbas.replay.format.*
import `fun`.abbas.replay.recorder.api.ReplayPrivacyMode
import `fun`.abbas.replay.recorder.api.setReplayPrivacy
import `fun`.abbas.replay.sdk.VisualRecordingResult
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ComposeV3MigrationTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<DemoApp>()
    private val session get() = app.nativeReplay

    @Test fun markerCapacityStopsRecordingWithoutCrashingComposition() {
        val intent = Intent(app, MixedViewComposeActivity::class.java).putExtra("plaintext_recording", true)
            .putExtra("replay_subdir", "compose-migration/capacity-${System.nanoTime()}")
        ActivityScenario.launch<MixedViewComposeActivity>(intent).use { scenario ->
            scenario.onActivity { activity ->
                activity.findViewById<ComposeView>(R.id.composeHost).setContent {
                    Box(Modifier.fillMaxSize()) {
                        repeat(1024) { key -> Box(Modifier.fillMaxSize().visualCapture(app.composeCapture, "capacity-$key")) }
                    }
                }
            }
            compose.waitForIdle()
            scenario.onActivity { it.findViewById<Button>(R.id.btnStart).performClick() }
            sample()
            finished()
            val published = session.result as VisualRecordingResult.Published
            assertEquals(VisualEndReason.SceneLimit, published.reason)
            VisualRecordingReader.open(published.file).use { assertEquals(VisualCompletion.Finished(VisualEndReason.SceneLimit), it.completion) }
        }
    }

    @Test fun controlsPrivacyScrollPauseRecreationAndSecondSession() {
        val intent = Intent(app, ComposeControlsActivity::class.java)
            .putExtra("plaintext_recording", true).putExtra("seed_secrets", true)
            .putExtra("replay_subdir", "compose-migration/controls-${System.nanoTime()}")
        ActivityScenario.launch<ComposeControlsActivity>(intent).use { scenario ->
            scenario.onActivity { it.findViewById<Button>(R.id.btnStart).performClick() }
            sample()
            scenario.onActivity { it.findViewById<Button>(R.id.btnBumpComposeText).performClick() }
            sample()
            scenario.onActivity {
                it.findViewById<Button>(R.id.btnPause).performClick()
                it.findViewById<Button>(R.id.btnBumpComposeText).performClick()
                session.event("PausedMustNotExist")
            }
            sample()
            scenario.onActivity {
                it.findViewById<Button>(R.id.btnBumpComposeText).performClick()
            }
            // Finish the paused UI update before resuming the immediate SDK observation.
            compose.waitForIdle()
            scenario.onActivity {
                it.findViewById<Button>(R.id.btnResume).performClick()
            }
            sample()
            compose.onNodeWithTag("compose-lazy-list").performScrollTo()
            sample()
            compose.onNodeWithTag("compose-lazy-list").performScrollToIndex(15)
            sample()
            scenario.recreate()
            sample()
            scenario.onActivity {
                assertEquals(session.result.toString(), NativeReplaySession.State.Recording, session.state)
                it.findViewById<Button>(R.id.btnStop).performClick()
            }
            finished()
            val file = archive("controls.vsc3")
            VisualRecordingReader.open(file).use { reader ->
                val texts = texts(reader)
                assertTrue(texts.containsAll(listOf("ComposeDynamic: 0", "ComposeDynamic: 1", "ComposeDynamic: 3", "ComposePublicAlias", "ComposeItem 16")))
                assertFalse(texts.contains("ComposeDynamic: 2"))
                assertSafe(texts)
                val events = mutableListOf<String>().also { names -> reader.forEachEvent { names += it.name } }
                assertTrue(events.containsAll(listOf("recording:pause", "recording:resume", "screen:ComposeControlsActivity")))
                assertFalse(events.contains("PausedMustNotExist"))
            }
            // Existing modifier nodes must remain usable for another session without recreating the host.
            compose.onNodeWithTag("compose-dynamic").performScrollTo()
            compose.waitForIdle()
            scenario.onActivity { it.findViewById<Button>(R.id.btnStart).performClick() }
            sample()
            scenario.onActivity { it.findViewById<Button>(R.id.btnStop).performClick() }
            finished()
            VisualRecordingReader.open((session.result as VisualRecordingResult.Published).file).use {
                assertTrue(texts(it).contains("ComposeDynamic: 3"))
            }
        }
    }

    @Test fun encryptedMixedPageKeepsNativeOrderAndExports() {
        val intent = Intent(app, MixedViewComposeActivity::class.java)
            .putExtra("replay_subdir", "compose-migration/mixed-${System.nanoTime()}")
        lateinit var key: ByteArray
        ActivityScenario.launch<MixedViewComposeActivity>(intent).use { scenario ->
            scenario.onActivity {
                it.findViewById<Button>(R.id.btnStart).performClick()
                assertTrue(session.encrypted)
                key = session.keys.provider().acquire().use { material -> material.copyBytes() }
            }
            sample()
            scenario.recreate()
            sample()
            scenario.onActivity { it.findViewById<Button>(R.id.btnStop).performClick() }
            finished()
            scenario.onActivity {
                assertTrue(it.findViewById<Button>(R.id.btnExportReplay).isEnabled)
                assertTrue(it.findViewById<Button>(R.id.btnExportPak).isEnabled)
            }
        }
        try {
            val encrypted = (session.result as VisualRecordingResult.Published).file
            VisualRecordingReader.open(encrypted, VisualAesGcm { key.copyOf() }).use { reader ->
                assertSafe(texts(reader))
                var ordered = false
                for (time in 0..reader.durationMs step 25) {
                    val elements = reader.sceneAt(time)?.windows?.flatMap { it.elements }.orEmpty()
                    val native = elements.indexOfFirst { (it.paint as? VisualPaint.Text)?.text == "ViewSidePublic" }
                    val composed = elements.indexOfFirst { (it.paint as? VisualPaint.Text)?.text == "ComposeUnderView" }
                    if (native >= 0 && composed > native) ordered = true
                }
                assertTrue(ordered)
            }
        } finally { key.fill(0) }
        ActivityScenario.launch<MixedViewComposeActivity>(intent.putExtra("plaintext_recording", true)).use { scenario ->
            scenario.onActivity { it.findViewById<Button>(R.id.btnStart).performClick() }
            sample()
            scenario.onActivity { it.findViewById<Button>(R.id.btnStop).performClick() }
            finished()
            VisualRecordingReader.open(archive("mixed.vsc3")).use {
                assertTrue(texts(it).containsAll(listOf("ViewSidePublic", "ComposeUnderView")))
            }
        }
    }

    @Test fun nativeSessionNavigatesIntoComposeAndBack() {
        val intent = Intent(app, MainActivity::class.java).putExtra("plaintext_recording", true)
            .putExtra("auto_tick", false).putExtra("replay_subdir", "compose-migration/navigation-${System.nanoTime()}")
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            scenario.onActivity {
                it.findViewById<Button>(R.id.btnStart).performClick()
                it.findViewById<Button>(R.id.btnOpenComposeControls).performClick()
            }
            sample()
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<ComposeControlsActivity>().single()
                assertEquals(session.result.toString(), NativeReplaySession.State.Recording, session.state)
                activity.finish()
            }
            sample()
            scenario.onActivity { it.findViewById<Button>(R.id.btnStop).performClick() }
            finished()
            scenario.onActivity { assertTrue(it.findViewById<Button>(R.id.btnExportReplay).isEnabled) }
            VisualRecordingReader.open(archive("navigation.vsc3")).use {
                assertTrue(texts(it).contains("ComposeDynamic: 0"))
                val screens = mutableListOf<String>().also { names -> it.forEachEvent { event -> names += event.name } }
                assertTrue(screens.count { name -> name == "screen:MainActivity" } >= 2)
            }
        }
    }

    @Test fun privacyChangesNeverEvaluateProtectedSuppliersAndApplyClipsAndAlpha() {
        val mode = mutableStateOf(ReplayPrivacyMode.Block)
        val intent = Intent(app, MixedViewComposeActivity::class.java)
            .putExtra("plaintext_recording", true)
            .putExtra("replay_subdir", "compose-migration/privacy-${System.nanoTime()}")
        var reads = 0
        ActivityScenario.launch<MixedViewComposeActivity>(intent).use { scenario ->
            scenario.onActivity { activity ->
                activity.findViewById<ComposeView>(R.id.composeHost).setContent {
                    Box(Modifier.fillMaxSize().graphicsLayer(alpha = .5f).visualCapture(app.composeCapture, "parent", privacy = mode.value, alpha = .5f)) {
                        Box(Modifier.fillMaxSize().graphicsLayer(alpha = .5f).visualCapture(app.composeCapture, "child", parentKey = "parent", privacy = ReplayPrivacyMode.Unmask, alpha = .5f) {
                            reads++
                            listOf(VisualPaint.Fill(0xFF123456.toInt()))
                        })
                        Box(Modifier.fillMaxSize().visualCapture(app.composeCapture, "password", password = true, privacy = ReplayPrivacyMode.Unmask) {
                            error("Password supplier must never be read")
                        })
                    }
                }
                activity.findViewById<Button>(R.id.btnStart).performClick()
            }
            sample()
            scenario.onActivity { assertEquals(0, reads); mode.value = ReplayPrivacyMode.Mask }
            sample()
            scenario.onActivity {
                assertTrue(reads > 0)
                reads = 0
                it.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
            }
            sample()
            scenario.onActivity {
                assertEquals(0, reads)
                it.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                it.findViewById<View>(R.id.composeHost).setReplayPrivacy(ReplayPrivacyMode.Block)
            }
            sample()
            scenario.onActivity {
                assertEquals(0, reads)
                it.findViewById<Button>(R.id.btnStop).performClick()
            }
            finished()
        }
        VisualRecordingReader.open(archive("privacy.vsc3")).use { reader ->
            var found = false
            for (time in 0..reader.durationMs step 25) {
                for (element in reader.sceneAt(time)?.windows?.flatMap { it.elements }.orEmpty()) {
                    if (element.paint == VisualPaint.Fill(0xFF123456.toInt())) {
                        assertEquals(.25f, element.alpha, .0001f)
                        assertTrue(element.clips.size >= 4)
                        found = true
                    }
                }
            }
            assertTrue(found)
        }
    }

    private fun sample() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).forEach {
                it.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
        compose.waitForIdle()
        Thread.sleep(450)
    }
    private fun finished() {
        val until = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < until) {
            var done = false
            InstrumentationRegistry.getInstrumentation().runOnMainSync { done = session.state == NativeReplaySession.State.Idle }
            if (done) { assertTrue(session.result.toString(), session.result is VisualRecordingResult.Published); return }
            Thread.sleep(50)
        }
        fail("Publication timeout")
    }
    private fun archive(name: String): File = (session.result as VisualRecordingResult.Published).file
        .copyTo(File(app.filesDir, "compose-migration/$name").also { it.parentFile!!.mkdirs() }, overwrite = true)
    private fun texts(reader: VisualRecordingReader): Set<String> {
        assertEquals(VisualCompletion.Finished(VisualEndReason.Stopped), reader.completion)
        return (0..reader.durationMs step 25).flatMap { time ->
            reader.sceneAt(time)?.windows?.flatMap { it.elements }?.mapNotNull { (it.paint as? VisualPaint.Text)?.text }.orEmpty()
        }.toSet()
    }
    private fun assertSafe(texts: Set<String>) {
        for (secret in listOf(ComposeDemoSecrets.EDIT_SECRET, ComposeDemoSecrets.PASSWORD_SECRET,
            ComposeDemoSecrets.MASKED_NAME, ComposeDemoSecrets.BLOCKED_CHILD, "MixedBlockedSecret")) {
            assertFalse("Leaked $secret", texts.any { it.contains(secret) })
        }
    }
}
