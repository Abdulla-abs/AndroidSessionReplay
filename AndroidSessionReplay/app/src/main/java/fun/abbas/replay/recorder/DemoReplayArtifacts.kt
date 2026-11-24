package `fun`.abbas.replay.recorder

import `fun`.abbas.replay.recorder.api.ReplayFile
import java.io.File

/**
 * Process-scoped handle to the last finished Demo replay file so export survives
 * Activity recreation. Cleared when a new recording starts.
 *
 * Does **not** store PAK — key stays in [DemoPortableKeySession] only.
 */
class DemoReplayArtifacts {
    @Volatile
    var lastFinishedFile: File? = null
        private set

    fun remember(file: ReplayFile) {
        remember(file.file)
    }

    fun remember(file: File) {
        lastFinishedFile = file
    }

    fun clear() {
        lastFinishedFile = null
    }
}
