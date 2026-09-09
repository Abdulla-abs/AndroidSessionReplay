package `fun`.abbas.replay.recorder

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException

/**
 * Export finished `.replay` / `.replay.enc` out of app-private storage (needed for
 * non-debuggable release APKs where `run-as` / adb pull of cache is unavailable).
 *
 * Never attaches PAK to the same Intent or destination URI.
 */
object DemoReplayFileExport {
    fun authority(context: Context): String =
        "${context.packageName}.replay.fileprovider"

    fun contentUri(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context, authority(context), file)

    fun share(context: Context, file: File) {
        require(file.isFile) { "Replay file missing: ${file.absolutePath}" }
        val uri = contentUri(context, file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/octet-stream"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            clipData = ClipData.newUri(context.contentResolver, file.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, "Export replay file"))
    }

    @Throws(IOException::class)
    fun copyToUri(context: Context, source: File, destination: Uri) {
        require(source.isFile) { "Replay file missing: ${source.absolutePath}" }
        context.contentResolver.openOutputStream(destination)?.use { out ->
            source.inputStream().use { input -> input.copyTo(out) }
        } ?: throw IOException("Unable to open destination: $destination")
    }
}
