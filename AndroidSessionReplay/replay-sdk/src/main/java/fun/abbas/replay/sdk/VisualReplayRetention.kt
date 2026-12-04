package `fun`.abbas.replay.sdk

import java.io.File

/** Limits apply only to files explicitly acknowledged as collected by the host. */
data class VisualReplayRetentionPolicy(
    val maxAgeMillis: Long = 7L * 24 * 60 * 60 * 1_000,
    val maxFiles: Int = 20,
    val maxTotalBytes: Long = 512L * 1024 * 1024,
) {
    init { require(maxAgeMillis >= 0 && maxFiles >= 0 && maxTotalBytes >= 0) }
}

data class VisualReplayRetentionPlan(
    val deletionCandidates: List<File>,
    val retainedAcknowledgedFiles: Int,
    val retainedAcknowledgedBytes: Long,
)

/**
 * Opt-in planning only: never deletes files and is never invoked by recording/startup.
 * The host supplies its persisted acknowledgement index, avoiding a historical directory scan.
 * Exporting a copy is NOT acknowledgement of collection. Plan each managed directory separately;
 * limits are per directory, not a combined quota for originals and exported copies.
 */
object VisualReplayRetention {
    fun plan(
        directory: File,
        acknowledgedFileNames: Set<String>,
        policy: VisualReplayRetentionPolicy,
        nowMillis: Long = System.currentTimeMillis(),
    ): VisualReplayRetentionPlan {
        require(nowMillis >= 0)
        val parent = directory.canonicalFile
        data class Entry(val file: File, val modified: Long, val bytes: Long)
        val entries = acknowledgedFileNames.mapNotNull { name ->
            if (name.contains('/') || name.contains('\\') || !name.startsWith("replay-") ||
                !(name.endsWith(".vsc3") || name.endsWith(".vsc3.enc"))) return@mapNotNull null
            val file = File(parent, name)
            // Exclude aliases/symlinks and pending files, including paths outside this directory.
            if (file.canonicalFile != file || !file.isFile) return@mapNotNull null
            Entry(file, file.lastModified(), file.length())
        }.sortedWith(compareByDescending<Entry> { it.modified }.thenBy { it.file.name })
        val delete = ArrayList<File>()
        var retained = 0
        var bytes = 0L
        var quotaReached = false
        for (entry in entries) {
            val expired = entry.modified <= nowMillis && nowMillis - entry.modified > policy.maxAgeMillis
            if (expired || quotaReached || retained >= policy.maxFiles || entry.bytes > policy.maxTotalBytes - bytes) {
                delete += entry.file
                // Retain a newest prefix rather than fitting smaller, older files around a large one.
                quotaReached = true
            } else {
                retained++
                bytes += entry.bytes
            }
        }
        return VisualReplayRetentionPlan(delete.asReversed(), retained, bytes)
    }
}
