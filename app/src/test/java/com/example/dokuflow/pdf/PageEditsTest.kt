package com.example.dokuflow.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageEditsTest {

    private val four = PageEdits.initial(4)

    @Test
    fun rotateOnlySelectedAndWrapAround() {
        val rotated = PageEdits.rotate(four, setOf(1, 3), 90)
        assertEquals(listOf(0, 90, 0, 90), rotated.map { it.rotation })
        val back = PageEdits.rotate(rotated, setOf(1), -90)
        assertEquals(0, back[1].rotation)
        val full = (1..4).fold(four) { acc, _ -> PageEdits.rotate(acc, setOf(0), 90) }
        assertEquals(0, full[0].rotation)
        assertEquals(270, PageEdits.rotate(four, setOf(2), -90)[2].rotation)
    }

    @Test
    fun deleteSelected() {
        assertEquals(listOf(0, 2), PageEdits.delete(four, setOf(1, 3)).map { it.sourceIndex })
    }

    @Test
    fun moveReorders() {
        assertEquals(listOf(1, 2, 0, 3), PageEdits.move(four, 0, 2).map { it.sourceIndex })
        assertEquals(listOf(3, 0, 1, 2), PageEdits.move(four, 3, 0).map { it.sourceIndex })
        assertEquals(four, PageEdits.move(four, 1, 9))
    }

    @Test
    fun selectedInOrderFollowsCurrentOrder() {
        val moved = PageEdits.move(four, 3, 0)
        assertEquals(listOf(3, 1), PageEdits.selectedInOrder(moved, setOf(1, 3)).map { it.sourceIndex })
    }

    @Test
    fun unchangedDetection() {
        assertTrue(PageEdits.isUnchanged(four, 4))
        assertFalse(PageEdits.isUnchanged(PageEdits.rotate(four, setOf(0), 90), 4))
        assertFalse(PageEdits.isUnchanged(PageEdits.move(four, 0, 1), 4))
    }
}
