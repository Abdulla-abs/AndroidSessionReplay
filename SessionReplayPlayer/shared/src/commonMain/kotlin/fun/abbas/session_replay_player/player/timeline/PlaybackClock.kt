package `fun`.abbas.session_replay_player.player.timeline

import `fun`.abbas.session_replay_player.player.model.PlayerSettings

/**
 * Advances playback position from wall-clock elapsed time and speed.
 * Does not parse or seek replay frames — callers map position via the timeline.
 */
class PlaybackClock(
    durationMs: Long = 0L,
    initialSpeed: Float = PlayerSettings.DEFAULT_SPEED,
) {
    var durationMs: Long = durationMs.coerceAtLeast(0L)
        private set

    var positionMs: Long = 0L
        private set

    var isPlaying: Boolean = false
        private set

    var isSeeking: Boolean = false
        private set

    var speed: Float = sanitizeSpeed(initialSpeed)
        private set

    private var lastTickRealtimeMs: Long? = null

    fun reset(durationMs: Long, positionMs: Long = 0L) {
        this.durationMs = durationMs.coerceAtLeast(0L)
        this.positionMs = positionMs.coerceIn(0L, this.durationMs)
        isPlaying = false
        isSeeking = false
        lastTickRealtimeMs = null
    }

    fun play(nowRealtimeMs: Long) {
        if (durationMs <= 0L) {
            positionMs = 0L
            isPlaying = false
            lastTickRealtimeMs = null
            return
        }
        if (positionMs >= durationMs) {
            positionMs = 0L
        }
        isPlaying = true
        lastTickRealtimeMs = nowRealtimeMs
    }

    fun pause() {
        isPlaying = false
        lastTickRealtimeMs = null
    }

    fun stop() {
        isPlaying = false
        isSeeking = false
        positionMs = 0L
        lastTickRealtimeMs = null
    }

    fun beginSeek() {
        isSeeking = true
        lastTickRealtimeMs = null
    }

    fun endSeek(nowRealtimeMs: Long) {
        isSeeking = false
        if (isPlaying) {
            lastTickRealtimeMs = nowRealtimeMs
        }
    }

    fun seekTo(positionMs: Long) {
        this.positionMs = positionMs.coerceIn(0L, durationMs)
        if (this.positionMs < durationMs && isPlaying && !isSeeking) {
            // Keep playing from the new position; realtime anchor refreshed on next tick.
        }
        if (this.positionMs >= durationMs) {
            isPlaying = false
            lastTickRealtimeMs = null
        }
    }

    fun setSpeed(speed: Float) {
        this.speed = sanitizeSpeed(speed)
    }

    /**
     * Advance position using realtime elapsed since the previous tick.
     * Speed scales elapsed wall time; frames are not skipped artificially.
     */
    fun tick(nowRealtimeMs: Long): TickResult {
        if (!isPlaying || isSeeking) {
            return TickResult(positionMs = positionMs, completed = positionMs >= durationMs && durationMs > 0)
        }
        val last = lastTickRealtimeMs
        if (last == null) {
            lastTickRealtimeMs = nowRealtimeMs
            return TickResult(positionMs = positionMs, completed = false)
        }
        val elapsedRealtime = (nowRealtimeMs - last).coerceAtLeast(0L)
        lastTickRealtimeMs = nowRealtimeMs
        val delta = (elapsedRealtime * speed).toLong()
        val next = (positionMs + delta).coerceIn(0L, durationMs)
        positionMs = next
        if (positionMs >= durationMs) {
            isPlaying = false
            lastTickRealtimeMs = null
            return TickResult(positionMs = positionMs, completed = true)
        }
        return TickResult(positionMs = positionMs, completed = false)
    }

    data class TickResult(
        val positionMs: Long,
        val completed: Boolean,
    )

    private companion object {
        fun sanitizeSpeed(speed: Float): Float {
            if (!speed.isFinite() || speed <= 0f) return PlayerSettings.DEFAULT_SPEED
            return PlayerSettings.playbackSpeeds.minBy { kotlin.math.abs(it - speed) }
        }
    }
}
