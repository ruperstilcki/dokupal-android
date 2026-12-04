package com.example.dokuflow.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import com.example.dokuflow.R
import com.example.dokuflow.util.queryUriInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Entry point for opening documents and keeping the recent list consistent with the
 * URI permissions DokuFlow holds (Android caps persisted grants per app, so dropped
 * entries release theirs).
 */
class DocumentLibrary(
    private val context: Context,
    private val repository: RecentFilesRepository,
) {
    val recentFiles: Flow<List<RecentFile>> = repository.recentFiles

    /** Registers a newly opened [uri] (from the picker or another app) and returns its entry. */
    suspend fun open(uri: Uri): RecentFile = withContext(Dispatchers.IO) {
        val persistable = takeReadPermission(uri)
        val info = context.contentResolver.queryUriInfo(uri)
        val mimeType = try {
            context.contentResolver.getType(uri)
        } catch (_: RuntimeException) {
            null
        }
        val entry = RecentFile(
            uri = uri.toString(),
            name = info.displayName ?: context.getString(R.string.default_document_name),
            sizeBytes = info.sizeBytes,
            lastOpened = System.currentTimeMillis(),
            persistable = persistable,
            mimeType = mimeType,
        )
        val result = repository.upsert(entry)
        result.evicted.forEach(::releasePermission)
        result.files.firstOrNull { it.uri == entry.uri } ?: entry
    }

    /** The entry for [uri] as it changes (null if it is not in the list). */
    fun file(uri: String): Flow<RecentFile?> = recentFiles.map { files -> files.firstOrNull { it.uri == uri } }

    suspend fun toggleBookmark(uri: String, page: Int) {
        repository.update(uri) { RecentFiles.toggleBookmark(it, page) }
    }

    suspend fun toggleFavorite(uri: String) {
        repository.update(uri) { RecentFiles.toggleFavorite(it) }
    }

    /** Moves an existing entry to the top of the list and returns it (null if unknown). */
    suspend fun touch(uri: String): RecentFile? {
        repository.update(uri) { it.copy(lastOpened = System.currentTimeMillis()) }
        return repository.find(uri)
    }

    suspend fun saveProgress(uri: String, page: Int, pageCount: Int?) {
        repository.update(uri) { it.copy(lastPage = page, pageCount = pageCount ?: it.pageCount) }
    }

    suspend fun forget(uri: String) {
        val file = repository.find(uri)
        repository.remove(uri)
        if (file != null) releasePermission(file)
    }

    suspend fun forgetAll() {
        repository.clear().forEach(::releasePermission)
    }

    private fun takeReadPermission(uri: Uri): Boolean {
        val resolver = context.contentResolver
        return try {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            true
        } catch (_: SecurityException) {
            // The sender did not offer a persistable grant; fall back to what we may already hold.
            resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
        }
    }

    private fun releasePermission(file: RecentFile) {
        if (!file.persistable) return
        try {
            context.contentResolver.releasePersistableUriPermission(
                file.uri.toUri(),
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        } catch (_: SecurityException) {
            // Already gone.
        }
    }
}
