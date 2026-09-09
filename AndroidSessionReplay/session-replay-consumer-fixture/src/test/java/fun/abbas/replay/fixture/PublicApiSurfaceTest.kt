package `fun`.abbas.replay.fixture

import `fun`.abbas.replay.recorder.api.ReplaySession
import `fun`.abbas.replay.recorder.api.SessionReplayConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Compile-time / unit smoke that the fixture only needs the public API types.
 * Intentionally does not import DefaultReplayRecorder.
 */
class PublicApiSurfaceTest {
    @Test
    fun sessionReplayConfig_defaultsAreValid() {
        val config = SessionReplayConfig()
        assertTrue(config.sampleIntervalMs > 0)
        assertEquals("0.1.0", config.recorderVersion)
    }

    @Test
    fun replaySession_acceptsStableScreenName() {
        val session = ReplaySession(screenName = "FixtureMain", fileName = "a.replay")
        assertEquals("FixtureMain", session.screenName)
        assertEquals("a.replay", session.fileName)
    }

    @Test
    fun composeModifierJvmFacade_isPresentOnClasspath() {
        // Must match session-replay-core/consumer-rules.pro keep target.
        assertNotNull(
            Class.forName("fun.abbas.replay.recorder.api.ReplayComposeModifiersKt"),
        )
    }
}
