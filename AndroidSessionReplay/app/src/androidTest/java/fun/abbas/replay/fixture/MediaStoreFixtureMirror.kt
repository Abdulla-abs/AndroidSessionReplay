package `fun`.abbas.replay.fixture

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore
import java.io.File

/**
 * API 29+ MediaStore mirror. Kept in a separate class so API 28 devices never resolve
 * [MediaStore.Downloads] during fixture generation.
 */
internal object MediaStoreFixtureMirror {
    fun mirror(context: Context, files: List<File>, scenarioName: String) {
        val resolver = context.contentResolver
        val relativePath = "Download/asr-fixtures/$scenarioName"
        deleteExisting(resolver, scenarioName)

        for (file in files) {
            val mime = when {
                file.name.endsWith(".json") -> "application/json"
                file.name.endsWith(".replay") -> "application/octet-stream"
                else -> "application/octet-stream"
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("GenerationFailed: MediaStore insert failed for ${file.name}")
            resolver.openOutputStream(uri)?.use { output ->
                file.inputStream().use { input -> input.copyTo(output) }
            } ?: error("GenerationFailed: cannot open MediaStore stream for ${file.name}")
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        }
    }

    private fun deleteExisting(resolver: android.content.ContentResolver, scenarioName: String) {
        val projection = arrayOf(MediaStore.Downloads._ID)
        resolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            projection,
            "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
            arrayOf("%asr-fixtures/$scenarioName%"),
            null,
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads._ID)
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                resolver.delete(
                    ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id),
                    null,
                    null,
                )
            }
        }
    }
}
