package `fun`.abbas.session_replay_player.player.model

object PlayerSettings {
    val playbackSpeeds: List<Float> = listOf(0.25f, 0.5f, 1f, 2f, 4f)

    const val DEFAULT_SPEED: Float = 1f

    /** Events shown in overlay when within [positionMs - EVENT_LOOKBACK_MS, positionMs]. */
    const val EVENT_LOOKBACK_MS: Long = 800L

    /** ~30 FPS wall-clock tick; position still advances from realtime * speed. */
    const val PLAYBACK_TICK_MS: Long = 33L
}
