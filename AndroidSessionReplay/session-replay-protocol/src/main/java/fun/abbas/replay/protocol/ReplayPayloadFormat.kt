package `fun`.abbas.replay.protocol

/**
 * Inner plaintext payload format sealed inside an ASRENC01 encrypted envelope.
 *
 * Wire values appear in envelope header `payload.format` / `contentType`.
 * Legacy envelopes without a `payload` object default to [JSON_V1].
 *
 * Shared by Android Recorder and Desktop Player so wire names cannot drift.
 */
enum class ReplayPayloadFormat(
    val wireName: String,
    val wireVersion: Int,
    val contentType: String,
) {
    JSON_V1(
        wireName = "json",
        wireVersion = 1,
        contentType = "application/vnd.android-session-replay+json;version=1",
    ),
    PROTOBUF_V1(
        wireName = "protobuf",
        wireVersion = 1,
        contentType = "application/vnd.android-session-replay+protobuf;version=1",
    ),
    ;

    companion object {
        val CONTENT_TYPE_JSON: String get() = JSON_V1.contentType
        val CONTENT_TYPE_PROTOBUF: String get() = PROTOBUF_V1.contentType

        fun fromWire(format: String, version: Int): ReplayPayloadFormat? =
            entries.firstOrNull { it.wireName == format && it.wireVersion == version }

        fun fromContentType(contentType: String): ReplayPayloadFormat? =
            entries.firstOrNull { it.contentType == contentType }
    }
}
