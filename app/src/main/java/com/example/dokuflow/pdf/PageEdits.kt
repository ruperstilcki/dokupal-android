package com.example.dokuflow.pdf

/**
 * One page in an edited document: which source page it comes from and how much extra
 * clockwise rotation (0, 90, 180, 270) to apply on top of the page's own rotation.
 */
data class PageItem(val sourceIndex: Int, val rotation: Int = 0)

/** Pure operations behind the "Organize pages" screen. */
object PageEdits {

    fun initial(pageCount: Int): List<PageItem> = List(pageCount) { PageItem(it) }

    fun rotate(pages: List<PageItem>, selected: Set<Int>, degrees: Int): List<PageItem> =
        pages.map { if (it.sourceIndex in selected) it.copy(rotation = normalize(it.rotation + degrees)) else it }

    fun delete(pages: List<PageItem>, selected: Set<Int>): List<PageItem> =
        pages.filterNot { it.sourceIndex in selected }

    fun move(pages: List<PageItem>, from: Int, to: Int): List<PageItem> {
        if (from == to || from !in pages.indices || to !in pages.indices) return pages
        return pages.toMutableList().apply { add(to, removeAt(from)) }
    }

    /** Selected pages in their current on-screen order. */
    fun selectedInOrder(pages: List<PageItem>, selected: Set<Int>): List<PageItem> =
        pages.filter { it.sourceIndex in selected }

    fun isUnchanged(pages: List<PageItem>, pageCount: Int): Boolean = pages == initial(pageCount)

    private fun normalize(degrees: Int): Int = ((degrees % 360) + 360) % 360
}
