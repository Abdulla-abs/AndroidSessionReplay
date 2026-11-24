package `fun`.abbas.replay.format

import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.SecureRandom

/** Supplies a fresh, independently owned AEAD context for this file's salt. */
interface VisualEncryptionProvider {
    fun isSupported(): Boolean
    fun open(salt: ByteArray): VisualAead
}

/** Implements the AES-256-GCM suite with 12-byte nonces and 16-byte tags. */
interface VisualAead : Closeable {
    fun seal(nonce: ByteArray, aad: ByteArray, plaintext: ByteArray): ByteArray
    fun open(nonce: ByteArray, aad: ByteArray, ciphertext: ByteArray): ByteArray
}

class VisualKeyRequired : IOException("This encrypted visual replay needs a portable access key")
class VisualAuthenticationFailed(cause: Throwable? = null) :
    IOException("Visual replay authentication failed. Check the access key and file integrity.", cause)
class VisualEncryptedTruncated : IOException("Encrypted replay was truncated before any authenticated commit")

internal const val FILE_SALT_BYTES = 32
internal const val AUTH_TAG_BYTES = 16
internal const val ENCRYPTED_BLOCK_OVERHEAD = 2 * AUTH_TAG_BYTES
internal const val ENCRYPTED_HEADER_BYTES = 8 + FILE_SALT_BYTES + AUTH_TAG_BYTES

/**
 * Each derived file key has separate nonce domains for the file header, block framing and body.
 * Block addresses are strictly increasing on the append-only writer and also enter the AAD.
 */
internal class ProtectedVisualBlocks private constructor(
    private val header: ByteArray,
    private val cipher: VisualAead,
) : Closeable {
    private val noData = ByteArray(0)

    fun write(file: RandomAccessFile, blockHeader: ByteArray, body: ByteArray) {
        val offset = file.filePointer
        val aad = blockAad(offset, blockHeader)
        val tag = cipher.seal(nonce(1, offset), aad, noData)
        val ciphertext = cipher.seal(nonce(2, offset), aad, body)
        check(tag.size == AUTH_TAG_BYTES && ciphertext.size == body.size + AUTH_TAG_BYTES)
        file.write(blockHeader)
        file.write(tag)
        file.write(ciphertext)
    }

    fun verifyFraming(offset: Long, blockHeader: ByteArray, tag: ByteArray) {
        if (cipher.open(nonce(1, offset), blockAad(offset, blockHeader), tag).isNotEmpty()) {
            throw VisualAuthenticationFailed()
        }
    }

    fun openBody(offset: Long, blockHeader: ByteArray, ciphertext: ByteArray): ByteArray =
        cipher.open(nonce(2, offset), blockAad(offset, blockHeader), ciphertext)

    override fun close() = cipher.close()

    private fun blockAad(offset: Long, blockHeader: ByteArray): ByteArray =
        ByteBuffer.allocate(header.size + 8 + blockHeader.size).put(header).putLong(offset).put(blockHeader).array()

    companion object {
        fun writeHeader(file: RandomAccessFile, provider: VisualEncryptionProvider, magic: ByteArray): ProtectedVisualBlocks {
            val salt = ByteArray(FILE_SALT_BYTES).also(SecureRandom()::nextBytes)
            val header = magic + salt
            val cipher = provider.open(salt)
            try {
                val tag = cipher.seal(nonce(0, 0), header, ByteArray(0))
                check(tag.size == AUTH_TAG_BYTES)
                file.write(header)
                file.write(tag)
                return ProtectedVisualBlocks(header, cipher)
            } catch (error: Exception) {
                cipher.close()
                throw error
            }
        }

        fun readHeader(file: RandomAccessFile, provider: VisualEncryptionProvider, magic: ByteArray): ProtectedVisualBlocks {
            if (file.length() < ENCRYPTED_HEADER_BYTES) throw VisualEncryptedTruncated()
            val salt = ByteArray(FILE_SALT_BYTES).also(file::readFully)
            val tag = ByteArray(AUTH_TAG_BYTES).also(file::readFully)
            val header = magic + salt
            val cipher = provider.open(salt)
            try {
                if (cipher.open(nonce(0, 0), header, tag).isNotEmpty()) throw VisualAuthenticationFailed()
                return ProtectedVisualBlocks(header, cipher)
            } catch (error: Exception) {
                cipher.close()
                throw error
            }
        }

        private fun nonce(domain: Int, offset: Long): ByteArray =
            ByteBuffer.allocate(12).putInt(domain).putLong(offset).array()
    }
}

internal class VisualBlockInput private constructor(
    private val file: RandomAccessFile,
    val legacy: Boolean,
    val revision: VisualFormatRevision,
    private val protection: ProtectedVisualBlocks?,
) : Closeable {
    val encrypted get() = protection != null
    val headerBytes get() = if (encrypted) ENCRYPTED_HEADER_BYTES.toLong() else magic.size.toLong()
    val overhead get() = if (encrypted) ENCRYPTED_BLOCK_OVERHEAD else 0
    val filePointer get() = file.filePointer
    fun length() = file.length()
    fun seek(offset: Long) = file.seek(offset)
    fun readUnsignedByte() = file.readUnsignedByte()
    fun readBlock(end: Long) = file.readBlock(end, protection)

    override fun close() {
        try {
            file.close()
        } finally {
            protection?.close()
        }
    }

    companion object {
        fun open(path: File, encryption: VisualEncryptionProvider?): VisualBlockInput {
            val file = RandomAccessFile(path, "r")
            try {
                val header = ByteArray(magic.size)
                try {
                    file.readFully(header)
                } catch (error: EOFException) {
                    if (encryption != null) throw VisualEncryptedTruncated()
                    throw error
                }
                val encryptedRevision = VisualFormatRevision.entries.firstOrNull { header.contentEquals(it.encryptedMagic) }
                if (encryptedRevision != null) {
                    val provider = encryption ?: throw VisualKeyRequired()
                    val protection = ProtectedVisualBlocks.readHeader(file, provider, header)
                    return VisualBlockInput(file, legacy = false, encryptedRevision, protection)
                }
                if (encryption != null) throw VisualAuthenticationFailed()
                val legacy = header.contentEquals(legacyMagic)
                val revision = if (legacy) VisualFormatRevision.V1 else {
                    VisualFormatRevision.entries.firstOrNull { header.contentEquals(it.plainMagic) }
                        ?: throw CorruptReplay("Invalid VSC3 header")
                }
                return VisualBlockInput(file, legacy, revision, null)
            } catch (error: Exception) {
                file.close()
                throw error
            }
        }
    }
}
