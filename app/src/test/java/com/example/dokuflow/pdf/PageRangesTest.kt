package com.example.dokuflow.pdf

import com.example.dokuflow.pdf.PageRanges.Reason
import com.example.dokuflow.pdf.PageRanges.Result
import org.junit.Assert.assertEquals
import org.junit.Test

class PageRangesTest {

    private fun ok(input: String, pageCount: Int = 20) = (PageRanges.parse(input, pageCount) as Result.Ok).ranges
    private fun error(input: String, pageCount: Int = 20) = PageRanges.parse(input, pageCount) as Result.Error

    @Test
    fun singlePagesAndRanges() {
        assertEquals(listOf(0..2, 4..4, 7..9), ok("1-3, 5, 8-10"))
    }

    @Test
    fun toleratesSpacesSemicolonsAndEnDash() {
        assertEquals(listOf(0..2, 4..4, 7..9), ok(" 1 - 3 ; 5   8–10 "))
    }

    @Test
    fun openEndedRanges() {
        assertEquals(listOf(14..19), ok("15-"))
        assertEquals(listOf(0..2), ok("-3"))
    }

    @Test
    fun keepsTypedOrder() {
        assertEquals(listOf(9..9, 0..0), ok("10, 1"))
    }

    @Test
    fun errors() {
        assertEquals(Reason.EMPTY, error("   ").reason)
        assertEquals(Reason.SYNTAX, error("a-3").reason)
        assertEquals(Reason.SYNTAX, error("1-2-3").reason)
        assertEquals(Reason.SYNTAX, error("-").reason)
        assertEquals(Reason.OUT_OF_BOUNDS, error("0").reason)
        assertEquals(Reason.OUT_OF_BOUNDS, error("19-21").reason)
        assertEquals("19-21", error("1, 19-21").token)
        assertEquals(Reason.REVERSED, error("5-2").reason)
    }

    @Test
    fun formatCompactsConsecutivePages() {
        assertEquals("1-3, 5, 9-10", PageRanges.format(listOf(0, 1, 2, 4, 8, 9)))
        assertEquals("7", PageRanges.format(listOf(6)))
        assertEquals("", PageRanges.format(emptyList()))
        assertEquals("3, 1", PageRanges.format(listOf(2, 0)))
    }

    @Test
    fun splitPlans() {
        assertEquals(listOf(listOf(0, 1), listOf(2, 3), listOf(4)), SplitPlan.everyNPages(5, 2))
        assertEquals(listOf(listOf(0), listOf(1), listOf(2)), SplitPlan.everyNPages(3, 1))
        assertEquals(listOf(listOf(0, 1, 2), listOf(4)), SplitPlan.onePerRange(listOf(0..2, 4..4)))
        assertEquals(listOf(listOf(0, 1, 2, 4)), SplitPlan.extractIntoOne(listOf(0..2, 4..4)))
    }
}
