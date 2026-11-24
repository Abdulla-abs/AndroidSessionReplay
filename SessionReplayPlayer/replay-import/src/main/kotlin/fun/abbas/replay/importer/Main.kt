package `fun`.abbas.replay.importer

import `fun`.abbas.session_replay_player.replay.crypto.ReplayEnvelopeError
import `fun`.abbas.session_replay_player.replay.crypto.ReplayEnvelopeErrorMapper
import `fun`.abbas.session_replay_player.replay.crypto.ReplayPortableKey
import `fun`.abbas.session_replay_player.replay.decoder.ReplayDecodeError
import `fun`.abbas.session_replay_player.replay.source.ReplayContainerDetector
import `fun`.abbas.session_replay_player.replay.source.ReplayContainerKind
import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import kotlin.system.exitProcess
import kotlinx.coroutines.runBlocking

fun main(args: Array<String>) {
    if (args.size == 1 && args[0] == "--help") {
        println(USAGE)
        return
    }
    if (args.size != 2 && (args.size != 4 || args[2] != "--key-file")) {
        System.err.println(USAGE)
        exitProcess(2)
    }
    val source = File(args[0])
    val destination = File(args[1])
    try {
        val key = when {
            args.size == 4 -> readKeyFile(File(args[3]))
            ReplayContainerDetector.detect(source) == ReplayContainerKind.EncryptedEnvelopeV1 -> {
                val chars = System.console()?.readPassword("Portable access key: ")
                    ?: throw ReplayEnvelopeError.PortableKeyRequired()
                decodeKey(chars)
            }
            else -> null
        }
        val report = key.use { runBlocking { LegacyReplayImporter.convert(source, destination, it) } }
        println("Wrote ${destination.absolutePath} with ${report.scenes} scene timestamps and ${report.events} events.")
        if (report.encrypted) println("The converted file uses the same portable access key.")
        if (report.unavailableImageResources > 0 || report.imagesWithoutReference) {
            println("Placeholders represent missing source images. Inline resources unavailable: ${report.unavailableImageResources}.")
        }
        if (report.framesWithoutVisualState > 0) {
            println("${report.framesWithoutVisualState} historical frames supplied no reconstructable visual state.")
        }
        if (report.estimatedTextAppearance) println("Text appearance is estimated from legacy bounds and density.")
    } catch (error: Exception) {
        val message = when (error) {
            is ReplayEnvelopeError.PortableKeyRequired -> "Portable access key required. Use --key-file PATH in non-interactive runs."
            is ReplayEnvelopeError, is ReplayDecodeError -> ReplayEnvelopeErrorMapper.map(error)
            is FileAlreadyExistsException -> "Output already exists"
            else -> error.message ?: "Conversion failed"
        }
        System.err.println(message)
        exitProcess(1)
    }
}

private fun readKeyFile(file: File): ReplayPortableKey {
    val bytes = file.inputStream().use { it.readNBytes(65) }
    try {
        if (bytes.size > 64) throw IOException("Invalid portable key file")
        var end = bytes.size
        while (end > 0 && (bytes[end - 1] == 10.toByte() || bytes[end - 1] == 13.toByte())) end--
        return decodeKey(CharArray(end) { bytes[it].toInt().toChar() })
    } finally {
        bytes.fill(0)
    }
}

private fun decodeKey(chars: CharArray): ReplayPortableKey =
    try {
        ReplayPortableKey.decodeBase64Url(chars).getOrThrow()
    } finally {
        chars.fill('\u0000')
    }

private const val USAGE = "Usage: replay-import INPUT OUTPUT [--key-file PATH]"
