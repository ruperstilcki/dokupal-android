package com.example.dokuflow.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.atan2

class StampLayoutTest {

    private val a4w = 595f
    private val a4h = 842f

    @Test
    fun `numbers sit inside the margins at each position`() {
        val m = StampLayout.margin(a4w, a4h)
        assertEquals(28f, m, 0.01f)
        val (lx, ly) = StampLayout.anchor(StampPosition.BOTTOM_LEFT, a4w, a4h, 20f, 11f)
        assertEquals(m, lx, 0.01f)
        assertEquals(m, ly, 0.01f)
        val (cx, _) = StampLayout.anchor(StampPosition.BOTTOM_CENTER, a4w, a4h, 20f, 11f)
        assertEquals((a4w - 20f) / 2, cx, 0.01f)
        val (rx, ty) = StampLayout.anchor(StampPosition.TOP_RIGHT, a4w, a4h, 20f, 11f)
        assertEquals(a4w - m - 20f, rx, 0.01f)
        // The top of the glyphs (baseline + cap height) touches the top margin.
        assertEquals(a4h - m, ty + 11f * 0.72f, 0.01f)
    }

    @Test
    fun `tiny pages get a proportional margin`() {
        assertEquals(6f, StampLayout.margin(100f, 300f), 0.01f)
    }

    @Test
    fun `diagonal watermark follows the page diagonal and spans the requested share`() {
        val options = WatermarkOptions("DRAFT", diagonal = true, span = 0.7f)
        assertEquals(atan2(a4h, a4w), StampLayout.watermarkAngle(options, a4w, a4h), 1e-5f)
        // Text 3 units wide at size 1: size × 3 = 70 % of the diagonal (1031.8 pt) = 722 pt → 240.7,
        // capped at 60 % of the page width (357).
        val size = StampLayout.watermarkSize(options, a4w, a4h, 3f)
        assertEquals(1031.8f * 0.7f / 3f, size, 0.5f)
        // Landscape page: angle stays below 45°.
        assertTrue(StampLayout.watermarkAngle(options, a4h, a4w) < PI.toFloat() / 4)
    }

    @Test
    fun `horizontal watermark uses the width and short text is capped`() {
        val options = WatermarkOptions("X", diagonal = false, span = 0.9f)
        assertEquals(0f, StampLayout.watermarkAngle(options, a4w, a4h), 0f)
        assertEquals(a4w * 0.6f, StampLayout.watermarkSize(options, a4w, a4h, 0.5f), 0.01f)
        assertEquals(0f, StampLayout.watermarkSize(options, a4w, a4h, 0f), 0f)
    }
}
