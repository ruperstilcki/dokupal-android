package com.example.dokuflow.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecentFilesTest {

    private fun file(id: Int, opened: Long = id.toLong(), persistable: Boolean = true) = RecentFile(
        uri = "content://docs/$id",
        name = "doc$id.pdf",
        lastOpened = opened,
        persistable = persistable,
    )

    @Test
    fun upsert_addsNewEntryOnTop() {
        val result = RecentFiles.upsert(listOf(file(1), file(2)).sortedByDescending { it.lastOpened }, file(3))
        assertEquals(listOf("content://docs/3", "content://docs/2", "content://docs/1"), result.files.map { it.uri })
        assertTrue(result.evicted.isEmpty())
    }

    @Test
    fun upsert_reopenedEntryMovesToTopWithoutDuplicate() {
        val current = listOf(file(3), file(2), file(1))
        val result = RecentFiles.upsert(current, file(1, opened = 10))
        assertEquals(listOf("content://docs/1", "content://docs/3", "content://docs/2"), result.files.map { it.uri })
        assertEquals(3, result.files.size)
    }

    @Test
    fun upsert_keepsReadingPositionAndPersistedGrant() {
        val existing = file(1).copy(lastPage = 7, pageCount = 20, sizeBytes = 1234, persistable = true)
        val reopened = file(1, opened = 99, persistable = false)
        val merged = RecentFiles.upsert(listOf(existing), reopened).files.single()
        assertEquals(7, merged.lastPage)
        assertEquals(20, merged.pageCount)
        assertEquals(1234L, merged.sizeBytes)
        assertTrue(merged.persistable)
        assertEquals(99L, merged.lastOpened)
    }

    @Test
    fun upsert_capsListAndReportsEvicted() {
        val current = (1..5).map { file(it) }.sortedByDescending { it.lastOpened }
        val result = RecentFiles.upsert(current, file(6), maxEntries = 5)
        assertEquals(5, result.files.size)
        assertEquals("content://docs/6", result.files.first().uri)
        assertEquals(listOf("content://docs/1"), result.evicted.map { it.uri })
    }

    @Test
    fun upsert_neverEvictsFavorites() {
        val oldFavorite = file(1).copy(favorite = true)
        val current = (listOf(oldFavorite) + (2..5).map { file(it) }).sortedByDescending { it.lastOpened }
        val result = RecentFiles.upsert(current, file(6), maxEntries = 4)
        assertTrue(result.files.any { it.uri == "content://docs/1" })
        assertEquals(listOf("content://docs/2"), result.evicted.map { it.uri })
        assertEquals(5, result.files.size)
    }

    @Test
    fun upsert_keepsFavoriteFlagWhenReopened() {
        val existing = file(1).copy(favorite = true)
        assertTrue(RecentFiles.upsert(listOf(existing), file(1, opened = 9)).files.single().favorite)
        assertTrue(RecentFiles.toggleFavorite(file(2)).favorite)
    }

    @Test
    fun remove_dropsOnlyMatchingUri() {
        val result = RecentFiles.remove(listOf(file(1), file(2)), "content://docs/1")
        assertEquals(listOf("content://docs/2"), result.map { it.uri })
    }

    @Test
    fun update_transformsOnlyMatchingEntry() {
        val result = RecentFiles.update(listOf(file(1), file(2)), "content://docs/2") { it.copy(lastPage = 4) }
        assertEquals(0, result[0].lastPage)
        assertEquals(4, result[1].lastPage)
    }

    @Test
    fun upsert_keepsBookmarks() {
        val existing = file(1).copy(bookmarks = listOf(2, 9))
        val result = RecentFiles.upsert(listOf(existing), file(1, opened = 50))
        assertEquals(listOf(2, 9), result.files.single().bookmarks)
    }

    @Test
    fun toggleBookmark_addsSortedAndRemoves() {
        var f = file(1)
        f = RecentFiles.toggleBookmark(f, 5)
        f = RecentFiles.toggleBookmark(f, 1)
        assertEquals(listOf(1, 5), f.bookmarks)
        f = RecentFiles.toggleBookmark(f, 5)
        assertEquals(listOf(1), f.bookmarks)
    }
}
