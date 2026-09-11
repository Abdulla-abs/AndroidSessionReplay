package `fun`.abbas.replay.recorder.api

import java.io.File

/**
 * Host-facing encrypted recording destination contract.
 *
 * Core and the public facade depend only on this port: output path constraints,
 * portable key acquisition, and local recovery policy. Concrete helpers
 * (Android Keystore, envelope writers, filename validation) live in
 * `:session-replay-file` (`EncryptedReplayOutput` and related crypto types).
 *
 * Any implementation of this interface is a valid encrypted start input; core
 * must not require a specific file-module class.
 */
interface ReplayEncryptedOutput {
    val directory: File
    val fileName: String

    /** Supplies a recording-scoped PAK for envelope key-slot wrapping. */
    val portableKeyProvider: ReplayPortableKeyProvider

    /**
     * When true, prepare may add a device Keystore-wrapped DEK slot for
     * pending recovery without the portable key. Soft-fails to portable-only
     * if Keystore wrap is unavailable.
     */
    val enableLocalRecoverySlot: Boolean

    val finalFile: File
        get() = File(directory, fileName)

    val tempFile: File
        get() = File(directory, "$fileName.tmp")
}
