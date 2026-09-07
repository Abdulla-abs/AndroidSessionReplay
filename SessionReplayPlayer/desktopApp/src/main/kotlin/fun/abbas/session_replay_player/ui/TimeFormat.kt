package `fun`.abbas.session_replay_player.ui

fun formatReplayTime(positionMs: Long): String {
    val clamped = positionMs.coerceAtLeast(0L)
    val totalMillis = clamped
    val minutes = totalMillis / 60_000
    val seconds = (totalMillis % 60_000) / 1_000
    val millis = totalMillis % 1_000
    return if (minutes > 0 || totalMillis >= 60_000) {
        "%02d:%02d.%03d".format(minutes, seconds, millis)
    } else {
        "%02d:%02d.%03d".format(0, seconds, millis)
    }
}
