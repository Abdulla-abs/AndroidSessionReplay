package `fun`.abbas.replay

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.UiController
import androidx.test.espresso.ViewAction
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import `fun`.abbas.replay.crypto.VisualAesGcm
import `fun`.abbas.replay.format.VisualCompletion
import `fun`.abbas.replay.format.VisualRecordingReader
import `fun`.abbas.replay.recorder.crypto.ReplayPortableKey
import org.hamcrest.Matcher
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Two externally orchestrated phases. The host must actually force-stop phase one. */
@RunWith(AndroidJUnit4::class)
class NativeEncryptedForceStopTest {
    private val app get() = ApplicationProvider.getApplicationContext<DemoApp>()
    private val session get() = app.nativeReplay
    private fun runId(): String {
        val value = InstrumentationRegistry.getArguments().getString("nativeForceStopRun")
        assumeTrue("Use tools/run_native_encrypted_force_stop.py", value != null)
        return checkNotNull(value).also { require(it.matches(Regex("[a-zA-Z0-9_-]{1,64}"))) }
    }
    private fun directory(run: String) = File(app.filesDir, "native-encrypted-force-stop/$run")
    private fun keyFile(run: String) = File(app.noBackupFilesDir, "native-force-stop-$run.key")
    private fun intent(run: String) = Intent(app, MainActivity::class.java)
        .putExtra(MainActivity.EXTRA_AUTO_TICK, false)
        .putExtra(MainActivity.EXTRA_REPLAY_SUBDIR, directory(run).relativeTo(app.filesDir).path)

    @Test fun holdEncryptedMainForExternalForceStop() {
        val run = runId()
        ActivityScenario.launch<MainActivity>(intent(run)).use { scenario ->
            scenario.onActivity { activity ->
                activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                activity.findViewById<ImageView>(R.id.demoImage).setImageBitmap(
                    Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) })
                activity.findViewById<TextView>(R.id.passwordInput).text = "ForceStopPasswordNeverCapture"
                activity.findViewById<Button>(R.id.btnStart).performClick()
                assertEquals(NativeReplaySession.State.Recording, session.state)
                assertTrue(session.encrypted)
                assertTrue(activity.findViewById<Button>(R.id.btnExportPak).isEnabled)
                session.keys.provider().acquire().use { material ->
                    val bytes = material.copyBytes()
                    try { keyFile(run).writeBytes(bytes) } finally { bytes.fill(0) }
                }
            }
            Thread.sleep(450)
            scenario.onActivity { activity ->
                val image = activity.findViewById<View>(R.id.demoImage)
                activity.findViewById<ScrollView>(R.id.main).scrollTo(0, image.top - 400)
            }
            Thread.sleep(900)
            scenario.onActivity { activity ->
                activity.findViewById<ScrollView>(R.id.main).scrollTo(0, 0)
            }
            onView(withId(R.id.btnBumpText)).perform(click())
            Thread.sleep(450)
            val pending = checkNotNull(directory(run).listFiles()).single { it.name.endsWith(".vsc3.enc.pending") }
            assertTrue(pending.length() > 64)
            File(directory(run), "writer-ready.json").writeText(JSONObject()
                .put("pendingName", pending.name).put("pid", android.os.Process.myPid()).toString())
            // Test completion would terminate instrumentation. Keep it alive until the host's am force-stop.
            Thread.sleep(180_000)
            fail("The host did not force-stop the live recording")
        }
    }

    @Test fun recoverActualPendingAndHoldSystemExport() {
        val run = runId()
        val encoded = keyFile(run).readText().toCharArray()
        val bytes = ReplayPortableKey.decodeBase64Url(encoded).getOrThrow().use { it.copyBytes() }
        assertEquals(32, bytes.size)
        assertTrue(keyFile(run).delete())
        val pending = checkNotNull(directory(run).listFiles()).single { it.name.endsWith(".vsc3.enc.pending") }
        val original = pending.readBytes()
        try {
            ActivityScenario.launch<MainActivity>(intent(run)).use { scenario ->
                scenario.onActivity {
                    it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    assertFalse(session.busy)
                    assertFalse(session.keys.hasKey())
                }
                confirmRecovery(scenario, null)
                await { !session.recovering }
                assertTrue(checkNotNull(session.recoveryMessage).contains("require their original key"))
                assertArrayEquals(original, pending.readBytes())

                val wrong = bytes.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
                try { confirmRecovery(scenario, wrong) } finally { wrong.fill(0) }
                await { !session.recovering }
                assertTrue(checkNotNull(session.recoveryMessage).contains("authentication failed"))
                assertArrayEquals(original, pending.readBytes())

                confirmRecovery(scenario, bytes)
                await { !session.recovering }
                val recovered = checkNotNull(session.recovery)
                assertEquals(VisualCompletion.RecoveredPartial, recovered.completion)
                assertFalse(pending.exists())
                VisualRecordingReader.open(recovered.file, VisualAesGcm { bytes.copyOf() }).use { reader ->
                    assertTrue(reader.isEncrypted)
                    assertEquals(VisualCompletion.RecoveredPartial, reader.completion)
                    assertNotNull(reader.sceneAt(reader.durationMs))
                }
                scenario.recreate()
                scenario.onActivity {
                    it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    assertFalse(it.findViewById<Button>(R.id.btnExportPak).isEnabled)
                    assertTrue(it.findViewById<Button>(R.id.btnExportReplay).isEnabled)
                    assertTrue(it.findViewById<TextView>(R.id.statusText).text.startsWith("Recovered"))
                    it.findViewById<Button>(R.id.btnExportReplay).performClick()
                }
                onView(withText("Save as…")).inRoot(isDialog()).perform(click())
                File(directory(run), "export-ready.json").writeText(JSONObject()
                    .put("recoveredName", recovered.file.name)
                    .put("missingKeyPreserved", true).put("wrongKeyPreserved", true)
                    .put("completion", "RecoveredPartial").toString())
                // The host operates the real DocumentsUI and compares its bytes with recoveredName.
                await(180_000) { File(directory(run), "export-verified").isFile }
            }
        } finally { bytes.fill(0) }
    }

    private fun confirmRecovery(scenario: ActivityScenario<MainActivity>, bytes: ByteArray?) {
        scenario.onActivity { it.findViewById<Button>(R.id.btnRecoverNativeReplay).performClick() }
        onView(withId(android.R.id.button1)).inRoot(isDialog()).perform(object : ViewAction {
            override fun getConstraints(): Matcher<View> = isDisplayed()
            override fun getDescription() = "Confirm recovery using disposable test key material"
            override fun perform(controller: UiController, view: View) {
                val input = findInput(view.rootView) ?: error("Recovery input missing")
                input.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                if (bytes != null) ReplayPortableKey.fromBytes(bytes).getOrThrow().use { key ->
                    input.setText(key.encodeBase64Url())
                }
                view.performClick()
                controller.loopMainThreadUntilIdle()
            }
        })
    }

    private fun findInput(view: View): EditText? {
        if (view is EditText) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) findInput(view.getChildAt(index))?.let { return it }
        return null
    }
    private fun await(timeout: Long = 15_000, condition: () -> Boolean) {
        val until = SystemClock.uptimeMillis() + timeout
        while (SystemClock.uptimeMillis() < until) {
            var ready = false
            InstrumentationRegistry.getInstrumentation().runOnMainSync { ready = condition() }
            if (ready) return
            Thread.sleep(50)
        }
        fail("Native encrypted force-stop phase timed out")
    }
}
