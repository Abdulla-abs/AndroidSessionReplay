package `fun`.abbas.replay.recorder

import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import `fun`.abbas.replay.LegacyMainActivity as MainActivity
import `fun`.abbas.replay.R
import `fun`.abbas.replay.recorder.api.RecorderState
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.api.ReplayPrivacy
import `fun`.abbas.replay.recorder.api.ReplayPrivacyMode
import `fun`.abbas.replay.recorder.api.ReplayStartResult
import `fun`.abbas.replay.recorder.api.ReplayStopResult
import `fun`.abbas.replay.recorder.api.SessionReplay
import `fun`.abbas.replay.recorder.api.SessionReplayConfig
import `fun`.abbas.replay.recorder.capture.PrivacySanitizer
import `fun`.abbas.replay.recorder.capture.ViewIdentityMap
import `fun`.abbas.replay.recorder.capture.ViewTreeCapture
import `fun`.abbas.replay.recorder.capture.ViewTreeSignature
import `fun`.abbas.replay.recorder.writer.ReplayWriterValidator
import `fun`.abbas.replay.recorder.writer.ReplayJson
import `fun`.abbas.replay.recorder.writer.model.FullSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class ReplayPrivacyInstrumentedTest {

    @Test
    fun capture_masksDefaults_inheritsMask_honorsUnmask_andBlocksWithPlaceholder() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val root = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = ViewGroup.LayoutParams(1080, 2000)
                }

                val accountCard = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = ViewGroup.LayoutParams(1000, 400)
                }
                ReplayPrivacy.set(accountCard, ReplayPrivacyMode.Mask)

                val accountName = TextView(activity).apply {
                    text = "SECRET_ACCOUNT_NAME"
                    layoutParams = ViewGroup.LayoutParams(900, 80)
                }
                val publicAlias = TextView(activity).apply {
                    text = "PublicAlias"
                    layoutParams = ViewGroup.LayoutParams(900, 80)
                }
                ReplayPrivacy.set(publicAlias, ReplayPrivacyMode.Unmask)

                val password = EditText(activity).apply {
                    inputType =
                        android.text.InputType.TYPE_CLASS_TEXT or
                            android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                    setText("SECRET_PASSWORD_7A22")
                    layoutParams = ViewGroup.LayoutParams(900, 80)
                }
                ReplayPrivacy.set(password, ReplayPrivacyMode.Unmask)

                accountCard.addView(accountName)
                accountCard.addView(publicAlias)
                accountCard.addView(password)

                val blocked = FrameLayout(activity).apply {
                    layoutParams = ViewGroup.LayoutParams(1000, 300)
                    setBackgroundColor(0xFFCC0000.toInt())
                }
                ReplayPrivacy.set(blocked, ReplayPrivacyMode.Block)
                val blockedChild = TextView(activity).apply {
                    text = "SECRET_BLOCKED_CHILD_4C18"
                    layoutParams = ViewGroup.LayoutParams(800, 100)
                }
                blocked.addView(blockedChild)

                val plainEdit = EditText(activity).apply {
                    setText("SECRET_EDIT_TEXT_9F31")
                    layoutParams = ViewGroup.LayoutParams(900, 80)
                }

                // Business tag must not affect privacy.
                plainEdit.tag = "unmask"

                root.addView(accountCard)
                root.addView(blocked)
                root.addView(plainEdit)

                // Attach for location/measure
                activity.findViewById<ViewGroup>(android.R.id.content).addView(
                    root,
                    ViewGroup.LayoutParams(1080, 2000),
                )
                root.measure(
                    View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.EXACTLY),
                )
                root.layout(0, 0, 1080, 2000)

                val privacy = PrivacySanitizer()
                val capture = ViewTreeCapture(ViewIdentityMap(), privacy)
                val tree = capture.capture(root)

                val texts = tree.nodes.mapNotNull { it.text }
                assertFalse(texts.any { it.contains("SECRET_") })
                assertTrue(texts.contains("••••"))
                assertTrue(texts.contains("PublicAlias"))

                val blockedNode = tree.nodes.single { it.type == PrivacySanitizer.BLOCKED_TYPE }
                assertNull(blockedNode.text)
                assertNull(blockedNode.resourceId)
                assertNull(blockedNode.backgroundColorArgb)
                assertTrue(blockedNode.children.isEmpty())
                assertTrue(blockedNode.right > blockedNode.left)
                assertTrue(blockedNode.bottom > blockedNode.top)
                assertFalse(tree.nodes.any { it.text == "SECRET_BLOCKED_CHILD_4C18" })

                val editNodes = tree.nodes.filter { it.type == "editText" }
                assertTrue(editNodes.any { it.text == null })
                assertTrue(editNodes.any { it.text == "••••" })

                // clear restores inheritance (Mask from parent)
                ReplayPrivacy.clear(publicAlias)
                val afterClear = capture.capture(root)
                assertFalse(afterClear.nodes.any { it.text == "PublicAlias" })

                // Mode change alters signature
                val sigBefore = ViewTreeSignature.compute(root, privacy)
                ReplayPrivacy.set(accountCard, ReplayPrivacyMode.Unmask)
                val sigAfter = ViewTreeSignature.compute(root, privacy)
                assertNotEquals(sigBefore, sigAfter)

                // Privacy APIs must not mutate live View content
                assertEquals("SECRET_EDIT_TEXT_9F31", plainEdit.text.toString())
                assertEquals(View.VISIBLE, blocked.visibility)
            }
        }
    }

    @Test
    fun recording_privacyModes_produceSafeReplayFile() {
        val outputRef = AtomicReference<ReplayOutput>()
        val stopResult = AtomicReference<ReplayStopResult>()
        val latch = CountDownLatch(1)

        SessionReplayTestSupport.install(
            SessionReplayConfig(
                sampleIntervalMs = 100L,
                fullSnapshotIntervalMs = 400L,
                queueCapacity = 16,
                minFreeDiskBytes = 1L,
            ),
        )
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val dir = File(activity.cacheDir, "privacy-instrumented").also {
                        SessionReplayTestSupport.cleanDir(it)
                    }
                    outputRef.set(ReplayOutput(dir, "privacy-controls.replay"))
                }

                assertTrue(
                    startSessionReplayBlocking(outputRef.get()) is ReplayStartResult.Success,
                )

                scenario.onActivity { activity ->
                    activity.findViewById<EditText>(R.id.plainInput)
                        .setText("SECRET_EDIT_TEXT_9F31")
                    activity.findViewById<EditText>(R.id.passwordInput)
                        .setText("SECRET_PASSWORD_7A22")
                    activity.findViewById<TextView>(R.id.privacyBlockedChild)
                        .text = "SECRET_BLOCKED_CHILD_4C18"
                }

                Thread.sleep(700)

                scenario.onActivity {
                    assertEquals(RecorderState.Recording, SessionReplay.state())
                    SessionReplay.stop { result ->
                        stopResult.set(result)
                        latch.countDown()
                    }
                }
                assertTrue(latch.await(15, TimeUnit.SECONDS))
                assertTrue(stopResult.get() is ReplayStopResult.Success)

                val replayFile = outputRef.get().finalFile
                assertTrue(replayFile.exists() && replayFile.length() > 0L)
                val raw = replayFile.readText(Charsets.UTF_8)
                assertFalse(raw.contains("SECRET_EDIT_TEXT_9F31"))
                assertFalse(raw.contains("SECRET_PASSWORD_7A22"))
                assertFalse(raw.contains("SECRET_BLOCKED_CHILD_4C18"))
                assertFalse(raw.contains("BlockedChildSecret"))
                assertFalse(raw.contains("MaskedAccountName"))

                val document = ReplayJson.format.decodeFromString(
                    ReplayDocument.serializer(),
                    raw,
                )
                assertNull(ReplayWriterValidator.validate(document))
                val hasBlocked = document.frames
                    .filterIsInstance<FullSnapshotFrame>()
                    .any { frame -> frame.nodes.any { it.type == "blocked" } }
                assertTrue("expected blocked placeholder node", hasBlocked)
                val hasPlaceholder = document.frames
                    .filterIsInstance<FullSnapshotFrame>()
                    .any { frame -> frame.nodes.any { it.text == "••••" } }
                assertTrue(hasPlaceholder)
                assertNotNull(document)
            }
        } finally {
            SessionReplayTestSupport.restoreDemo()
        }
    }
}
