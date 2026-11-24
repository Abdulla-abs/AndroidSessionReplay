package `fun`.abbas.replay.sdk

import `fun`.abbas.replay.format.VisualCompletion
import `fun`.abbas.replay.format.VisualEncryptionProvider
import `fun`.abbas.replay.format.VisualKeyRequired
import `fun`.abbas.replay.format.VisualRecordingReader
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** Same-directory publication and recovery are serialized within this process. */
internal object PendingVisualFiles {
    private const val PREFIX = "replay-"
    private const val SUFFIX = ".vsc3.pending"
    private const val ENCRYPTED_SUFFIX = ".vsc3.enc.pending"
    private val active = HashSet<File>()

    @Synchronized
    fun reserve(directory: File, encrypted: Boolean): File {
        val parent = directory.canonicalFile
        if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) throw IOException("Cannot create replay directory")
        return File.createTempFile(PREFIX, if (encrypted) ENCRYPTED_SUFFIX else SUFFIX, parent).also { active += it }
    }

    @Synchronized
    fun release(file: File) {
        active -= file
    }

    @Synchronized
    fun publish(pending: File): File {
        val file = File(pending.parentFile, pending.name.removeSuffix(".pending"))
        if (file.exists() || !pending.renameTo(file)) throw IOException("Cannot publish replay file")
        return file
    }

    fun recover(directory: File, encryption: VisualEncryptionProvider?): List<VisualRecoveryResult> =
        directory.canonicalFile.listFiles { file ->
            file.isFile && file.name.startsWith(PREFIX) &&
                (file.name.endsWith(SUFFIX) || file.name.endsWith(ENCRYPTED_SUFFIX))
        }.orEmpty().mapNotNull { file ->
            synchronized(this) {
                if (!file.exists() || !active.add(file)) return@mapNotNull null
            }
            try {
                val provider = if (file.name.endsWith(ENCRYPTED_SUFFIX) || VisualRecordingReader.requiresKey(file)) {
                    encryption ?: throw VisualKeyRequired()
                } else null
                val (completion, committedBytes) = VisualRecordingReader.openForRecovery(file, provider).use {
                    it.completion to it.committedBytes
                }
                RandomAccessFile(file, "rw").use {
                    if (completion == VisualCompletion.RecoveredPartial) it.setLength(committedBytes)
                    it.fd.sync()
                }
                VisualRecoveryResult.Published(publish(file), completion)
            } catch (error: IOException) {
                VisualRecoveryResult.Rejected(file, error)
            } finally {
                release(file)
            }
        }
}
