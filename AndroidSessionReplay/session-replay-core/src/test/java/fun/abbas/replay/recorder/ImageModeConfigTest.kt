package `fun`.abbas.replay.recorder

import `fun`.abbas.replay.recorder.api.ReplayImageMode
import `fun`.abbas.replay.recorder.api.ReplayRecorderConfig
import `fun`.abbas.replay.recorder.api.SessionReplayConfig
import org.junit.Assert.assertEquals
import org.junit.Test

class ImageModeConfigTest {
    @Test fun defaultsAndLegacySwitch() {
        assertEquals(ReplayImageMode.OFF, ReplayRecorderConfig().effectiveImageMode)
        assertEquals(ReplayImageMode.OFF, SessionReplayConfig().toRecorderConfig().effectiveImageMode)
        assertEquals(ReplayImageMode.CAPTURE, ReplayRecorderConfig(imageCaptureEnabled = true).effectiveImageMode)
        assertEquals(ReplayImageMode.CAPTURE,
            SessionReplayConfig(imageCaptureEnabled = true).toRecorderConfig().effectiveImageMode)
    }

    @Test fun explicitModesOverrideLegacyAndSurviveConversion() {
        for (mode in ReplayImageMode.entries) {
            for (legacy in listOf(false, true)) {
                assertEquals(mode, ReplayRecorderConfig(imageCaptureEnabled = legacy, imageMode = mode).effectiveImageMode)
                assertEquals(mode, SessionReplayConfig(imageCaptureEnabled = legacy, imageMode = mode)
                    .toRecorderConfig().effectiveImageMode)
            }
        }
        val legacy = SessionReplayConfig(imageCaptureEnabled = true)
        assertEquals(ReplayImageMode.OFF, legacy.copy(imageCaptureEnabled = false).effectiveImageMode)
    }
}
