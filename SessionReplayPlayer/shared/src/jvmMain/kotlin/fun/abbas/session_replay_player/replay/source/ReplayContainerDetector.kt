package `fun`.abbas.session_replay_player.replay.source

import `fun`.abbas.session_replay_player.replay.crypto.ReplayEnvelopeV1
import java.io.File
import java.io.RandomAccessFile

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
}
