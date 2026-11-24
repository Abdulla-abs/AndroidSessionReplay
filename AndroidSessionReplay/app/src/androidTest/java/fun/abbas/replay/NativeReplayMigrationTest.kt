package `fun`.abbas.replay

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import `fun`.abbas.replay.crypto.VisualAesGcm
import `fun`.abbas.replay.format.VisualAuthenticationFailed
import `fun`.abbas.replay.format.VisualCompletion
import `fun`.abbas.replay.format.VisualEndReason
import `fun`.abbas.replay.format.VisualEvent
import `fun`.abbas.replay.format.VisualKeyRequired
import `fun`.abbas.replay.format.VisualPaint
import `fun`.abbas.replay.format.VisualRecordingReader
import `fun`.abbas.replay.recorder.api.RecorderState
import `fun`.abbas.replay.recorder.api.SessionReplay
import `fun`.abbas.replay.sdk.VisualRecordingResult
import `fun`.abbas.replay.sdk.VisualRecoveryResult
import `fun`.abbas.replay.sdk.VisualReplay
import java.io.File
import java.io.RandomAccessFile
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeReplayMigrationTest {
    private val app get() = ApplicationProvider.getApplicationContext<DemoApp>()
    private val session get() = app.nativeReplay

    @Test fun plaintextHomeDetailWindowsPauseAndRecreation() {
        val directory = File(app.filesDir, "native-migration/plain-${System.nanoTime()}")
        val intent = Intent(app, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_PLAINTEXT_RECORDING, true)
            .putExtra(MainActivity.EXTRA_AUTO_TICK, false)
            .putExtra(MainActivity.EXTRA_REPLAY_SUBDIR, directory.relativeTo(app.filesDir).path)
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            scenario.onActivity { activity ->
                // Use native bitmap pixels, not an unsupported adaptive launcher drawable.
                activity.findViewById<ImageView>(R.id.demoImage).setImageBitmap(
                    Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) })
                activity.findViewById<TextView>(R.id.passwordInput).text = "PasswordNeverCapture"
                activity.findViewById<Button>(R.id.btnStart).performClick()
                assertEquals(NativeReplaySession.State.Recording, session.state)
                assertTrue(SessionReplay.state() == null || SessionReplay.state() == RecorderState.Idle || SessionReplay.state() == RecorderState.Stopped)
            }
            Thread.sleep(350)
            scenario.onActivity { activity ->
                val image = activity.findViewById<ImageView>(R.id.demoImage)
                activity.findViewById<android.widget.ScrollView>(R.id.main).scrollTo(0, image.top - 500)
            }
            Thread.sleep(550)
            scenario.onActivity { activity ->
                activity.findViewById<android.widget.ScrollView>(R.id.main).scrollTo(0, 0)
                activity.findViewById<Button>(R.id.btnPause).performClick()
                activity.findViewById<TextView>(R.id.dynamicText).text = "PausedNeverCapture"
                session.event("PausedEventNeverCapture")
            }
            Thread.sleep(350)
            scenario.onActivity { activity ->
                activity.findViewById<TextView>(R.id.dynamicText).text = "ResumedCapture"
                activity.findViewById<Button>(R.id.btnResume).performClick()
            }
            Thread.sleep(350)
            scenario.recreate()
            scenario.onActivity { assertEquals(NativeReplaySession.State.Recording, session.state) }
            Thread.sleep(300)
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
            InstrumentationRegistry.getInstrumentation().runOnMainSync { session.event("BackgroundNeverCapture") }
            Thread.sleep(250)
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
            Thread.sleep(250)
            // Popup and dialog are exercised through their actual home-screen controls.
            scenario.onActivity { it.findViewById<Button>(R.id.btnShowPopup).performClick() }
            Thread.sleep(350)
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            Thread.sleep(250)
            scenario.onActivity { it.findViewById<Button>(R.id.btnShowDialog).performClick() }
            Thread.sleep(350)
            // Dismiss with the framework back action, preserving the host's dismiss callback.
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            Thread.sleep(250)
            scenario.onActivity { it.findViewById<Button>(R.id.btnOpenDetail).performClick() }
            await {
                var found = false
                InstrumentationRegistry.getInstrumentation().runOnMainSync {
                    found = resumedActivity() is DetailActivity
                }
                found
            }
            Thread.sleep(350)
            InstrumentationRegistry.getInstrumentation().runOnMainSync { resumedActivity()!!.finish() }
            await {
                var found = false
                InstrumentationRegistry.getInstrumentation().runOnMainSync { found = resumedActivity() is MainActivity }
                found
            }
            Thread.sleep(300)
            scenario.onActivity { it.findViewById<Button>(R.id.btnStop).performClick() }
            awaitFinished()
            scenario.onActivity { activity ->
                assertTrue(activity.findViewById<Button>(R.id.btnExportReplay).isEnabled)
                assertFalse(activity.findViewById<Button>(R.id.btnExportPak).isEnabled)
            }
        }
        val published = session.result as VisualRecordingResult.Published
        assertEquals(VisualEndReason.Stopped, published.reason)
        assertEquals(1, directory.listFiles()!!.size)
        published.file.copyTo(File(app.filesDir, "native-migration/home.vsc3"), overwrite = true)
        VisualRecordingReader.open(published.file).use { reader ->
            val events = mutableListOf<VisualEvent>().also { reader.forEachEvent(it::add) }
            val names = events.map { it.name }
            assertTrue(names.containsAll(listOf("screen:MainActivity", "screen:DetailActivity", "recording:pause", "recording:resume")))
            assertFalse(names.contains("PausedEventNeverCapture"))
            assertFalse(names.contains("BackgroundNeverCapture"))
            val texts = mutableSetOf<String>()
            var image = false
            var multipleWindows = false
            for (time in 0..reader.durationMs step 25) {
                val scene = reader.sceneAt(time) ?: continue
                multipleWindows = multipleWindows || scene.windows.size > 1
                for (element in scene.windows.flatMap { it.elements }) when (val paint = element.paint) {
                    is VisualPaint.Text -> texts += paint.text
                    is VisualPaint.Image -> paint.resource?.let { assertTrue(reader.readPng(it).isNotEmpty()); image = true }
                    else -> Unit
                }
            }
            assertTrue(texts.contains("ResumedCapture"))
            assertTrue(texts.contains(DetailActivity.TITLE))
            assertTrue(texts.contains("Popup window content"))
            assertTrue(texts.contains("Confirm Dialog"))
            assertFalse(texts.contains("PausedNeverCapture"))
            assertFalse(texts.contains("PasswordNeverCapture"))
            assertFalse(texts.contains("MaskedAccountName"))
            assertFalse(texts.contains("BlockedChildSecret"))
            assertTrue(image)
            assertTrue(multipleWindows)
            assertEquals(VisualCompletion.Finished(VisualEndReason.Stopped), reader.completion)
        }
    }

    @Test fun encryptedPublicationAndPendingRecoveryKeepOriginalOnMissingOrWrongKey() {
        val directory = File(app.filesDir, "native-migration/encrypted-${System.nanoTime()}")
        val intent = Intent(app, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_AUTO_TICK, false)
            .putExtra(MainActivity.EXTRA_REPLAY_SUBDIR, directory.relativeTo(app.filesDir).path)
        lateinit var bytes: ByteArray
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            scenario.onActivity {
                it.findViewById<Button>(R.id.btnStart).performClick()
                assertTrue(session.encrypted)
                assertTrue(it.findViewById<Button>(R.id.btnExportPak).isEnabled)
                bytes = session.keys.provider().acquire().use { key -> key.copyBytes() }
            }
            try {
                Thread.sleep(500)
                scenario.onActivity { it.findViewById<Button>(R.id.btnStop).performClick() }
                awaitFinished()
                val file = (session.result as VisualRecordingResult.Published).file
                val provider = VisualAesGcm { bytes.copyOf() }
                val committed = VisualRecordingReader.open(file, provider).use {
                    assertTrue(it.isEncrypted)
                    assertNotNull(it.sceneAt(it.durationMs))
                    assertEquals(VisualCompletion.Finished(VisualEndReason.Stopped), it.completion)
                    it.committedBytes
                }
                // Recreate the exact complete-commit prefix left by an interrupted writer.
                val pending = File(directory, "replay-interrupted.vsc3.enc.pending")
                file.copyTo(pending)
                RandomAccessFile(pending, "rw").use { it.setLength(committed) }
                val original = pending.readBytes()
                val noKey = VisualReplay.recoverPending(directory).single() as VisualRecoveryResult.Rejected
                assertTrue(noKey.cause is VisualKeyRequired)
                assertArrayEquals(original, pending.readBytes())
                val wrongKey = VisualReplay.recoverPending(directory, VisualAesGcm { ByteArray(32) { 17 } }).single() as VisualRecoveryResult.Rejected
                assertTrue(wrongKey.cause is VisualAuthenticationFailed)
                assertArrayEquals(original, pending.readBytes())
                val releaseKey = java.util.concurrent.CountDownLatch(1)
                val keyDestroyed = java.util.concurrent.atomic.AtomicBoolean(false)
                val ownedKey = bytes.copyOf()
                val material = object : `fun`.abbas.replay.recorder.api.ReplayPortableKeyMaterial {
                    override fun copyBytes(): ByteArray {
                        if (!releaseKey.await(15, java.util.concurrent.TimeUnit.SECONDS)) throw java.io.IOException("Key wait timed out")
                        return ownedKey.copyOf()
                    }
                    override fun destroy() { ownedKey.fill(0); keyDestroyed.set(true) }
                }
                scenario.onActivity { session.recover(directory, material) }
                try {
                    scenario.recreate()
                    scenario.onActivity {
                        assertTrue(session.recovering)
                        assertFalse(it.findViewById<Button>(R.id.btnStart).isEnabled)
                    }
                } finally { releaseKey.countDown() }
                awaitFinished()
                assertTrue(keyDestroyed.get())
                val recovered = checkNotNull(session.recovery)
                assertEquals(VisualCompletion.RecoveredPartial, recovered.completion)
                VisualRecordingReader.open(recovered.file, provider).use { assertNotNull(it.sceneAt(it.durationMs)) }

                scenario.recreate()
                scenario.onActivity {
                    assertFalse(it.findViewById<Button>(R.id.btnExportPak).isEnabled)
                    assertTrue(it.findViewById<Button>(R.id.btnExportReplay).isEnabled)
                    assertTrue(it.findViewById<TextView>(R.id.statusText).text.startsWith("Recovered"))
                }
            } finally { bytes.fill(0) }
        }
    }

    private fun resumedActivity(): Activity? = ActivityLifecycleMonitorRegistry.getInstance()
        .getActivitiesInStage(Stage.RESUMED).firstOrNull()

    private fun awaitFinished() = await {
        var finished = false
        InstrumentationRegistry.getInstrumentation().runOnMainSync { finished = !session.busy }
        finished
    }

    private fun await(condition: () -> Boolean) {
        val until = android.os.SystemClock.uptimeMillis() + 15_000
        while (!condition() && android.os.SystemClock.uptimeMillis() < until) Thread.sleep(50)
        assertTrue("Timed out waiting for native replay", condition())
    }
}
