package `fun`.abbas.replay.recorder

import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import `fun`.abbas.replay.LegacyDetailActivity as DetailActivity
import `fun`.abbas.replay.LegacyMainActivity as MainActivity
import `fun`.abbas.replay.R
import `fun`.abbas.replay.recorder.api.PendingReplayRecoveryResult
import `fun`.abbas.replay.recorder.api.RecorderState
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.api.ReplayStartResult
import `fun`.abbas.replay.recorder.api.ReplayStopResult
import `fun`.abbas.replay.recorder.api.SessionReplay
import `fun`.abbas.replay.recorder.api.SessionReplayConfig
import `fun`.abbas.replay.recorder.writer.ReplayFileIntegrityChecker
import `fun`.abbas.replay.recorder.writer.ReplayJson
import `fun`.abbas.replay.recorder.writer.ReplayWriterValidator
import `fun`.abbas.replay.recorder.writer.model.FullSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayDocument
import `fun`.abbas.replay.recorder.writer.model.ReplayEvent
import `fun`.abbas.replay.recorder.writer.model.ReplayHeader
import `fun`.abbas.replay.recorder.writer.model.ReplayNode
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * M1 facade coverage: Activity recreate and Main → Detail navigation while recording
 * via public [SessionReplay].
 */
@RunWith(AndroidJUnit4::class)
class SessionReplayLifecycleInstrumentedTest {

    @Test
    fun recreateWhileRecording_keepsRecordingAndProducesValidReplay() {
        val outputRef = AtomicReference<ReplayOutput>()

        SessionReplayTestSupport.install(
            SessionReplayConfig(
                sampleIntervalMs = 100L,
                fullSnapshotIntervalMs = 400L,
                minFreeDiskBytes = 1L,
                queueCapacity = 16,
            ),
        )
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val dir = File(activity.cacheDir, "lifecycle-recreate").also {
                        SessionReplayTestSupport.cleanDir(it)
                    }
                    outputRef.set(ReplayOutput(dir, "recreate.replay"))
                    SessionReplay.setScreen("MainActivity")
                }

                assertTrue(startSessionReplayBlocking(outputRef.get()) is ReplayStartResult.Success)
                SessionReplayTestSupport.waitForState(RecorderState.Recording)

                scenario.recreate()

                scenario.onActivity {
                    SessionReplay.setScreen("MainActivity")
                }
                SessionReplayTestSupport.waitUntil(5_000L, "recording after recreate") {
                    val state = SessionReplay.state()
                    state == RecorderState.Recording || state == RecorderState.Paused
                }
                SessionReplayTestSupport.waitForState(RecorderState.Recording)

                val stop = SessionReplayTestSupport.stopBlocking()
                assertTrue(stop is ReplayStopResult.Success)
                val file = (stop as ReplayStopResult.Success).file
                assertTrue(file.file.exists() && file.frameCount >= 1)
                val document = decodeAndValidate(file.file)
                assertTrue(
                    "expected MainActivity Full Snapshot after recreate",
                    document.frames.filterIsInstance<FullSnapshotFrame>()
                        .any { it.screenId == "MainActivity" },
                )
                assertTrue(
                    "expected activityChanged after recreate reattach",
                    document.events.count { it.type == "activityChanged" } >= 1,
                )
            }
        } finally {
            SessionReplayTestSupport.restoreDemo()
        }
    }

    @Test
    fun backgroundWhileRecording_doesNotCrash_andPendingTempRecovers() {
        val outputRef = AtomicReference<ReplayOutput>()
        val pendingRef = AtomicReference<ReplayOutput>()

        SessionReplayTestSupport.install(
            SessionReplayConfig(
                sampleIntervalMs = 100L,
                fullSnapshotIntervalMs = 400L,
                minFreeDiskBytes = 1L,
                queueCapacity = 16,
                maxFileBytes = 1024 * 1024L,
            ),
        )
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val dir = File(activity.cacheDir, "lifecycle-background").also {
                        SessionReplayTestSupport.cleanDir(it)
                    }
                    outputRef.set(ReplayOutput(dir, "live.replay"))
                    val pending = ReplayOutput(dir, "crash-pending.replay")
                    pending.tempFile.writeText(
                        ReplayJson.format.encodeToString(
                            ReplayDocument.serializer(),
                            minimalRecoverableDocument(),
                        ),
                    )
                    pendingRef.set(pending)
                    SessionReplay.setScreen("MainActivity")
                }

                assertTrue(startSessionReplayBlocking(outputRef.get()) is ReplayStartResult.Success)
                SessionReplayTestSupport.waitForState(RecorderState.Recording)

                // Activity stop / background must not tear down the recorder.
                scenario.moveToState(Lifecycle.State.CREATED)
                SessionReplayTestSupport.waitUntil(5_000L, "still recording while backgrounded") {
                    val state = SessionReplay.state()
                    state == RecorderState.Recording || state == RecorderState.Paused
                }

                val recoverLatch = CountDownLatch(1)
                val recoverRef = AtomicReference<List<PendingReplayRecoveryResult>>()
                SessionReplay.scheduleRecoverPending(outputRef.get().directory) { results ->
                    recoverRef.set(results)
                    recoverLatch.countDown()
                }
                assertTrue(recoverLatch.await(15, TimeUnit.SECONDS))
                assertTrue(
                    recoverRef.get().any { it is PendingReplayRecoveryResult.Recovered },
                )
                assertTrue(pendingRef.get().finalFile.exists())
                assertFalse(pendingRef.get().tempFile.exists())
                assertTrue(
                    ReplayFileIntegrityChecker(1024 * 1024L)
                        .check(pendingRef.get().finalFile)
                        .isSuccess,
                )

                scenario.moveToState(Lifecycle.State.RESUMED)
                SessionReplayTestSupport.waitForState(RecorderState.Recording)

                val stop = SessionReplayTestSupport.stopBlocking()
                assertTrue(stop is ReplayStopResult.Success)
                val live = (stop as ReplayStopResult.Success).file.file
                assertTrue(live.exists())
                assertTrue(ReplayFileIntegrityChecker(1024 * 1024L).check(live).isSuccess)
            }
        } finally {
            SessionReplayTestSupport.restoreDemo()
        }
    }

    @Test
    fun crossPageNavigation_whileRecording_capturesDetailScreen() {
        val outputRef = AtomicReference<ReplayOutput>()

        SessionReplayTestSupport.install(
            SessionReplayConfig(
                sampleIntervalMs = 100L,
                fullSnapshotIntervalMs = 400L,
                minFreeDiskBytes = 1L,
                queueCapacity = 16,
            ),
        )
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                it.onActivity { activity ->
                    val dir = File(activity.cacheDir, "lifecycle-cross-page").also { d ->
                        SessionReplayTestSupport.cleanDir(d)
                    }
                    outputRef.set(ReplayOutput(dir, "cross-page.replay"))
                    SessionReplay.setScreen("MainActivity")
                }

                assertTrue(startSessionReplayBlocking(outputRef.get()) is ReplayStartResult.Success)
                SessionReplayTestSupport.waitForState(RecorderState.Recording)

                onView(withId(R.id.btnOpenDetail)).perform(click())
                onView(withText(DetailActivity.TITLE)).check(matches(isDisplayed()))
                SessionReplayTestSupport.waitForState(RecorderState.Recording)

                onView(withId(R.id.btnBackHome)).perform(click())
                onView(withId(R.id.btnOpenDetail)).check(matches(isDisplayed()))
                SessionReplayTestSupport.waitForState(RecorderState.Recording)

                val stop = SessionReplayTestSupport.stopBlocking()
                assertTrue(stop is ReplayStopResult.Success)
                val file = (stop as ReplayStopResult.Success).file
                assertTrue(file.file.exists() && file.frameCount >= 1)
                val document = decodeAndValidate(file.file)

                assertTrue(
                    "expected Full Snapshot with screenId=DetailActivity",
                    document.frames.filterIsInstance<FullSnapshotFrame>()
                        .any { it.screenId == "DetailActivity" },
                )
                assertTrue(
                    "expected navigation events referencing DetailActivity",
                    hasDetailNavigationMarker(document),
                )
            }
        } finally {
            SessionReplayTestSupport.restoreDemo()
        }
    }

    private fun decodeAndValidate(file: File): ReplayDocument {
        val document = ReplayJson.format.decodeFromString(
            ReplayDocument.serializer(),
            file.readText(Charsets.UTF_8),
        )
        assertTrue(ReplayWriterValidator.validate(document) == null)
        return document
    }

    private fun minimalRecoverableDocument(): ReplayDocument = ReplayDocument(
        format = "android-session-replay",
        version = 1,
        header = ReplayHeader(1, 1080, 2400, 3.0, "portrait", "0.1.0"),
        frames = listOf(
            FullSnapshotFrame(
                timestampMs = 0,
                nodes = listOf(
                    ReplayNode(
                        id = 1,
                        type = "container",
                        left = 0.0,
                        top = 0.0,
                        right = 10.0,
                        bottom = 10.0,
                        visibility = "visible",
                        alpha = 1.0,
                    ),
                ),
            ),
        ),
        events = listOf(ReplayEvent(type = "recordingStarted", timestampMs = 0)),
    )

    private fun hasDetailNavigationMarker(document: ReplayDocument): Boolean {
        for (event in document.events) {
            val payload = event.payload as? JsonObject ?: continue
            when (event.type) {
                "windowChanged" -> {
                    val screenId = payload["screenId"]?.jsonPrimitive?.contentOrNull
                    if (screenId == "DetailActivity") return true
                }
                "activityChanged" -> {
                    val activity = payload["activity"]?.jsonPrimitive?.contentOrNull
                    if (activity?.endsWith(".DetailActivity") == true) return true
                }
            }
        }
        return false
    }
}
