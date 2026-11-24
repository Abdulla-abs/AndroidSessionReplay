package `fun`.abbas.session_replay_player.replay.source

import `fun`.abbas.replay.protocol.ProtocolConstants
import `fun`.abbas.replay.protocol.ReplayPayloadFormat
import `fun`.abbas.session_replay_player.replay.crypto.ReplayEnvelopeError
import `fun`.abbas.session_replay_player.replay.crypto.ReplayEnvelopeV1
import `fun`.abbas.session_replay_player.replay.crypto.ReplayEnvelopeV2
import `fun`.abbas.session_replay_player.replay.crypto.ReplayPortableKey
import `fun`.abbas.session_replay_player.replay.crypto.ReplaySecret
import `fun`.abbas.session_replay_player.replay.decoder.JsonReplayDecoder
import `fun`.abbas.session_replay_player.replay.decoder.ProtoReplayDecoder
import `fun`.abbas.session_replay_player.replay.decoder.ReplayDecodeError
import `fun`.abbas.session_replay_player.replay.model.ReplayDocument
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Path

sealed class ReplayContainerKind {
    data object PlaintextJson : ReplayContainerKind()
    data object PlaintextProtobuf : ReplayContainerKind()
    data object PlaintextVisual : ReplayContainerKind()
    /** ASRENC01 or ASRENC02 encrypted envelope. */
    data object EncryptedEnvelopeV1 : ReplayContainerKind()
    data class Unknown(val reason: String) : ReplayContainerKind()
}

object ReplayContainerDetector {
    fun detect(file: File): ReplayContainerKind {
        if (!file.exists() || !file.isFile) {
            return ReplayContainerKind.Unknown("missing file")
        }
        if (file.length() < 4L) {
            return ReplayContainerKind.Unknown("too short")
        }
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val magic = ByteArray(8)
                val read = raf.read(magic)
                if (read < 4) {
                    return@use ReplayContainerKind.Unknown("too short")
                }
                if (
                    read >= 8 &&
                    (magic.contentEquals(ReplayEnvelopeV1.MAGIC) ||
                        magic.contentEquals(ReplayEnvelopeV2.MAGIC))
                ) {
                    ReplayContainerKind.EncryptedEnvelopeV1
                } else if (
                    magic[0] == ProtocolConstants.MAGIC_BYTES[0] &&
                    magic[1] == ProtocolConstants.MAGIC_BYTES[1] &&
                    magic[2] == ProtocolConstants.MAGIC_BYTES[2] &&
                    magic[3] == ProtocolConstants.MAGIC_BYTES[3]
                ) {
                    ReplayContainerKind.PlaintextProtobuf
                } else if (String(magic,0,4,Charsets.US_ASCII)=="VSC2") {
                    ReplayContainerKind.PlaintextVisual
                } else if (magic[0] == '{'.code.toByte()) {
                    ReplayContainerKind.PlaintextJson
                } else if (file.name.endsWith(".replay.pb", ignoreCase = true)) {
                    ReplayContainerKind.Unknown("expected ASRP magic for .replay.pb")
                } else {
                    ReplayContainerKind.Unknown("unrecognized magic")
                }
            }
        } catch (error: Exception) {
            ReplayContainerKind.Unknown(error.message ?: "detect failed")
        }
    }

    fun detect(path: Path): ReplayContainerKind = detect(path.toFile())

    /**
     * Opens a replay container as a text [ReplaySource] (JSON / decrypted JSON only).
     *
     * - Plaintext JSON (magic `{`) → bounded file read; [portableKey] ignored.
     * - `ASRENC01` / `ASRENC02` envelope → requires [portableKey]; never treated as plaintext.
     * - `ASRP` / `.replay.pb` → not text; use [decodeDocument] instead.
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
                    maxPayloadBytes = maxJsonBytes,
                )
            }
            ReplayContainerKind.PlaintextJson ->
                ReplaySource.fromFile(file = file, maxFileBytes = maxJsonBytes)
            ReplayContainerKind.PlaintextVisual, ReplayContainerKind.PlaintextProtobuf ->
                throw ReplayEnvelopeError.MalformedEnvelope(
                    "ASRP protobuf is binary; use ReplayContainerDetector.decodeDocument",
                )
            is ReplayContainerKind.Unknown ->
                throw ReplayEnvelopeError.MalformedEnvelope(kind.reason)
        }

    fun open(
        file: Path,
        portableKey: ReplayPortableKey? = null,
        maxJsonBytes: Long = JsonReplayDecoder.DEFAULT_MAX_FILE_BYTES,
    ): ReplaySource = open(file.toFile(), portableKey, maxJsonBytes)

    /**
     * Opens any supported container and returns a Format v1 [ReplayDocument].
     *
     * JSON and encrypted-JSON envelopes go through [JsonReplayDecoder]; ASRP and
     * encrypted-Protobuf envelopes go through [ProtoReplayDecoder].
     */
    fun decodeDocument(
        file: File,
        portableKey: ReplayPortableKey? = null,
        maxBytes: Long = JsonReplayDecoder.DEFAULT_MAX_FILE_BYTES,
    ): Result<ReplayDocument> =
        when (val kind = detect(file)) {
            ReplayContainerKind.PlaintextJson ->
                try {
                    JsonReplayDecoder(maxFileBytes = maxBytes).decode(
                        ReplaySource.fromFile(file = file, maxFileBytes = maxBytes),
                    )
                } catch (error: ReplayDecodeError) {
                    Result.failure(error)
                } catch (error: Exception) {
                    Result.failure(
                        ReplayDecodeError.InvalidJson(
                            error.message ?: "failed to read JSON replay",
                            error,
                        ),
                    )
                }
            ReplayContainerKind.PlaintextVisual -> `fun`.abbas.session_replay_player.replay.decoder.VisualReplayDecoder.decode(file,maxBytes)
            ReplayContainerKind.PlaintextProtobuf ->
                ProtoReplayDecoder.decode(file = file, maxFileBytes = maxBytes)
            ReplayContainerKind.EncryptedEnvelopeV1 -> {
                val key = portableKey
                    ?: return Result.failure(ReplayEnvelopeError.PortableKeyRequired())
                try {
                    val decrypted = EncryptedReplaySource(
                        file = file,
                        portableKey = key,
                        maxPayloadBytes = maxBytes,
                    ).decrypt()
                    try {
                        when (decrypted.format) {
                            ReplayPayloadFormat.JSON_V1 ->
                                JsonReplayDecoder(maxFileBytes = maxBytes)
                                    .decode(String(decrypted.bytes, Charsets.UTF_8))
                            ReplayPayloadFormat.PROTOBUF_V1 ->
                                ProtoReplayDecoder.decode(
                                    bytes = decrypted.bytes,
                                    maxFileBytes = maxBytes,
                                )
                        }
                    } finally {
                        ReplaySecret.wipe(decrypted.bytes)
                    }
                } catch (error: ReplayEnvelopeError) {
                    Result.failure(error)
                } catch (error: ReplayDecodeError) {
                    Result.failure(error)
                } catch (error: Exception) {
                    Result.failure(
                        ReplayDecodeError.InvalidJson(
                            error.message ?: "failed to decrypt replay",
                            error,
                        ),
                    )
                }
            }
            is ReplayContainerKind.Unknown ->
                Result.failure(ReplayEnvelopeError.MalformedEnvelope(kind.reason))
        }

    fun decodeDocument(
        file: Path,
        portableKey: ReplayPortableKey? = null,
        maxBytes: Long = JsonReplayDecoder.DEFAULT_MAX_FILE_BYTES,
    ): Result<ReplayDocument> = decodeDocument(file.toFile(), portableKey, maxBytes)
}
