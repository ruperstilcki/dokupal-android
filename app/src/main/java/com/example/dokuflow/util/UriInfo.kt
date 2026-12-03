package com.example.dokuflow.util

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns

data class UriInfo(val displayName: String?, val sizeBytes: Long?)

/**
 * Reads the display name and size a document provider reports for [uri].
 * Providers are third-party code, so any failure falls back to "unknown" instead of crashing.
 */
fun ContentResolver.queryUriInfo(uri: Uri): UriInfo {
    var name: String? = null
    var size: Long? = null
    try {
        query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIndex >= 0 && !cursor.isNull(nameIndex)) name = cursor.getString(nameIndex)
                    val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) size = cursor.getLong(sizeIndex)
                }
            }
    } catch (_: RuntimeException) {
        // SecurityException, IllegalArgumentException, provider crashes... -> unknown metadata.
    }
    val fallbackName = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
    return UriInfo(displayName = name?.takeIf { it.isNotBlank() } ?: fallbackName, sizeBytes = size)
}
