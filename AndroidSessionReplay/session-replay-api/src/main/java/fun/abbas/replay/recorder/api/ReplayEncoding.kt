package `fun`.abbas.replay.recorder.api

/**
 * On-disk encoding for a recording session.
 * Default remains [JSON_V1] so existing Players and scripts keep working.
 */
enum class ReplayEncoding {
    /** Frozen Replay Format v1 JSON (`.replay`, or JSON inner `.replay.enc`). */
    JSON_V1,

    /** ASRP framed Protobuf v1 (`.replay.pb`, or Protobuf inner `.replay.enc`). */
    PROTOBUF_V1,
    /** Standalone visual stream; plaintext `.replay.vsc`, no encrypted-envelope support yet. */
    VISUAL_V2,
}
