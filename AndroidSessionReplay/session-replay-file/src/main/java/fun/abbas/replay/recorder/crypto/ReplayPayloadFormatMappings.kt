package `fun`.abbas.replay.recorder.crypto

import `fun`.abbas.replay.protocol.ReplayPayloadFormat
import `fun`.abbas.replay.recorder.api.ReplayEncoding

/** Maps public [ReplayEncoding] to envelope [ReplayPayloadFormat]. */
fun ReplayPayloadFormat.Companion.fromEncoding(encoding: ReplayEncoding): ReplayPayloadFormat =
    when (encoding) {
        ReplayEncoding.JSON_V1 -> ReplayPayloadFormat.JSON_V1
        ReplayEncoding.PROTOBUF_V1 -> ReplayPayloadFormat.PROTOBUF_V1
        ReplayEncoding.VISUAL_V2 -> error("VISUAL_V2 supports plaintext output only")
    }

fun ReplayPayloadFormat.toEncoding(): ReplayEncoding = when (this) {
    ReplayPayloadFormat.JSON_V1 -> ReplayEncoding.JSON_V1
    ReplayPayloadFormat.PROTOBUF_V1 -> ReplayEncoding.PROTOBUF_V1
}
