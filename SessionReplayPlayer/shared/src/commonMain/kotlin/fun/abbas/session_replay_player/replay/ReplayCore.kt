package `fun`.abbas.session_replay_player.replay

import `fun`.abbas.session_replay_player.replay.decoder.JsonReplayDecoder
import `fun`.abbas.session_replay_player.replay.decoder.ReplayDecodeError
import `fun`.abbas.session_replay_player.replay.model.ReplayDocument
import `fun`.abbas.session_replay_player.replay.source.ReplaySource
import `fun`.abbas.session_replay_player.replay.timeline.FullSnapshotTimeline

/**
 * Shared entry points for player UI / platform hosts.
 *
 * File IO should happen off the main thread (e.g. Dispatchers.IO) before or while
 * calling [decode]/[timelineOf] with a [ReplaySource].
 */
object ReplayCore {
    private val decoder = JsonReplayDecoder()

    fun decode(json: String) = decoder.decode(json)

    fun decode(source: ReplaySource) = decoder.decode(source)

    fun timelineOf(json: String): Result<FullSnapshotTimeline> =
        decode(json).fold(
            onSuccess = FullSnapshotTimeline::create,
            onFailure = { Result.failure(it) },
        )

    fun timelineOf(source: ReplaySource): Result<FullSnapshotTimeline> =
        decode(source).fold(
            onSuccess = FullSnapshotTimeline::create,
            onFailure = { Result.failure(it) },
        )

    fun timelineOf(document: ReplayDocument): Result<FullSnapshotTimeline> =
        FullSnapshotTimeline.create(document)

    fun mapErrorMessage(error: Throwable): String = when (error) {
        is ReplayDecodeError.InvalidJson -> "Invalid replay JSON"
        is ReplayDecodeError.InvalidProtobuf -> "Invalid protobuf replay"
        is ReplayDecodeError.UnsupportedFormat -> "Unsupported replay format: ${error.format}"
        is ReplayDecodeError.UnsupportedVersion -> "Unsupported replay version: ${error.version}"
        is ReplayDecodeError.InvalidHeader -> "Invalid replay header: ${error.reason}"
        is ReplayDecodeError.InvalidFrame -> "Invalid replay frame ${error.index}: ${error.reason}"
        is ReplayDecodeError.DiffApplyError ->
            "Diff frame ${error.frameIndex} operation ${error.operationIndex}: ${error.reason}"
        is ReplayDecodeError.NoFullSnapshot -> "Replay has no Full Snapshot"
        is ReplayDecodeError.LimitExceeded -> "Replay limit exceeded: ${error.reason}"
        else -> error.message ?: "Unknown replay error"
    }
}
