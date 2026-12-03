package com.example.dokuflow.data

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.example.dokuflow.office.DocumentFamily
import com.example.dokuflow.office.OfficeFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/** A document found in shared storage. [folder] is its path relative to the storage root. */
data class DeviceFile(
    val uri: Uri,
    val name: String,
    val sizeBytes: Long,
    val modified: Long,
    val folder: String?,
    val family: DocumentFamily,
)

/**
 * Lists every PDF and Office document on the device through the media index, which needs
 * "All files access" on Android 11+ (READ_EXTERNAL_STORAGE before that). Without it, the rest of
 * the app still works through the system file picker.
 */
class DeviceFiles(private val context: Context) {

    fun hasAccess(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }

    /** The system screen where the user grants "All files access" (Android 11+). */
    fun accessSettingsIntents(): List<Intent> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        listOf(
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.fromParts("package", context.packageName, null)),
            // Some devices only have the general list of apps.
            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
        )
    } else {
        emptyList()
    }

    /** All supported documents, newest first. Empty when access is missing. */
    suspend fun list(): List<DeviceFile> = withContext(Dispatchers.IO) {
        if (!hasAccess()) return@withContext emptyList()
        val collection = MediaStore.Files.getContentUri("external")
        val folderColumn = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) MediaStore.MediaColumns.RELATIVE_PATH else DATA_COLUMN
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.MIME_TYPE,
            folderColumn,
        )
        val selection = "(" + EXTENSIONS.joinToString(" OR ") { "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?" } + ")" +
            " AND ${MediaStore.MediaColumns.SIZE} > 0"
        val args = EXTENSIONS.map { "%.$it" }.toTypedArray()
        val files = mutableListOf<DeviceFile>()
        try {
            context.contentResolver.query(collection, projection, selection, args, "${MediaStore.MediaColumns.DATE_MODIFIED} DESC")?.use { c ->
                val id = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val name = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val size = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                val modified = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
                val mime = c.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                val folder = c.getColumnIndexOrThrow(folderColumn)
                while (c.moveToNext() && files.size < MAX_FILES) {
                    val displayName = c.getString(name) ?: continue
                    val location = c.getString(folder)?.let { folderOf(it) }
                    // Hidden folders hold app caches and thumbnails, not the user's documents.
                    if (location != null && location.split('/').any { it.startsWith('.') }) continue
                    files += DeviceFile(
                        uri = ContentUris.withAppendedId(collection, c.getLong(id)),
                        name = displayName,
                        sizeBytes = c.getLong(size),
                        modified = c.getLong(modified) * 1000,
                        folder = location,
                        family = OfficeFormat.familyOf(displayName, c.getString(mime)),
                    )
                }
            }
        } catch (_: RuntimeException) {
            // The media provider can refuse or fail; show what we have.
        }
        files
    }

    /** "Download/Reports" from a relative path ("Download/Reports/") or a full path (API 28). */
    private fun folderOf(value: String): String? {
        val trimmed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            value.trimEnd('/')
        } else {
            value.substringBeforeLast('/', "").removePrefix(Environment.getExternalStorageDirectory().path).trim('/')
        }
        return trimmed.takeIf { it.isNotEmpty() }
    }

    private companion object {
        /** MediaColumns.DATA, deprecated but the only folder column on Android 9. */
        const val DATA_COLUMN = "_data"
        const val MAX_FILES = 5000

        /** PDF and Office documents; plain text and CSV are left out (logs, exports, app data). */
        val EXTENSIONS: List<String> = (
            listOf("pdf") + OfficeFormat.entries
                .filter { it != OfficeFormat.TXT && it != OfficeFormat.CSV }
                .flatMap { it.extensions }
            ).map { it.lowercase(Locale.ROOT) }.distinct()
    }
}
