package com.example.dokuflow.pdf.annotate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarksTest {

    private fun ink(id: Long, page: Int, vararg xy: Float) = InkMark(
        id = id,
        page = page,
        points = xy.toList().chunked(2) { PagePoint(it[0], it[1]) },
        color = 0,
        width = 2f,
        highlighter = false,
    )

    private fun text(id: Long, x: Float, y: Float) =
        TextMark(id, page = 0, x = x, y = y, text = "Hi", size = 12f, color = 0, width = 20f, height = 15f)

    @Test
    fun `hit test finds strokes near the line and ignores other pages`() {
        val line = ink(1, 0, 0f, 0f, 100f, 0f)
        val marks = listOf(line, ink(2, 1, 0f, 0f, 100f, 0f))
        assertEquals(1L, Marks.hitTest(marks, 0, PagePoint(50f, 3f), slop = 3f)?.id)
        assertNull(Marks.hitTest(marks, 0, PagePoint(50f, 10f), slop = 3f))
        assertEquals(2L, Marks.hitTest(marks, 1, PagePoint(100f, 1f), slop = 0f)?.id)
    }

    @Test
    fun `hit test prefers the mark drawn last`() {
        val marks = listOf(text(1, 0f, 0f), text(2, 10f, 5f))
        assertEquals(2L, Marks.hitTest(marks, 0, PagePoint(15f, 10f), slop = 0f)?.id)
        assertEquals(1L, Marks.hitTest(marks, 0, PagePoint(2f, 2f), slop = 0f)?.id)
    }

    @Test
    fun `move shifts every kind of mark`() {
        val moved = Marks.moveBy(ink(1, 0, 1f, 2f, 3f, 4f), 10f, 20f) as InkMark
        assertEquals(listOf(PagePoint(11f, 22f), PagePoint(13f, 24f)), moved.points)
        val t = Marks.moveBy(text(2, 5f, 5f), -5f, 1f) as TextMark
        assertEquals(0f, t.x)
        assertEquals(6f, t.y)
    }

    @Test
    fun `signature is normalized to its box and keeps aspect ratio`() {
        val sig = Marks.normalizeSignature(7, listOf(listOf(PagePoint(10f, 10f), PagePoint(210f, 60f))))
        assertNotNull(sig)
        sig!!
        val all = sig.strokes.flatten()
        assertTrue(all.all { it.x in 0f..1f && it.y in 0f..1f })
        assertEquals(212f / 62f, sig.aspectRatio, 0.5f)
        assertNull(Marks.normalizeSignature(8, listOf(emptyList())))
    }

    @Test
    fun `scaling a signature keeps its center and is clamped`() {
        val sig = SignatureMark(1, 0, x = 100f, y = 100f, width = 100f, height = 50f, strokes = emptyList(), color = 0)
        val bigger = Marks.scale(sig, 2f, minWidth = 20f, maxWidth = 150f) as SignatureMark
        assertEquals(150f, bigger.width)
        assertEquals(75f, bigger.height)
        assertEquals(150f, bigger.x + bigger.width / 2)
        assertEquals(125f, bigger.y + bigger.height / 2)
    }

    @Test
    fun `pictures move, scale and are hit like boxes`() {
        val image = ImageMark(3, 1, x = 10f, y = 20f, width = 200f, height = 100f, path = "/tmp/a.png")
        assertTrue(Marks.isScalable(image))
        assertEquals(image, Marks.hitTest(listOf(image), 1, PagePoint(100f, 60f), 0f))
        assertNull(Marks.hitTest(listOf(image), 0, PagePoint(100f, 60f), 0f))
        val moved = Marks.moveBy(image, 5f, -5f) as ImageMark
        assertEquals(15f to 15f, moved.x to moved.y)
        val smaller = Marks.scale(image, 0.5f, minWidth = 24f, maxWidth = 500f) as ImageMark
        assertEquals(100f, smaller.width)
        assertEquals(50f, smaller.height)
        assertEquals(110f, smaller.x + smaller.width / 2)
        // Ink is not scalable and comes back unchanged.
        val ink = ink(4, 0, 1f, 1f)
        assertEquals(ink, Marks.scale(ink, 2f, 1f, 100f))
    }

    @Test
    fun `centered box keeps the aspect ratio inside the limits`() {
        val wide = Marks.centeredBox(4f, pageWidth = 600f, pageHeight = 800f, maxWidthShare = 0.5f, maxHeightShare = 0.5f)
        assertEquals(300f, wide.width, 0.01f)
        assertEquals(75f, wide.height, 0.01f)
        assertEquals(300f, wide.left + wide.width / 2, 0.01f)
        val tall = Marks.centeredBox(0.25f, pageWidth = 600f, pageHeight = 800f, maxWidthShare = 0.5f, maxHeightShare = 0.5f)
        assertEquals(400f, tall.height, 0.01f)
        assertEquals(100f, tall.width, 0.01f)
    }

    @Test
    fun `simplify drops close points but keeps the ends`() {
        val pts = listOf(PagePoint(0f, 0f), PagePoint(0.1f, 0f), PagePoint(5f, 0f), PagePoint(5.1f, 0f))
        assertEquals(listOf(PagePoint(0f, 0f), PagePoint(5f, 0f), PagePoint(5.1f, 0f)), Marks.simplify(pts, 1f))
    }

    @Test
    fun `history undoes and redoes`() {
        val a = ink(1, 0, 0f, 0f)
        val b = ink(2, 0, 1f, 1f)
        var h = MarkHistory().push(listOf(a)).push(listOf(a, b))
        assertTrue(h.canUndo)
        h = h.undo()
        assertEquals(listOf(a), h.marks)
        assertTrue(h.canRedo)
        h = h.redo()
        assertEquals(listOf(a, b), h.marks)
        h = h.undo().push(listOf(b))
        assertFalse(h.canRedo)
        assertEquals(h, h.push(listOf(b)))
    }

    @Test
    fun `text baselines follow the shared layout`() {
        val t = TextMark(1, 0, x = 0f, y = 100f, text = "a\nb", size = 10f, color = 0, width = 5f, height = 25f)
        assertEquals(109.5f, TextLayout.baseline(t, 0), 0.001f)
        assertEquals(122f, TextLayout.baseline(t, 1), 0.001f)
        assertEquals(25f, TextLayout.height(2, 10f), 0.001f)
    }

    @Test
    fun `sweep finds every mark crossed by a fast swipe`() {
        val marks = listOf(
            ink(1, 0, 0f, 100f, 200f, 100f),
            ink(2, 0, 0f, 300f, 200f, 300f),
            ink(3, 1, 0f, 200f, 200f, 200f),
            ink(4, 0, 500f, 0f, 500f, 400f),
        )
        // Only the two end points are reported; both lines in between must still be erased.
        val hit = Marks.sweep(marks, page = 0, from = PagePoint(100f, 0f), to = PagePoint(100f, 400f), slop = 5f)
        assertEquals(listOf(1L, 2L), hit.map { it.id })
    }

    @Test
    fun `amend continues the current undo step`() {
        val a = ink(1, 0, 0f, 0f, 10f, 10f)
        val b = ink(2, 0, 0f, 20f, 10f, 20f)
        val history = MarkHistory().push(listOf(a, b)).push(listOf(a)).amend(emptyList())
        assertTrue(history.marks.isEmpty())
        assertEquals(listOf(a, b), history.undo().marks)
    }
}
