package `fun`.abbas.session_replay_player.replay.source

/**
 * Provides replay file content as text.
 *
 * This API is synchronous. Platform hosts / ViewModels must read large files on a
 * background dispatcher (e.g. Dispatchers.IO) before decoding on the player pipeline.
 */
fun interface ReplaySource {
    fun readText(): String

    companion object {
        fun fromText(text: String): ReplaySource = ReplaySource { text }
    }
}
