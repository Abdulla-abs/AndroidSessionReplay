package `fun`.abbas.session_replay_player.replay.decoder

import `fun`.abbas.session_replay_player.replay.model.ReplayDocument
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

class JsonReplayDecoder(
    private val json: Json = defaultJson,
) : ReplayDecoder {

    override fun decode(json: String): Result<ReplayDocument> {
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
    }
}
