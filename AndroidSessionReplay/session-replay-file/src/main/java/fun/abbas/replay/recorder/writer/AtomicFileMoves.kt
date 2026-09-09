package `fun`.abbas.replay.recorder.writer

import android.annotation.SuppressLint
import android.os.Build
import android.system.ErrnoException
import android.system.Os
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Atomic same-directory moves compatible with minSdk 24.
 *
 * - [replace]: overwrites destination (finalize / plaintext recovery).
 * - [moveIfAbsent]: fails if destination exists — safe for encrypted recovery under races.
 *
 * NIO APIs are API 26+; [useNioMoves] gates them at runtime (Os.link/rename on API 24–25 ART).
 * Lint cannot prove the gate, so NewApi is suppressed here intentionally.
 */
@SuppressLint("NewApi")
object AtomicFileMoves {
    fun replace(temp: File, finalFile: File) {
        if (useNioMoves()) {
            try {
                Files.move(
                    temp.toPath(),
                    finalFile.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (error: AtomicMoveNotSupportedException) {
                try {
                    Files.move(
                        temp.toPath(),
                        finalFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                } catch (fallback: Exception) {
                    throw IOException("Atomic move unsupported", error)
                }
            }
        } else {
            try {
                Os.rename(temp.absolutePath, finalFile.absolutePath)
            } catch (error: ErrnoException) {
                throw IOException("Atomic rename failed: ${error.message}", error)
            }
        }
    }

    /**
     * Publishes [temp] to [finalFile] only when [finalFile] does not already exist.
     * Must not call [replace]: POSIX rename and REPLACE_EXISTING would clobber a racing final.
     *
     * The exists() check is a fast path only; [nioMoveIfAbsent] / link must still fail if a
     * racer creates [finalFile] between the check and the publish.
     */
    fun moveIfAbsent(temp: File, finalFile: File) {
        if (finalFile.exists()) {
            throw IOException("Destination already exists")
        }
        if (useNioMoves()) {
            nioMoveIfAbsent(temp, finalFile)
            return
        }
        // API 24–25 device: Os.rename overwrites; link+remove fails with EEXIST if final exists.
        try {
            Os.link(temp.absolutePath, finalFile.absolutePath)
        } catch (error: ErrnoException) {
            throw IOException("Atomic move-if-absent failed: ${error.message}", error)
        }
        try {
            Os.remove(temp.absolutePath)
        } catch (error: ErrnoException) {
            throw IOException("Published final but failed to remove temp: ${error.message}", error)
        }
    }

    private fun nioMoveIfAbsent(temp: File, finalFile: File) {
        try {
            Files.move(
                temp.toPath(),
                finalFile.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (error: FileAlreadyExistsException) {
            throw IOException("Destination already exists", error)
        } catch (error: AtomicMoveNotSupportedException) {
            // Windows temp volumes often lack ATOMIC_MOVE; still omit REPLACE_EXISTING.
            try {
                Files.move(temp.toPath(), finalFile.toPath())
            } catch (exists: FileAlreadyExistsException) {
                throw IOException("Destination already exists", exists)
            } catch (fallback: Exception) {
                throw IOException("Atomic move unsupported", error)
            }
        }
    }

    /**
     * API 26+ devices, or local JVM unit-test hosts (stub SDK_INT but real java.nio.file).
     * Real API 24–25 ART keeps reporting Dalvik and uses the Os fallbacks.
     */
    private fun useNioMoves(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) return true
        val vm = System.getProperty("java.vm.name").orEmpty()
        return !vm.contains("Dalvik", ignoreCase = true)
    }
}
