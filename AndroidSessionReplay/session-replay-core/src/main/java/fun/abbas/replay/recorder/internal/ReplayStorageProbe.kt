package `fun`.abbas.replay.recorder.internal

import android.os.StatFs
import `fun`.abbas.replay.recorder.api.RecorderError
import java.io.File

fun interface ReplayStorageProbe {
    fun usableBytes(directory: File): Result<Long>
}

class AndroidReplayStorageProbe : ReplayStorageProbe {
    override fun usableBytes(directory: File): Result<Long> = runCatching {
        val stats = StatFs(directory.absolutePath)
        stats.availableBytes.coerceAtLeast(0L)
    }.recoverCatching { error ->
        throw RecorderError.StorageCheckFailed(
            "Failed to query usable space for ${directory.absolutePath}",
            error,
        )
    }
}

/**
 * Maps a probe result into a typed storage decision for start / runtime / finalize checks.
 */
fun requireUsableSpace(
    probe: ReplayStorageProbe,
    directory: File,
    requiredBytes: Long,
): Result<Long> {
    if (requiredBytes < 0L) {
        return Result.failure(
            RecorderError.InsufficientStorage(requiredBytes = requiredBytes, availableBytes = null),
        )
    }
    val usable = probe.usableBytes(directory)
    if (usable.isFailure) {
        val error = usable.exceptionOrNull()
        return Result.failure(
            when (error) {
                is RecorderError.StorageCheckFailed -> error
                else -> RecorderError.StorageCheckFailed(
                    error?.message ?: "Storage probe failed",
                    error,
                )
            },
        )
    }
    val available = usable.getOrThrow()
    if (available <= 0L && requiredBytes > 0L) {
        return Result.failure(
            RecorderError.InsufficientStorage(
                requiredBytes = requiredBytes,
                availableBytes = available,
            ),
        )
    }
    if (available < requiredBytes) {
        return Result.failure(
            RecorderError.InsufficientStorage(
                requiredBytes = requiredBytes,
                availableBytes = available,
            ),
        )
    }
    return Result.success(available)
}
