package com.example.dokuflow.pdf.annotate

import org.junit.Assert.assertEquals
import org.junit.Test

class PageGeometryTest {

    // Unrotated crop box: x 10..210 (width 200), y 20..320 (height 300).
    private val left = 10f
    private val bottom = 20f
    private val w = 200f
    private val h = 300f

    /** Display top-left corner (y-up: x = 0, y = display height) maps to this user-space point. */
    private fun topLeft(rotation: Int): Pair<Float, Float> {
        val (_, displayHeight) = PageGeometry.displaySize(rotation, w, h)
        val m = PageGeometry.displayToUser(rotation, left, bottom, w, h)
        return PageGeometry.apply(m, 0f, displayHeight)
    }

    @Test
    fun `display size swaps for quarter turns`() {
        assertEquals(200f to 300f, PageGeometry.displaySize(0, w, h))
        assertEquals(300f to 200f, PageGeometry.displaySize(90, w, h))
        assertEquals(200f to 300f, PageGeometry.displaySize(-180, w, h))
        assertEquals(300f to 200f, PageGeometry.displaySize(450, w, h))
    }

    @Test
    fun `top-left of the displayed page lands on the right corner of the crop box`() {
        // 0°: the page's own top-left.
        assertEquals(10f to 320f, topLeft(0))
        // 90° clockwise: the unrotated bottom-left corner is shown at the top-left.
        assertEquals(10f to 20f, topLeft(90))
        // 180°: bottom-right.
        assertEquals(210f to 20f, topLeft(180))
        // 270°: top-right.
        assertEquals(210f to 320f, topLeft(270))
    }

    @Test
    fun `display origin maps to the displayed bottom-left corner`() {
        val origin = { r: Int -> PageGeometry.apply(PageGeometry.displayToUser(r, left, bottom, w, h), 0f, 0f) }
        assertEquals(10f to 20f, origin(0))
        assertEquals(210f to 20f, origin(90))
        assertEquals(210f to 320f, origin(180))
        assertEquals(10f to 320f, origin(270))
    }
}
