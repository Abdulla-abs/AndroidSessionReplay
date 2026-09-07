package `fun`.abbas.session_replay_player.replay.decoder

import `fun`.abbas.session_replay_player.replay.model.ReplayDocument
import `fun`.abbas.session_replay_player.replay.source.ReplaySource

interface ReplayDecoder {
    fun decode(json: String): Result<ReplayDocument>

    fun decode(source: ReplaySource): Result<ReplayDocument> =
        try {
            decode(source.readText())
        } catch (error: ReplayDecodeError) {
            Result.failure(error)
        }
}
