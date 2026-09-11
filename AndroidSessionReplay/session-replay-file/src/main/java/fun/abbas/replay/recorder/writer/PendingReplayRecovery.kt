package `fun`.abbas.replay.recorder.writer

import `fun`.abbas.replay.recorder.crypto.AndroidLocalKeyStore
import `fun`.abbas.replay.recorder.crypto.EnvelopeError
import `fun`.abbas.replay.recorder.crypto.ReplayEnvelopeIntegrityChecker
import `fun`.abbas.replay.recorder.crypto.ReplayEnvelopeV1
import `fun`.abbas.replay.recorder.crypto.ReplayPortableKey
import `fun`.abbas.replay.recorder.sink.StreamingV1JsonWriter
import java.io.File

/**
 * Scans a directory for leftover `*.replay.tmp`, `*.replay.pb.tmp`, and `*.replay.enc.tmp` files.
 * Never recovers `*.payload.tmp` (encrypted-recording plaintext staging).
 * Never overwrites a valid final file. Encrypted temps prefer local Keystore recovery.
 */
class PendingReplayRecovery(
    private val checker: ReplayFileIntegrityChecker,
    private val maxFileBytes: Long,
    private val protoChecker: ProtoReplayIntegrityChecker = ProtoReplayIntegrityChecker(maxFileBytes),
    private val envelopeChecker: ReplayEnvelopeIntegrityChecker =
        ReplayEnvelopeIntegrityChecker(maxFileBytes),
    private val localKeyStore: AndroidLocalKeyStore = AndroidLocalKeyStore(),
) {
    constructor(checker: ReplayFileIntegrityChecker) : this(
        checker = checker,
        maxFileBytes = checker.maxFileBytes,
    )
    fun recover(directory: File): List<PendingReplayResult> {
        if (!directory.exists() || !directory.isDirectory) {
            return emptyList()
        }
        val listed = directory.listFiles()
            ?: return listOf(
                PendingReplayResult.Failed(
                    directory = directory,
                    reason = "cannot list directory",
                ),
            )
        val temps = listed
            .filter { file ->
                if (!file.isFile) return@filter false
                // Encrypted plaintext staging must never be recovered as a publishable replay.
                if (file.name.endsWith(ReplayEnvelopeV1.PAYLOAD_STAGE_SUFFIX)) return@filter false
                file.name.endsWith(".replay.tmp") ||
                    file.name.endsWith(".replay.pb.tmp") ||
                    file.name.endsWith(ReplayEnvelopeV1.ENC_TEMP_SUFFIX)
            }
            .sortedBy { it.name }
        val tempResults = temps.map { temp ->
            if (temp.name.endsWith(ReplayEnvelopeV1.ENC_TEMP_SUFFIX)) {
                recoverEncrypted(directory, temp)
            } else if (temp.name.endsWith(".replay.pb.tmp")) {
                recoverProto(directory, temp)
            } else {
                recoverPlaintext(directory, temp)
            }
        }
        // JSON recording is stored as synced segments until finalization. A hard process
        // death leaves that work directory instead of a final .tmp file.
        val segmentResults = listed
            .filter { it.isDirectory && it.name.startsWith(".") && it.name.endsWith(".segments") }
            .sortedBy { it.name }
            .map { recoverSegments(directory, it) }
        return tempResults + segmentResults
    }

    private fun recoverSegments(directory: File, workDir: File): PendingReplayResult {
        val baseName = workDir.name.removePrefix(".").removeSuffix(".segments")
        if (baseName.isBlank() || baseName == workDir.name) {
            return PendingReplayResult.Ignored(workDir, "name does not match hidden *.segments work dir")
        }
        val finalFile = File(directory, "$baseName.replay")
        val staged = File(directory, "${finalFile.name}.tmp")
        if (finalFile.exists() && checker.check(finalFile).isSuccess) {
            return PendingReplayResult.Ignored(workDir, "valid final file already exists", finalFile)
        }
        val assembled = StreamingV1JsonWriter(maxFileBytes).write(workDir, staged)
        if (assembled.isFailure) {
            return PendingReplayResult.Rejected(
                workDir,
                assembled.exceptionOrNull()?.message ?: "segment recovery failed",
            )
        }
        val stagedCheck = checker.check(staged)
        if (stagedCheck.isFailure) {
            return PendingReplayResult.Rejected(
                workDir,
                stagedCheck.exceptionOrNull()?.message ?: "recovered segments failed integrity check",
            )
        }
        return atomicPromote(staged, finalFile, replaceExisting = true) { promoted ->
            val recheck = checker.check(promoted)
            if (recheck.isFailure) {
                PendingReplayResult.Rejected(workDir, "recovered segment file failed revalidation", promoted)
            } else {
                workDir.deleteRecursively()
                PendingReplayResult.Recovered(promoted, recheck.getOrThrow())
            }
        }
    }

    private fun recoverProto(directory: File, temp: File): PendingReplayResult {
        val finalName = temp.name.removeSuffix(".tmp")
        val finalFile = File(directory, finalName)
        if (!finalName.endsWith(".replay.pb")) {
            return PendingReplayResult.Ignored(temp, "name does not match *.replay.pb.tmp")
        }
        if (finalFile.exists()) {
            if (protoChecker.check(finalFile).isSuccess) {
                return PendingReplayResult.Ignored(temp, "valid final file already exists", finalFile)
            }
        }
        val tempCheck = protoChecker.check(temp)
        if (tempCheck.isFailure) {
            return PendingReplayResult.Rejected(
                tempFile = temp,
                reason = tempCheck.exceptionOrNull()?.message ?: "protobuf integrity check failed",
            )
        }
        return atomicPromote(temp, finalFile, replaceExisting = true) { promoted ->
            val recheck = protoChecker.check(promoted)
            if (recheck.isFailure) {
                PendingReplayResult.Rejected(temp, "recovered protobuf file failed revalidation", promoted)
            } else {
                PendingReplayResult.Recovered(promoted, recheck.getOrThrow())
            }
        }
    }

    /**
     * Explicit recovery for encrypted temps when local Keystore is unavailable.
     */
    fun recoverEncryptedWithPortableKey(
        directory: File,
        portableKey: ReplayPortableKey,
    ): List<PendingReplayResult> {
        if (!directory.exists() || !directory.isDirectory) {
            return emptyList()
        }
        val listed = directory.listFiles() ?: return listOf(
            PendingReplayResult.Failed(directory, "cannot list directory"),
        )
        val temps = listed
            .filter { it.isFile && it.name.endsWith(ReplayEnvelopeV1.ENC_TEMP_SUFFIX) }
            .sortedBy { it.name }
        return temps.map { temp -> recoverEncrypted(directory, temp, portableKey) }
    }

    private fun recoverPlaintext(directory: File, temp: File): PendingReplayResult {
        val finalName = temp.name.removeSuffix(".tmp")
        if (!finalName.endsWith(".replay") || finalName == temp.name) {
            return PendingReplayResult.Ignored(
                tempFile = temp,
                reason = "name does not match *.replay.tmp",
            )
        }
        val finalFile = File(directory, finalName)

        if (finalFile.exists()) {
            val finalCheck = checker.check(finalFile)
            if (finalCheck.isSuccess) {
                return PendingReplayResult.Ignored(
                    tempFile = temp,
                    reason = "valid final file already exists",
                    finalFile = finalFile,
                )
            }
        }

        val tempCheck = checker.check(temp)
        if (tempCheck.isFailure) {
            val reason = tempCheck.exceptionOrNull()?.message ?: "integrity check failed"
            return PendingReplayResult.Rejected(
                tempFile = temp,
                reason = reason,
            )
        }

        return atomicPromote(temp, finalFile, replaceExisting = true) { promoted ->
            val recheck = checker.check(promoted)
            if (recheck.isFailure) {
                PendingReplayResult.Rejected(
                    tempFile = temp,
                    reason = "recovered file failed revalidation",
                    finalFile = promoted,
                )
            } else {
                PendingReplayResult.Recovered(
                    finalFile = promoted,
                    report = recheck.getOrThrow(),
                )
            }
        }
    }

    private fun recoverEncrypted(
        directory: File,
        temp: File,
        portableKey: ReplayPortableKey? = null,
    ): PendingReplayResult {
        val finalName = temp.name.removeSuffix(".tmp")
        if (!finalName.endsWith(ReplayEnvelopeV1.ENC_EXTENSION) || finalName == temp.name) {
            return PendingReplayResult.Ignored(
                tempFile = temp,
                reason = "name does not match *.replay.enc.tmp",
            )
        }
        val finalFile = File(directory, finalName)

        if (finalFile.exists()) {
            // Never replace an existing final unless we can authenticate it as valid and then
            // ignore the temp. Inability to verify (wrong/missing key, Keystore down) must not
            // destroy a potentially good file that was sealed with a different PAK.
            val existingCheck = when {
                portableKey != null ->
                    envelopeChecker.checkWithPortableKey(finalFile, portableKey)
                else ->
                    envelopeChecker.checkWithLocalKeyStore(finalFile, localKeyStore)
            }
            if (existingCheck.isSuccess) {
                return PendingReplayResult.Ignored(
                    tempFile = temp,
                    reason = "valid final file already exists",
                    finalFile = finalFile,
                )
            }
            val existingError = existingCheck.exceptionOrNull()
            if (portableKey == null &&
                (existingError is EnvelopeError.PortableKeyRequired ||
                    existingError is EnvelopeError.KeyStoreUnavailable ||
                    existingError is EnvelopeError.NoSupportedKeySlot ||
                    existingError is EnvelopeError.InvalidKeyOrCorruptEnvelope)
            ) {
                return PendingReplayResult.NeedsPortableKey(
                    tempFile = temp,
                    reason = "final file exists and could not be verified with local recovery",
                )
            }
            return PendingReplayResult.Ignored(
                tempFile = temp,
                reason = "final file exists and could not be verified; temp retained to avoid data loss",
                finalFile = finalFile,
            )
        }

        val tempCheck = when {
            portableKey != null -> envelopeChecker.checkWithPortableKey(temp, portableKey)
            else -> envelopeChecker.checkWithLocalKeyStore(temp, localKeyStore)
        }
        if (tempCheck.isFailure) {
            val error = tempCheck.exceptionOrNull()
            if (portableKey == null &&
                (error is EnvelopeError.PortableKeyRequired ||
                    error is EnvelopeError.KeyStoreUnavailable ||
                    error is EnvelopeError.NoSupportedKeySlot)
            ) {
                return PendingReplayResult.NeedsPortableKey(tempFile = temp)
            }
            return PendingReplayResult.Rejected(
                tempFile = temp,
                reason = "encrypted integrity check failed",
            )
        }

        return atomicPromote(temp, finalFile, replaceExisting = false) { promoted ->
            val recheck = when {
                portableKey != null -> envelopeChecker.checkWithPortableKey(promoted, portableKey)
                else -> envelopeChecker.checkWithLocalKeyStore(promoted, localKeyStore)
            }
            if (recheck.isFailure) {
                PendingReplayResult.Rejected(
                    tempFile = temp,
                    reason = "recovered encrypted file failed revalidation",
                    finalFile = promoted,
                )
            } else {
                PendingReplayResult.Recovered(
                    finalFile = promoted,
                    report = recheck.getOrThrow(),
                )
            }
        }
    }

    private fun atomicPromote(
        temp: File,
        finalFile: File,
        replaceExisting: Boolean = true,
        after: (File) -> PendingReplayResult,
    ): PendingReplayResult {
        return try {
            if (replaceExisting) {
                AtomicFileMoves.replace(temp, finalFile)
            } else {
                AtomicFileMoves.moveIfAbsent(temp, finalFile)
            }
            after(finalFile)
        } catch (_: Exception) {
            PendingReplayResult.Rejected(
                tempFile = temp,
                reason = "atomic move failed; temp retained",
            )
        }
    }
}

/**
 * Runs [recover] and maps unexpected exceptions to [PendingReplayResult.Failed]
 * instead of pretending the scan found nothing.
 */
fun safeRecoverPending(
    directory: File,
    recover: () -> List<PendingReplayResult>,
): List<PendingReplayResult> {
    return try {
        recover()
    } catch (error: Exception) {
        listOf(
            PendingReplayResult.Failed(
                directory = directory,
                reason = error.message ?: "pending recovery failed",
                cause = error,
            ),
        )
    }
}

sealed class PendingReplayResult {
    data class Recovered(
        val finalFile: File,
        val report: IntegrityReport,
    ) : PendingReplayResult()

    data class Rejected(
        val tempFile: File,
        val reason: String,
        val finalFile: File? = null,
    ) : PendingReplayResult()

    data class Ignored(
        val tempFile: File,
        val reason: String,
        val finalFile: File? = null,
    ) : PendingReplayResult()

    /** Encrypted temp needs a portable key (local Keystore slot missing/unavailable). */
    data class NeedsPortableKey(
        val tempFile: File,
        val reason: String = "portable access key required",
    ) : PendingReplayResult()

    /** Directory scan or recovery pipeline failed before/while processing temps. */
    data class Failed(
        val directory: File,
        val reason: String,
        val cause: Throwable? = null,
    ) : PendingReplayResult()
}
