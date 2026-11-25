package `fun`.abbas.replay.recorder.api

import java.io.File

/**
 * Public recovery outcome for the historical `SessionReplay.scheduleRecoverPending` operation.
 * Mirrors writer-layer results without exposing file-module types to hosts.
 *
 * [NeedsPortableKey] is retained for API parity; plaintext-only (API 19 legacy)
 * recovery never emits it.
 */
sealed class PendingReplayRecoveryResult {
    data class Recovered(val file: File) : PendingReplayRecoveryResult()
    data class NeedsPortableKey(val tempFile: File) : PendingReplayRecoveryResult()
    data class Ignored(val tempFile: File, val reason: String) : PendingReplayRecoveryResult()
    data class Failed(val path: File, val reason: String) : PendingReplayRecoveryResult()
}
