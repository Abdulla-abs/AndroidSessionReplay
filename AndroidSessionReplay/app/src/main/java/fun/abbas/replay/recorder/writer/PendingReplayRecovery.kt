package `fun`.abbas.replay.recorder.writer

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Scans a directory for leftover `*.replay.tmp` files and recovers only those that pass
 * [ReplayFileIntegrityChecker]. Never overwrites a valid final `.replay` file.
 */
class PendingReplayRecovery(
    private val checker: ReplayFileIntegrityChecker,
) {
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
            .filter { it.isFile && it.name.endsWith(".replay.tmp") }
            .sortedBy { it.name }
        if (temps.isEmpty()) return emptyList()

        return temps.map { temp -> recoverOne(directory, temp) }
    }

    private fun recoverOne(directory: File, temp: File): PendingReplayResult {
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

        return try {
            val options = if (finalFile.exists()) {
                arrayOf(StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } else {
                arrayOf(StandardCopyOption.ATOMIC_MOVE)
            }
            Files.move(temp.toPath(), finalFile.toPath(), *options)

            val recheck = checker.check(finalFile)
            if (recheck.isFailure) {
                val reason = recheck.exceptionOrNull()?.message ?: "final revalidation failed"
                return PendingReplayResult.Rejected(
                    tempFile = temp,
                    reason = "recovered file failed revalidation: $reason",
                    finalFile = finalFile,
                )
            }

            PendingReplayResult.Recovered(
                finalFile = finalFile,
                report = recheck.getOrThrow(),
            )
        } catch (error: AtomicMoveNotSupportedException) {
            PendingReplayResult.Rejected(
                tempFile = temp,
                reason = "atomic move unsupported; temp retained",
            )
        } catch (error: Exception) {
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

    /** Directory scan or recovery pipeline failed before/while processing temps. */
    data class Failed(
        val directory: File,
        val reason: String,
        val cause: Throwable? = null,
    ) : PendingReplayResult()
}
