package `fun`.abbas.replay.recorder.capture.compose

/**
 * Validates application-provided Compose capture keys.
 * Keys must be session-stable structural ids — never usernames, phones, orders, input, or URLs.
 */
object ReplayComposeKeys {
    private const val MAX_LENGTH = 128

    fun isSafe(key: String): Boolean {
        if (key.isEmpty() || key.length > MAX_LENGTH) return false
        if (key.any { it.isISOControl() || it.isWhitespace() }) return false
        val lower = key.lowercase()
        if (lower.startsWith("http://") || lower.startsWith("https://")) return false
        if (key.contains('@')) return false
        return true
    }

    fun itemKey(listKey: String, stableId: String): String = "$listKey/item/$stableId"
}
