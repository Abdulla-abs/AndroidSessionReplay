package `fun`.abbas.session_replay_player.player.timeline

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaybackClockTest {

    @Test
    fun advancesByElapsedRealtimeTimesSpeed() {
        val clock = PlaybackClock(durationMs = 10_000)
        clock.play(nowRealtimeMs = 0)
        val tick = clock.tick(nowRealtimeMs = 100)
        assertEquals(100, tick.positionMs)
        assertFalse(tick.completed)
    }

    @Test
    fun speedScalesElapsedRealtime() {
        val clock = PlaybackClock(durationMs = 10_000)
        clock.setSpeed(2f)
        clock.play(nowRealtimeMs = 0)
        val tick = clock.tick(nowRealtimeMs = 100)
        assertEquals(200, tick.positionMs)
    }

    @Test
    fun pauseStopsAdvancement() {
        val clock = PlaybackClock(durationMs = 10_000)
        clock.play(0)
        clock.tick(50)
        clock.pause()
        val afterPause = clock.tick(200)
        assertEquals(50, afterPause.positionMs)
        assertFalse(clock.isPlaying)
    }

    @Test
    fun positionClampedToDurationAndCompletes() {
        val clock = PlaybackClock(durationMs = 100)
        clock.play(0)
        val tick = clock.tick(500)
        assertEquals(100, tick.positionMs)
        assertTrue(tick.completed)
        assertFalse(clock.isPlaying)
    }

    @Test
    fun seekClampsBelowZeroAndAboveDuration() {
        val clock = PlaybackClock(durationMs = 1000)
        clock.seekTo(-50)
        assertEquals(0, clock.positionMs)
        clock.seekTo(5000)
        assertEquals(1000, clock.positionMs)
    }

    @Test
    fun seekingFreezesAutoAdvance() {
        val clock = PlaybackClock(durationMs = 10_000)
        clock.play(0)
        clock.beginSeek()
        clock.seekTo(250)
        val tick = clock.tick(1000)
        assertEquals(250, tick.positionMs)
        clock.endSeek(1000)
        val resumed = clock.tick(1100)
        assertEquals(350, resumed.positionMs)
    }

    @Test
    fun stopResetsToZero() {
        val clock = PlaybackClock(durationMs = 1000)
        clock.play(0)
        clock.tick(200)
        clock.stop()
        assertEquals(0, clock.positionMs)
        assertFalse(clock.isPlaying)
    }

    @Test
    fun quarterSpeedUsesRealtimeScaling() {
        val clock = PlaybackClock(durationMs = 10_000)
        clock.setSpeed(0.25f)
        clock.play(0)
        assertEquals(25, clock.tick(100).positionMs)
    }
}
