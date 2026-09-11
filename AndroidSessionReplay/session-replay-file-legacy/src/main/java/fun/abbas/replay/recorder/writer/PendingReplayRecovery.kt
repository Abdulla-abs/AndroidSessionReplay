package `fun`.abbas.replay.recorder.writer

import `fun`.abbas.replay.recorder.sink.StreamingV1JsonWriter
import java.io.File

/**
 * Scans a directory for leftover plaintext publication artifacts.
 *
 * Recovery order (important after a crash mid-`replace`):
 * 1. `*.replay.tmp` — preferred newer publish intent
 * 2. `*.replay.bak` — previous final moved aside; restore only when final is still missing
 *    or corrupt and bak validates
 * 3. `*.replay.bak.previous` — preserved bak from a replace that also displaced final;
 *    restore only when final is still missing
 *
 * Never silently discards a valid `.bak` / `.bak.previous` while final is absent.
 * When promoting a temp over a corrupt final that still has a valid bak, replace
 * preserves the bak as `.bak.previous` so a failed publish can restore it instead of
 * the corrupt displaced final.
 * Encrypted recovery is not part of the API 19 contract.
 */
class PendingReplayRecovery(
    private val checker: ReplayFileIntegrityChecker,
    private val maxFileBytes: Long,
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
        val files = listed.filter { it.isFile }
        val results = ArrayList<PendingReplayResult>()

        // Prefer valid temps (replacement intent) before restoring backups.
        val temps = files
            .filter { it.name.endsWith(REPLAY_TEMP_SUFFIX) }
            .sortedBy { it.name }
        for (temp in temps) {
            results += recoverPlaintextTemp(directory, temp)
        }

        // FileReplaySink synchronizes recording data into this work directory before a
        // normal close assembles it. A hard process death leaves it behind without a .tmp.
        val segments = listed
            .filter { it.isDirectory && it.name.startsWith(".") && it.name.endsWith(".segments") }
            .sortedBy { it.name }
        for (workDir in segments) {
            results += recoverSegments(directory, workDir)
        }

        val backups = files
            .filter { it.name.endsWith(REPLAY_BAK_SUFFIX) && !it.name.endsWith(REPLAY_PREVIOUS_BAK_SUFFIX) }
            .sortedBy { it.name }
        for (bak in backups) {
            // Re-check existence: a prior temp promote may have already cleaned state.
            if (!bak.exists()) continue
            results += recoverBackup(directory, bak)
        }

        val previousBackups = files
            .filter { it.name.endsWith(REPLAY_PREVIOUS_BAK_SUFFIX) }
            .sortedBy { it.name }
        for (previous in previousBackups) {
            if (!previous.exists()) continue
            results += recoverPreviousBackup(directory, previous)
        }

        return results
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
        return atomicPromote(staged, finalFile) { promoted ->
            val recheck = checker.check(promoted)
            if (recheck.isFailure) {
                PendingReplayResult.Rejected(workDir, "recovered segment file failed revalidation", promoted)
            } else {
                workDir.deleteRecursively()
                PendingReplayResult.Recovered(promoted, recheck.getOrThrow())
            }
        }
    }

    private fun recoverPlaintextTemp(directory: File, temp: File): PendingReplayResult {
        val finalName = temp.name.removeSuffix(TEMP_SUFFIX)
        if (!finalName.endsWith(REPLAY_EXTENSION) ||
            !temp.name.endsWith(REPLAY_TEMP_SUFFIX) ||
            finalName == temp.name
        ) {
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

        return atomicPromote(temp, finalFile) { promoted ->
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

    private fun recoverBackup(directory: File, bak: File): PendingReplayResult {
        val finalName = bak.name.removeSuffix(BAK_SUFFIX)
        if (!finalName.endsWith(REPLAY_EXTENSION) ||
            !bak.name.endsWith(REPLAY_BAK_SUFFIX) ||
            bak.name.endsWith(REPLAY_PREVIOUS_BAK_SUFFIX) ||
            finalName == bak.name
        ) {
            return PendingReplayResult.Ignored(
                tempFile = bak,
                reason = "name does not match *.replay.bak",
            )
        }
        val finalFile = File(directory, finalName)

        if (finalFile.exists()) {
            val finalCheck = checker.check(finalFile)
            if (finalCheck.isSuccess) {
                // Leftover bak after a successful publish that died before bak delete.
                if (!bak.delete()) {
                    return PendingReplayResult.Ignored(
                        tempFile = bak,
                        reason = "valid final exists; could not remove stale bak",
                        finalFile = finalFile,
                    )
                }
                return PendingReplayResult.Ignored(
                    tempFile = bak,
                    reason = "valid final exists; stale bak removed",
                    finalFile = finalFile,
                )
            }
            // Corrupt final: restore bak only when bak itself validates.
            val bakCheck = checker.check(bak)
            if (bakCheck.isFailure) {
                return PendingReplayResult.Rejected(
                    tempFile = bak,
                    reason = "final corrupt and bak integrity check failed; bak retained",
                    finalFile = finalFile,
                )
            }
            return restoreBakOverCorruptFinal(bak, finalFile)
        }

        val bakCheck = checker.check(bak)
        if (bakCheck.isFailure) {
            val reason = bakCheck.exceptionOrNull()?.message ?: "bak integrity check failed"
            return PendingReplayResult.Rejected(
                tempFile = bak,
                reason = reason,
            )
        }

        return restoreBakWhenFinalAbsent(bak, finalFile)
    }

    private fun recoverPreviousBackup(directory: File, previous: File): PendingReplayResult {
        val finalName = previous.name.removeSuffix(PREVIOUS_BAK_SUFFIX)
        if (!finalName.endsWith(REPLAY_EXTENSION) ||
            !previous.name.endsWith(REPLAY_PREVIOUS_BAK_SUFFIX) ||
            finalName == previous.name
        ) {
            return PendingReplayResult.Ignored(
                tempFile = previous,
                reason = "name does not match *.replay.bak.previous",
            )
        }
        val finalFile = File(directory, finalName)

        if (finalFile.exists()) {
            val finalCheck = checker.check(finalFile)
            if (finalCheck.isSuccess) {
                if (!previous.delete()) {
                    return PendingReplayResult.Ignored(
                        tempFile = previous,
                        reason = "valid final exists; could not remove stale bak.previous",
                        finalFile = finalFile,
                    )
                }
                return PendingReplayResult.Ignored(
                    tempFile = previous,
                    reason = "valid final exists; stale bak.previous removed",
                    finalFile = finalFile,
                )
            }
            val previousCheck = checker.check(previous)
            if (previousCheck.isFailure) {
                return PendingReplayResult.Rejected(
                    tempFile = previous,
                    reason = "final corrupt and bak.previous integrity check failed; previous retained",
                    finalFile = finalFile,
                )
            }
            return restoreBakOverCorruptFinal(previous, finalFile)
        }

        val previousCheck = checker.check(previous)
        if (previousCheck.isFailure) {
            val reason = previousCheck.exceptionOrNull()?.message ?: "bak.previous integrity check failed"
            return PendingReplayResult.Rejected(
                tempFile = previous,
                reason = reason,
            )
        }

        return restoreBakWhenFinalAbsent(previous, finalFile)
    }

    private fun restoreBakWhenFinalAbsent(bak: File, finalFile: File): PendingReplayResult {
        return try {
            if (!bak.renameTo(finalFile)) {
                return PendingReplayResult.Rejected(
                    tempFile = bak,
                    reason = "cannot restore bak to final; bak retained",
                )
            }
            val recheck = checker.check(finalFile)
            if (recheck.isFailure) {
                // Rename already consumed bak into final; keep final for inspection.
                PendingReplayResult.Rejected(
                    tempFile = finalFile,
                    reason = "restored bak failed revalidation",
                    finalFile = finalFile,
                )
            } else {
                PendingReplayResult.Recovered(
                    finalFile = finalFile,
                    report = recheck.getOrThrow(),
                )
            }
        } catch (error: Exception) {
            PendingReplayResult.Rejected(
                tempFile = bak,
                reason = error.message ?: "bak restore failed; bak retained",
            )
        }
    }

    private fun restoreBakOverCorruptFinal(bak: File, finalFile: File): PendingReplayResult {
        return try {
            val corruptSide = File(finalFile.parentFile, finalFile.name + CORRUPT_SUFFIX)
            if (corruptSide.exists() && !corruptSide.delete()) {
                return PendingReplayResult.Rejected(
                    tempFile = bak,
                    reason = "cannot clear leftover corrupt side file; bak retained",
                    finalFile = finalFile,
                )
            }
            if (!finalFile.renameTo(corruptSide)) {
                return PendingReplayResult.Rejected(
                    tempFile = bak,
                    reason = "cannot move corrupt final aside; bak retained",
                    finalFile = finalFile,
                )
            }
            if (!bak.renameTo(finalFile)) {
                // Put corrupt final back if possible.
                corruptSide.renameTo(finalFile)
                return PendingReplayResult.Rejected(
                    tempFile = bak,
                    reason = "cannot restore bak over corrupt final; bak retained",
                    finalFile = finalFile,
                )
            }
            val recheck = checker.check(finalFile)
            if (recheck.isFailure) {
                return PendingReplayResult.Rejected(
                    tempFile = finalFile,
                    reason = "restored bak failed revalidation; corrupt side retained",
                    finalFile = finalFile,
                )
            }
            corruptSide.delete()
            PendingReplayResult.Recovered(
                finalFile = finalFile,
                report = recheck.getOrThrow(),
            )
        } catch (error: Exception) {
            PendingReplayResult.Rejected(
                tempFile = bak,
                reason = error.message ?: "bak restore over corrupt final failed; bak retained",
                finalFile = finalFile,
            )
        }
    }

    private fun atomicPromote(
        temp: File,
        finalFile: File,
        after: (File) -> PendingReplayResult,
    ): PendingReplayResult {
        return try {
            AtomicFileMoves.replace(temp, finalFile, recoverOrphanBackup = true)
            after(finalFile)
        } catch (_: Exception) {
            PendingReplayResult.Rejected(
                tempFile = temp,
                reason = "atomic move failed; temp retained",
            )
        }
    }

    companion object {
        const val REPLAY_EXTENSION = ".replay"
        const val TEMP_SUFFIX = ".tmp"
        const val BAK_SUFFIX = ".bak"
        /** Preserved prior bak while current final is moved to `.bak` during replace. */
        const val PREVIOUS_BAK_SUFFIX = ".bak.previous"
        /** Staged plaintext publish artifact: `session.replay.tmp`. */
        const val REPLAY_TEMP_SUFFIX = REPLAY_EXTENSION + TEMP_SUFFIX
        /** Sibling created by [AtomicFileMoves.replace]: `session.replay.bak`. */
        const val REPLAY_BAK_SUFFIX = REPLAY_EXTENSION + BAK_SUFFIX
        /** Preserved bak: `session.replay.bak.previous`. */
        const val REPLAY_PREVIOUS_BAK_SUFFIX = REPLAY_EXTENSION + PREVIOUS_BAK_SUFFIX
        const val CORRUPT_SUFFIX = ".corrupt"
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

    /**
     * Retained for API parity with the modern writer; plaintext-only recovery never emits this.
     */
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
