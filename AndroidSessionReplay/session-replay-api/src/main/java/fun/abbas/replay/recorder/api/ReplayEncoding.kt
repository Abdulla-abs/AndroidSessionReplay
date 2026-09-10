package `fun`.abbas.replay.recorder.api

/**
 * On-disk encoding for a recording session.
 * Default remains [JSON_V1] so existing Players and scripts keep working.
 */
enum class ReplayEncoding {
    /** Frozen Replay Format v1 JSON (`.replay`). */
    JSON_V1,

    /** ASRP framed Protobuf v1 (`.replay.pb`). Not used for `.replay.enc` yet. */
    PROTOBUF_V1,
}
