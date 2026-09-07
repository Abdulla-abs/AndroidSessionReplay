package `fun`.abbas.session_replay_player.replay.decoder

import `fun`.abbas.session_replay_player.replay.model.ReplayDocument
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

class JsonReplayDecoder(
    private val json: Json = defaultJson,
    private val maxFileBytes: Long = DEFAULT_MAX_FILE_BYTES,
) : ReplayDecoder {

    override fun decode(json: String): Result<ReplayDocument> {
        val utf8Bytes = json.encodeToByteArray().size.toLong()
        if (utf8Bytes > maxFileBytes) {
            return Result.failure(
                ReplayDecodeError.LimitExceeded(
                    "JSON size $utf8Bytes exceeds maxFileBytes=$maxFileBytes",
                ),
            )
        }

        val document = try {
            this.json.decodeFromString(ReplayDocument.serializer(), json)
        } catch (error: SerializationException) {
            return Result.failure(
                ReplayDecodeError.InvalidJson("Malformed or incomplete replay JSON", error),
            )
        } catch (error: IllegalArgumentException) {
            return Result.failure(
                ReplayDecodeError.InvalidJson("Malformed or incomplete replay JSON", error),
            )
        }

        val validationError = ReplayValidator.validate(document)
        if (validationError != null) {
            return Result.failure(validationError)
        }

        return Result.success(document)
    }

    companion object {
        val defaultJson: Json = Json {
            ignoreUnknownKeys = true
            explicitNulls = false
            isLenient = false
            classDiscriminator = "type"
        }

        /** Matches recorder default; oversized fixtures must fail fast. */
        const val DEFAULT_MAX_FILE_BYTES: Long = 32L * 1024L * 1024L
    }
}
