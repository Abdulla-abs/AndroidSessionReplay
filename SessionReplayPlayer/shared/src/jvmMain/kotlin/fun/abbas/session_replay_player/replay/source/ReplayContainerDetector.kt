package `fun`.abbas.session_replay_player.replay.source

import `fun`.abbas.session_replay_player.replay.crypto.ReplayEnvelopeError
import `fun`.abbas.session_replay_player.replay.crypto.ReplayEnvelopeV1
import `fun`.abbas.session_replay_player.replay.crypto.ReplayPortableKey
import `fun`.abbas.session_replay_player.replay.decoder.JsonReplayDecoder
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Path

sealed class ReplayContainerKind {
    data object PlaintextJson : ReplayContainerKind()
    data object EncryptedEnvelopeV1 : ReplayContainerKind()
    data class Unknown(val reason: String) : ReplayContainerKind()
}

object ReplayContainerDetector {
    fun detect(file: File): ReplayContainerKind {
        if (!file.exists() || !file.isFile) {
            return ReplayContainerKind.Unknown("missing file")
        }
        if (file.length() < 8L) {
            return ReplayContainerKind.Unknown("too short")
        }
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val magic = ByteArray(8)
                raf.readFully(magic)
                if (magic.contentEquals(ReplayEnvelopeV1.MAGIC)) {
                    ReplayContainerKind.EncryptedEnvelopeV1
                } else {
                    // Heuristic: UTF-8 JSON typically starts with '{'
                    if (magic[0] == '{'.code.toByte()) {
                        ReplayContainerKind.PlaintextJson
                    } else {
                        ReplayContainerKind.Unknown("unrecognized magic")
                    }
                }
            }
        } catch (error: Exception) {
            ReplayContainerKind.Unknown(error.message ?: "detect failed")
        }
    }

    fun detect(path: Path): ReplayContainerKind = detect(path.toFile())

    /**
     * Opens a replay container as a [ReplaySource].
     *
     * - Plaintext JSON (magic `{`) → bounded file read; [portableKey] ignored.
     * - `ASRENC01` envelope → requires [portableKey]; never treated as plaintext.
     * - Missing PAK for encrypted files → [ReplayEnvelopeError.PortableKeyRequired]
     *   (fixture / recovery wording: NeedsPortableKey).
     *
     * Decrypted plaintext stays in memory via [EncryptedReplaySource]; callers must not
     * persist it to long-lived disk paths.
     */
    fun open(
        file: File,
        portableKey: ReplayPortableKey? = null,
        maxJsonBytes: Long = JsonReplayDecoder.DEFAULT_MAX_FILE_BYTES,
    ): ReplaySource =
        when (val kind = detect(file)) {
            ReplayContainerKind.EncryptedEnvelopeV1 -> {
                val key = portableKey
                    ?: throw ReplayEnvelopeError.PortableKeyRequired()
                EncryptedReplaySource(
                    file = file,
                    portableKey = key,
                    maxJsonBytes = maxJsonBytes,
                )
            }
            ReplayContainerKind.PlaintextJson ->
                ReplaySource.fromFile(file = file, maxFileBytes = maxJsonBytes)
            is ReplayContainerKind.Unknown ->
                throw ReplayEnvelopeError.MalformedEnvelope(kind.reason)
        }

    fun open(
        file: Path,
        portableKey: ReplayPortableKey? = null,
        maxJsonBytes: Long = JsonReplayDecoder.DEFAULT_MAX_FILE_BYTES,
    ): ReplaySource = open(file.toFile(), portableKey, maxJsonBytes)
}
