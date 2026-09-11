package `fun`.abbas.replay.recorder.api

import java.util.UUID

/**
 * Per-recording session metadata. Does not replace capture window identity.
 */
data class ReplaySession(
    val sessionId: String = UUID.randomUUID().toString(),
    val screenName: String? = null,
    val fileName: String = "session.replay",
)
