package `fun`.abbas.replay.recorder.writer

import kotlinx.serialization.json.Json

object ReplayJson {
    val format: Json = Json {
        encodeDefaults = true
        explicitNulls = false
        ignoreUnknownKeys = true
        classDiscriminator = "type"
        prettyPrint = false
    }
}
