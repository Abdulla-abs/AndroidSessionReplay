package `fun`.abbas.session_replay_player.replay.source

import `fun`.abbas.session_replay_player.replay.ReplayCore
import `fun`.abbas.session_replay_player.replay.decoder.JsonReplayDecoder
import `fun`.abbas.session_replay_player.replay.decoder.ReplayDecodeError
import java.io.File
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue

class FileReplaySourceLimitTest {
    @Test
    fun fromFileRejectsOversizedBeforeReadingContent() {
        val file = File.createTempFile("oversized-replay", ".replay")
        try {
            // Keep payload small in process memory while advertising a huge length via sparse write is OS-dependent.
            // Instead, pass a tiny maxFileBytes against a normal small file.
            file.writeText("""{"format":"android-session-replay"}""", Charsets.UTF_8)
            val source = ReplaySource.fromFile(file, maxFileBytes = 8)
            val error = runCatching { source.readText() }.exceptionOrNull()
            assertIs<ReplayDecodeError.LimitExceeded>(error)
            assertTrue(error.reason.contains("maxFileBytes=8"))
        } finally {
            file.delete()
        }
    }

    @Test
    fun decodeSourceMapsLimitExceededToResult() {
        val file = File.createTempFile("oversized-replay-decode", ".replay")
        try {
            file.writeText("""{"format":"android-session-replay"}""", Charsets.UTF_8)
            val result = ReplayCore.decode(ReplaySource.fromFile(file, maxFileBytes = 8))
            val error = result.exceptionOrNull()
            assertIs<ReplayDecodeError.LimitExceeded>(error)
            assertTrue(ReplayCore.mapErrorMessage(error).contains("limit exceeded", ignoreCase = true))
        } finally {
            file.delete()
        }
    }

    @Test
    fun defaultMaxFileBytesMatchesDecoder() {
        assertTrue(JsonReplayDecoder.DEFAULT_MAX_FILE_BYTES == 32L * 1024L * 1024L)
    }
}
