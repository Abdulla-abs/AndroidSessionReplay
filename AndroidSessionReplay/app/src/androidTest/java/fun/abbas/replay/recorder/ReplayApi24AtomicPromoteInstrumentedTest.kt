package `fun`.abbas.replay.recorder

import android.os.Build
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import `fun`.abbas.replay.LegacyMainActivity as MainActivity
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.api.SessionReplayConfig
import `fun`.abbas.replay.recorder.writer.AtomicFileMoves
import `fun`.abbas.replay.recorder.writer.AtomicReplayFileWriter
import `fun`.abbas.replay.recorder.writer.PendingReplayRecovery
import `fun`.abbas.replay.recorder.writer.PendingReplayResult
import `fun`.abbas.replay.recorder.writer.ReplayFileIntegrityChecker
import `fun`.abbas.replay.recorder.writer.ReplayJson
import `fun`.abbas.replay.recorder.writer.model.FullSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayDocument
import `fun`.abbas.replay.recorder.writer.model.ReplayEvent
import `fun`.abbas.replay.recorder.writer.model.ReplayHeader
import `fun`.abbas.replay.recorder.writer.model.ReplayNode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Exercises plaintext recovery + atomic promote on API 24–25 ART (`Os.rename` / link paths).
 *
 * Skipped on API 26+ (current lab device is API 28). Host JVM covers the NIO backend.
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(maxSdkVersion = Build.VERSION_CODES.N_MR1)
class ReplayApi24AtomicPromoteInstrumentedTest {

    @Test
    fun plaintextRecoveryAndAtomicReplace_onApi24Or25() {
        SessionReplayTestSupport.install(
            SessionReplayConfig(maxFileBytes = 1024 * 1024L, minFreeDiskBytes = 1L),
        )
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val dir = File(activity.cacheDir, "api24-plain-promote").also {
                        SessionReplayTestSupport.cleanDir(it)
                    }
                    val output = ReplayOutput(dir, "api24.replay")
                    output.tempFile.writeText(
                        ReplayJson.format.encodeToString(
                            ReplayDocument.serializer(),
                            minimalDocument(),
                        ),
                    )
                    assertTrue(output.tempFile.exists())
                    assertFalse(output.finalFile.exists())

                    AtomicFileMoves.replace(output.tempFile, output.finalFile)
                    assertTrue(output.finalFile.exists())
                    assertFalse(output.tempFile.exists())
                    assertTrue(
                        ReplayFileIntegrityChecker(1024 * 1024L).check(output.finalFile).isSuccess,
                    )

                    // Second session: corrupt final + valid temp → recovery promote via Os.rename.
                    output.finalFile.writeText("{not-json")
                    output.tempFile.writeText(
                        ReplayJson.format.encodeToString(
                            ReplayDocument.serializer(),
                            minimalDocument(),
                        ),
                    )
                    val results = PendingReplayRecovery(ReplayFileIntegrityChecker(1024 * 1024L))
                        .recover(dir)
                    assertTrue(results.single() is PendingReplayResult.Recovered)
                    assertTrue(output.finalFile.exists())
                    assertFalse(output.tempFile.exists())

                    val staged = File(dir, "staged.replay.tmp")
                    staged.writeText(
                        ReplayJson.format.encodeToString(
                            ReplayDocument.serializer(),
                            minimalDocument(),
                        ),
                    )
                    val promote = AtomicReplayFileWriter(1024 * 1024L)
                        .promoteStagedJson(staged, ReplayOutput(dir, "staged.replay"))
                    assertTrue(promote.isSuccess)
                    assertTrue(File(dir, "staged.replay").exists())
                    assertFalse(staged.exists())
                }
            }
        } finally {
            SessionReplayTestSupport.restoreDemo()
        }
    }

    private fun minimalDocument(): ReplayDocument = ReplayDocument(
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
}
