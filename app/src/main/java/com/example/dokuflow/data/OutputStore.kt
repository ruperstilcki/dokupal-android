package com.example.dokuflow.data

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import com.example.dokuflow.util.queryUriInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlin.coroutines.resume

/** A file DokuFlow created, as shown to the user afterwards. */
data class SavedFile(val uri: Uri, val displayName: String, val mimeType: String = OutputStore.PDF_MIME) {
    val isPdf: Boolean get() = mimeType == OutputStore.PDF_MIME
    val isText: Boolean get() = mimeType == "text/plain"
}

/**
 * Writes generated documents to `Download/DokuFlow`, where they are visible in every file
 * manager. Android 10+ uses MediaStore (no permission needed); Android 9 writes the file
 * directly and needs WRITE_EXTERNAL_STORAGE, which the UI requests first.
 */
class OutputStore(private val context: Context) {

    suspend fun savePdf(displayName: String, write: (OutputStream) -> Unit): SavedFile =
        saveFile(displayName, "pdf", PDF_MIME, write)

    /** Saves any file type into the DokuFlow folder; [extension] is added unless already present. */
    suspend fun saveFile(displayName: String, extension: String, mimeType: String, write: (OutputStream) -> Unit): SavedFile =
        withContext(Dispatchers.IO) {
            val name = sanitize(displayName).let { if (it.endsWith(".$extension", ignoreCase = true)) it else "$it.$extension" }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) saveViaMediaStore(name, mimeType, write) else saveLegacy(name, mimeType, write)
        }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun saveViaMediaStore(name: String, mimeType: String, write: (OutputStream) -> Unit): SavedFile {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(collection, values) ?: throw IOException("Could not create $name")
        try {
            val out = resolver.openOutputStream(uri) ?: throw IOException("Could not open $name")
            out.use(write)
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        } catch (t: Throwable) {
            resolver.delete(uri, null, null)
            throw t
        }
        // MediaStore may have renamed the file to avoid a clash, e.g. "Report (1).pdf".
        return SavedFile(uri, resolver.queryUriInfo(uri).displayName ?: name, mimeType)
    }

    @Suppress("DEPRECATION") // Public Downloads path is the documented way on API 28.
    private suspend fun saveLegacy(name: String, mimeType: String, write: (OutputStream) -> Unit): SavedFile {
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), FOLDER)
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Could not create $dir")
        val file = uniqueFile(dir, name)
        try {
            file.outputStream().use(write)
        } catch (t: Throwable) {
            file.delete()
            throw t
        }
        val uri = scan(file, mimeType) ?: Uri.fromFile(file)
        return SavedFile(uri, file.name, mimeType)
    }

    private suspend fun scan(file: File, mimeType: String): Uri? = suspendCancellableCoroutine { cont ->
        MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), arrayOf(mimeType)) { _, uri ->
            cont.resume(uri)
        }
    }

    private fun uniqueFile(dir: File, name: String): File {
        val base = name.substringBeforeLast('.')
        val ext = name.substringAfterLast('.', "pdf")
        var candidate = File(dir, name)
        var n = 1
        while (candidate.exists()) candidate = File(dir, "$base (${n++}).$ext")
        return candidate
    }

    private fun sanitize(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), "_").trim().take(120).ifEmpty { "Document" }

    companion object {
        const val FOLDER = "DokuFlow"
        const val PDF_MIME = "application/pdf"

        /** "Report.pdf" -> "Report" */
        fun baseName(displayName: String): String =
            displayName.removeSuffix(".pdf").removeSuffix(".PDF").ifBlank { "Document" }
    }
}
