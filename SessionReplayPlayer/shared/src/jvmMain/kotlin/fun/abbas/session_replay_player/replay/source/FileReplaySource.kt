package `fun`.abbas.session_replay_player.replay.source

import `fun`.abbas.session_replay_player.replay.decoder.JsonReplayDecoder
import `fun`.abbas.session_replay_player.replay.decoder.ReplayDecodeError
import java.io.File

fun ReplaySource.Companion.fromFile(
    file: File,
    maxFileBytes: Long = JsonReplayDecoder.DEFAULT_MAX_FILE_BYTES,
): ReplaySource =
    ReplaySource {
        val length = file.length()
        if (length > maxFileBytes) {
            throw ReplayDecodeError.LimitExceeded(
                "file size $length exceeds maxFileBytes=$maxFileBytes",
            )
        }
        file.readText(Charsets.UTF_8)
    }

fun ReplaySource.Companion.fromPath(
    path: String,
    maxFileBytes: Long = JsonReplayDecoder.DEFAULT_MAX_FILE_BYTES,
): ReplaySource =
    fromFile(File(path), maxFileBytes)
