package com.example.dokuflow.data

/** Pure list operations for the recent-files list, kept free of Android types so they are unit-testable. */
object RecentFiles {
    const val MAX_ENTRIES = 50

    /** [files] is the new list (most recent first); [evicted] are entries pushed out by the size cap. */
    data class UpsertResult(val files: List<RecentFile>, val evicted: List<RecentFile>)

    /**
     * Inserts [entry] or replaces the entry with the same URI, then sorts by [RecentFile.lastOpened]
     * descending and caps the list at [maxEntries].
     *
     * Information the caller may not know is carried over from the existing entry: the reading
     * position, bookmarks, the page count, the file size, the MIME type, and whether a persisted grant is held.
     */
    fun upsert(
        current: List<RecentFile>,
        entry: RecentFile,
        maxEntries: Int = MAX_ENTRIES,
    ): UpsertResult {
        val existing = current.firstOrNull { it.uri == entry.uri }
        val merged = if (existing == null) {
            entry
        } else {
            entry.copy(
                persistable = entry.persistable || existing.persistable,
                lastPage = existing.lastPage,
                bookmarks = existing.bookmarks,
                pageCount = entry.pageCount ?: existing.pageCount,
                sizeBytes = entry.sizeBytes ?: existing.sizeBytes,
                mimeType = entry.mimeType ?: existing.mimeType,
            )
        }
        val sorted = (current.filterNot { it.uri == entry.uri } + merged)
            .sortedByDescending { it.lastOpened }
        return UpsertResult(files = sorted.take(maxEntries), evicted = sorted.drop(maxEntries))
    }

    /** Adds [page] to the bookmarks of [file], or removes it if already bookmarked. */
    fun toggleBookmark(file: RecentFile, page: Int): RecentFile =
        file.copy(
            bookmarks = if (page in file.bookmarks) file.bookmarks - page else (file.bookmarks + page).sorted(),
        )

    fun remove(current: List<RecentFile>, uri: String): List<RecentFile> =
        current.filterNot { it.uri == uri }

    fun update(
        current: List<RecentFile>,
        uri: String,
        transform: (RecentFile) -> RecentFile,
    ): List<RecentFile> = current.map { if (it.uri == uri) transform(it) else it }
}
