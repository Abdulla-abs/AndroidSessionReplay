package `fun`.abbas.session_replay_player.fixture

import `fun`.abbas.session_replay_player.replay.crypto.ReplayPortableKey
import `fun`.abbas.session_replay_player.replay.crypto.ReplaySecret
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.Arrays

/**
 * Test-environment PAK loading from CLI-style args.
 *
 * Supports:
 * - `--portable-key <base64url>`
 * - `--portable-key-file <path>`
 *
 * Never logs or embeds the key material in error messages.
 *
 * **Production:** do not pass PAK on the process command line — JVM `String` args cannot be
 * wiped. Prefer a permission-controlled key file, external secret injection, or interactive
 * input. Inline `--portable-key` is allowed only for automated test runners.
 */
object FixturePortableKeyArgs {
    const val FLAG_KEY = "--portable-key"
    const val FLAG_KEY_FILE = "--portable-key-file"

    /**
     * Parses [args] and returns a PAK when either flag is present.
     * Converts to [CharArray] immediately, then to [ReplayPortableKey]; wipes buffers.
     * Caller owns the returned key and must [ReplayPortableKey.destroy] it.
     */
    fun parse(args: Array<out String>): ReplayPortableKey? {
        var inlineIndex = -1
        var fileIndex = -1
        var i = 0
        while (i < args.size) {
            when (args[i]) {
                FLAG_KEY -> {
                    if (i + 1 >= args.size) {
                        error("missing value for $FLAG_KEY")
                    }
                    if (inlineIndex >= 0 || fileIndex >= 0) {
                        error("portable key specified more than once")
                    }
                    inlineIndex = i + 1
                    i += 2
                }
                FLAG_KEY_FILE -> {
                    if (i + 1 >= args.size) {
                        error("missing value for $FLAG_KEY_FILE")
                    }
                    if (inlineIndex >= 0 || fileIndex >= 0) {
                        error("portable key specified more than once")
                    }
                    fileIndex = i + 1
                    i += 2
                }
                else -> i++
            }
        }
        return when {
            inlineIndex >= 0 -> decodeInline(args[inlineIndex])
            fileIndex >= 0 -> loadFromFile(Path.of(args[fileIndex]))
            else -> null
        }
    }

    fun loadFromFile(path: Path): ReplayPortableKey {
        val bytes = Files.readAllBytes(path)
        return try {
            val chars = toTrimmedChars(bytes)
            try {
                ReplayPortableKey.decodeBase64Url(chars).getOrElse {
                    error("invalid portable key file")
                }
            } finally {
                Arrays.fill(chars, '\u0000')
            }
        } finally {
            ReplaySecret.wipe(bytes)
        }
    }

    private fun decodeInline(value: String): ReplayPortableKey {
        val chars = value.trim().toCharArray()
        return try {
            ReplayPortableKey.decodeBase64Url(chars).getOrElse {
                error("invalid portable key")
            }
        } finally {
            Arrays.fill(chars, '\u0000')
        }
    }

    private fun toTrimmedChars(bytes: ByteArray): CharArray {
        var start = 0
        var end = bytes.size
        while (start < end && bytes[start].toInt().toChar().isWhitespace()) start++
        while (end > start && bytes[end - 1].toInt().toChar().isWhitespace()) end--
        if (start == 0 && end == bytes.size) {
            return String(bytes, StandardCharsets.UTF_8).toCharArray()
        }
        val slice = bytes.copyOfRange(start, end)
        return try {
            String(slice, StandardCharsets.UTF_8).toCharArray()
        } finally {
            ReplaySecret.wipe(slice)
        }
    }
}
