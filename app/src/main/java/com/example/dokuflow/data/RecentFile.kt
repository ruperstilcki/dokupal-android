package com.example.dokuflow.data

import kotlinx.serialization.Serializable

/**
 * A document the user opened recently.
 *
 * @property uri content:// URI as a string (the identity of the entry).
 * @property persistable whether DokuFlow holds a persisted read grant, i.e. the file can be
 *   reopened after the app process dies. Files received from other apps usually only come with a
 *   temporary grant.
 * @property lastPage zero-based page the user was reading when they left the document.
 * @property bookmarks zero-based pages the user bookmarked, ascending.
 * @property favorite starred by the user: shown under Favorites and never dropped from the list
 *   automatically.
 * @property mimeType type reported by the provider when the file was opened; with [name] it
 *   decides which viewer opens the file.
 */
@Serializable
data class RecentFile(
    val uri: String,
    val name: String,
    val sizeBytes: Long? = null,
    val lastOpened: Long,
    val persistable: Boolean,
    val lastPage: Int = 0,
    val pageCount: Int? = null,
    val bookmarks: List<Int> = emptyList(),
    val mimeType: String? = null,
    val favorite: Boolean = false,
)
