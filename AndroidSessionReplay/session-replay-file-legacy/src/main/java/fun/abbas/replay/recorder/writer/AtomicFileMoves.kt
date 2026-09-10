package `fun`.abbas.replay.recorder.writer

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Same-directory file publication for API 19 (minSdk 19 legacy line).
 *
 * Contract:
 * - No `java.nio.file.*` and no `android.system.Os`.
 * - Callers close/flush before publish; this helper only moves bytes/names.
 * - An in-process [lock] serializes concurrent publish attempts **in this process**.
 * - Legacy supports a **single-process writer** only; cross-process races are not
 *   POSIX-atomic. [moveIfAbsent] rejects an existing destination and never opens the
 *   destination with a truncating [FileOutputStream].
 * - [replace] never deletes an existing final before the new content is published.
 *   When a final already exists it is moved aside to `*.bak`, then restored on failure.
 * - An existing `*.bak` is preserved as `*.bak.previous` before the current final is
 *   moved to `*.bak`. On publish failure, [restoreAfterFailedReplace] prefers
 *   `*.bak.previous` (prior good bak) over the displaced final in `*.bak`.
 * - A crash after `final → final.bak` leaves a recoverable sibling; [PendingReplayRecovery]
 *   must restore it. [replace] refuses to delete backups when the final is absent.
 * - Failed publication must leave the temporary file for recovery.
 */
object AtomicFileMoves {
    private val lock = ReentrantLock()

    /**
     * Test seam: swap to simulate rename/copy failures without relying on filesystem quirks.
     * Production code must leave this as [RealFileOps].
     */
    @Volatile
    internal var ops: FileOps = RealFileOps

    fun replace(temp: File, finalFile: File) {
        replace(temp, finalFile, recoverOrphanBackup = false)
    }

    /**
     * @param recoverOrphanBackup when true (recovery only), orphan `*.bak` /
     * `*.bak.previous` without a final are kept until [temp] publishes successfully,
     * then removed. When false, that state is refused so callers run recovery first.
     */
    fun replace(temp: File, finalFile: File, recoverOrphanBackup: Boolean) {
        lock.withLock {
            requireSameDirectory(temp, finalFile)
            val bak = sibling(finalFile, PendingReplayRecovery.BAK_SUFFIX)
            val previous = sibling(finalFile, PendingReplayRecovery.PREVIOUS_BAK_SUFFIX)
            if (!ops.exists(finalFile) &&
                (ops.exists(bak) || ops.exists(previous)) &&
                !recoverOrphanBackup
            ) {
                val stale = if (ops.exists(bak)) bak else previous
                throw IOException(
                    "Stale backup present without final; run PendingReplayRecovery first: " +
                        stale.absolutePath,
                )
            }
            if (!ops.exists(finalFile)) {
                publishAbsent(temp, finalFile)
                if (recoverOrphanBackup) {
                    deleteIfPresent(bak)
                    deleteIfPresent(previous)
                }
                return
            }
            replaceExistingWithBackup(temp, finalFile, bak, previous)
        }
    }

    /**
     * Publishes [temp] to [finalFile] only when [finalFile] does not already exist.
     * In-process only; not POSIX atomic across processes.
     */
    fun moveIfAbsent(temp: File, finalFile: File) {
        lock.withLock {
            requireSameDirectory(temp, finalFile)
            if (ops.exists(finalFile)) {
                throw IOException("Destination already exists")
            }
            publishAbsent(temp, finalFile)
        }
    }

    private fun publishAbsent(temp: File, finalFile: File) {
        if (ops.rename(temp, finalFile)) {
            return
        }
        if (ops.exists(finalFile)) {
            throw IOException("Destination already exists")
        }
        // Never truncate [finalFile] directly. Stage via a sibling, then rename.
        val staged = sibling(finalFile, ".publish.tmp")
        try {
            if (ops.exists(staged) && !ops.delete(staged)) {
                throw IOException("Cannot clear publish staging file: ${staged.absolutePath}")
            }
            ops.copy(temp, staged)
            if (ops.exists(finalFile)) {
                ops.delete(staged)
                throw IOException("Destination already exists")
            }
            if (!ops.rename(staged, finalFile)) {
                ops.delete(staged)
                throw IOException(
                    "Cannot publish ${temp.absolutePath} to ${finalFile.absolutePath}",
                )
            }
            if (!ops.delete(temp)) {
                throw IOException(
                    "Published ${finalFile.absolutePath} but failed to delete temp ${temp.absolutePath}",
                )
            }
        } catch (error: Exception) {
            if (ops.exists(staged)) {
                ops.delete(staged)
            }
            // Keep [temp] for recovery; do not invent a destination.
            if (error is IOException) throw error
            throw IOException("Publish failed; temp retained at ${temp.absolutePath}", error)
        }
    }

    private fun replaceExistingWithBackup(
        temp: File,
        finalFile: File,
        bak: File,
        previous: File,
    ) {
        // Preserve any existing bak before displacing the current final into bak.
        if (ops.exists(bak)) {
            if (ops.exists(previous) && !ops.delete(previous)) {
                throw IOException("Cannot clear leftover previous backup: ${previous.absolutePath}")
            }
            if (!ops.rename(bak, previous)) {
                throw IOException(
                    "Cannot preserve existing backup as ${previous.absolutePath}",
                )
            }
        }

        if (!ops.rename(finalFile, bak)) {
            // Undo bak → previous if we moved it.
            if (ops.exists(previous) && !ops.exists(bak)) {
                ops.rename(previous, bak)
            }
            throw IOException(
                "Cannot move existing destination aside: ${finalFile.absolutePath}",
            )
        }
        try {
            if (ops.rename(temp, finalFile)) {
                deleteIfPresent(bak)
                deleteIfPresent(previous)
                return
            }
            ops.copy(temp, finalFile)
            if (!ops.delete(temp)) {
                deleteIfPresent(bak)
                deleteIfPresent(previous)
                throw IOException(
                    "Published ${finalFile.absolutePath} but failed to delete temp ${temp.absolutePath}",
                )
            }
            deleteIfPresent(bak)
            deleteIfPresent(previous)
        } catch (error: Exception) {
            restoreAfterFailedReplace(finalFile, bak, previous)
            if (error is IOException) throw error
            throw IOException(
                "Replace failed; prior good content restored, temp retained at ${temp.absolutePath}",
                error,
            )
        }
    }

    /**
     * Prefer [previous] (preserved valid bak) over [bak] (displaced final, may be corrupt).
     */
    private fun restoreAfterFailedReplace(finalFile: File, bak: File, previous: File) {
        if (ops.exists(finalFile) && !ops.delete(finalFile)) {
            throw IOException(
                "Publish failed and cannot remove partial final ${finalFile.absolutePath}; " +
                    "backups retained at ${bak.absolutePath} / ${previous.absolutePath}",
            )
        }
        if (ops.exists(previous)) {
            if (!ops.rename(previous, finalFile)) {
                throw IOException(
                    "Publish failed and cannot restore previous backup ${previous.absolutePath}",
                )
            }
            // Displaced final in bak is obsolete once previous is restored.
            deleteIfPresent(bak)
            return
        }
        if (!ops.rename(bak, finalFile)) {
            throw IOException(
                "Publish failed and cannot restore backup ${bak.absolutePath} to ${finalFile.absolutePath}",
            )
        }
    }

    private fun deleteIfPresent(file: File) {
        if (ops.exists(file)) {
            ops.delete(file)
        }
    }

    private fun requireSameDirectory(temp: File, finalFile: File) {
        val tempParent = temp.parentFile?.canonicalFile
        val finalParent = finalFile.parentFile?.canonicalFile
        if (tempParent == null || finalParent == null || tempParent != finalParent) {
            throw IOException(
                "Legacy publication requires same-directory temp and final " +
                    "(temp=${temp.absolutePath}, final=${finalFile.absolutePath})",
            )
        }
    }

    private fun sibling(file: File, suffix: String): File =
        File(file.parentFile, file.name + suffix)

    internal interface FileOps {
        fun exists(file: File): Boolean
        fun rename(from: File, to: File): Boolean
        fun delete(file: File): Boolean
        fun copy(from: File, to: File)
    }

    internal object RealFileOps : FileOps {
        override fun exists(file: File): Boolean = file.exists()

        override fun rename(from: File, to: File): Boolean = from.renameTo(to)

        override fun delete(file: File): Boolean = file.delete()

        override fun copy(from: File, to: File) {
            FileInputStream(from).use { input ->
                FileOutputStream(to).use { output ->
                    input.copyTo(output)
                    output.fd.sync()
                }
            }
        }
    }
}
