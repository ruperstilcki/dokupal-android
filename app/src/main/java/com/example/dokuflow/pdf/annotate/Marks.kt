package com.example.dokuflow.pdf.annotate

import kotlinx.serialization.Serializable
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * A position on a page as the user sees it: in PDF points (1/72 inch), origin at the top-left
 * corner of the displayed page (page rotation already applied).
 */
@Serializable
data class PagePoint(val x: Float, val y: Float)

data class MarkBounds(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
    fun contains(p: PagePoint, slop: Float = 0f) =
        p.x >= left - slop && p.x <= right + slop && p.y >= top - slop && p.y <= bottom + slop
}

/** Something drawn on a page by the user. Coordinates are in page display points. */
sealed interface Mark {
    val id: Long
    val page: Int
}

/** A freehand stroke. Highlighter strokes are translucent and multiply with the page. */
data class InkMark(
    override val id: Long,
    override val page: Int,
    val points: List<PagePoint>,
    val color: Int,
    val width: Float,
    val highlighter: Boolean,
) : Mark

/**
 * Typed text. [x]/[y] is the top-left corner; [width]/[height] are measured with the bundled
 * font by the UI so the box can be hit-tested without font access.
 */
data class TextMark(
    override val id: Long,
    override val page: Int,
    val x: Float,
    val y: Float,
    val text: String,
    val size: Float,
    val color: Int,
    val width: Float,
    val height: Float,
) : Mark {
    val lines: List<String> get() = text.lines()
}

/** A handwritten signature placed in a box; strokes are normalized to 0..1 inside the box. */
data class SignatureMark(
    override val id: Long,
    override val page: Int,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val strokes: List<List<PagePoint>>,
    val color: Int,
) : Mark

/** A saved signature: strokes normalized to their bounding box (0..1) plus that box's aspect. */
@Serializable
data class Signature(val id: Long, val strokes: List<List<PagePoint>>, val aspectRatio: Float)

object TextLayout {
    /** Line height and first-baseline offset as multiples of the font size (editor and PDF agree). */
    const val LINE_HEIGHT = 1.25f
    const val BASELINE = 0.95f

    fun baseline(mark: TextMark, line: Int): Float = mark.y + mark.size * (BASELINE + line * LINE_HEIGHT)
    fun height(lineCount: Int, size: Float): Float = size * LINE_HEIGHT * lineCount.coerceAtLeast(1)
}

object Marks {
    /** Width of a signature stroke relative to the signature box width. */
    const val SIGNATURE_STROKE = 0.012f

    fun bounds(mark: Mark): MarkBounds = when (mark) {
        is InkMark -> {
            val half = mark.width / 2
            MarkBounds(
                mark.points.minOf { it.x } - half,
                mark.points.minOf { it.y } - half,
                mark.points.maxOf { it.x } + half,
                mark.points.maxOf { it.y } + half,
            )
        }
        is TextMark -> MarkBounds(mark.x, mark.y, mark.x + mark.width, mark.y + mark.height)
        is SignatureMark -> MarkBounds(mark.x, mark.y, mark.x + mark.width, mark.y + mark.height)
    }

    /** The top-most mark on [page] under [point], or null. Later marks are drawn on top. */
    fun hitTest(marks: List<Mark>, page: Int, point: PagePoint, slop: Float): Mark? =
        marks.lastOrNull { it.page == page && hits(it, point, slop) }

    /**
     * Marks on [page] touched anywhere along the path from [from] to [to]. A fast swipe reports
     * points far apart, so the path is sampled at intervals no longer than [slop].
     */
    fun sweep(marks: List<Mark>, page: Int, from: PagePoint, to: PagePoint, slop: Float): List<Mark> {
        val steps = (distance(from, to) / max(slop, 0.5f)).toInt().coerceIn(1, 500)
        val samples = (0..steps).map { i ->
            val t = i.toFloat() / steps
            PagePoint(from.x + (to.x - from.x) * t, from.y + (to.y - from.y) * t)
        }
        return marks.filter { mark -> mark.page == page && samples.any { hits(mark, it, slop) } }
    }

    fun hits(mark: Mark, point: PagePoint, slop: Float): Boolean = when (mark) {
        is InkMark -> {
            val reach = mark.width / 2 + slop
            if (mark.points.size == 1) {
                distance(point, mark.points[0]) <= reach
            } else {
                mark.points.zipWithNext().any { (a, b) -> distanceToSegment(point, a, b) <= reach }
            }
        }
        else -> bounds(mark).contains(point, slop)
    }

    fun moveBy(mark: Mark, dx: Float, dy: Float): Mark = when (mark) {
        is InkMark -> mark.copy(points = mark.points.map { PagePoint(it.x + dx, it.y + dy) })
        is TextMark -> mark.copy(x = mark.x + dx, y = mark.y + dy)
        is SignatureMark -> mark.copy(x = mark.x + dx, y = mark.y + dy)
    }

    /** Scales a signature around its center, keeping it between [minWidth] and [maxWidth]. */
    fun scaleSignature(mark: SignatureMark, factor: Float, minWidth: Float, maxWidth: Float): SignatureMark {
        val width = (mark.width * factor).coerceIn(minWidth, max(minWidth, maxWidth))
        val height = width * mark.height / mark.width
        val cx = mark.x + mark.width / 2
        val cy = mark.y + mark.height / 2
        return mark.copy(x = cx - width / 2, y = cy - height / 2, width = width, height = height)
    }

    /**
     * Normalizes raw pad strokes to their bounding box (with a little padding) so they can be
     * stored and placed at any size. Returns null when nothing was drawn.
     */
    fun normalizeSignature(id: Long, strokes: List<List<PagePoint>>): Signature? {
        val points = strokes.flatten()
        if (points.isEmpty()) return null
        var left = points.minOf { it.x }
        var top = points.minOf { it.y }
        var right = points.maxOf { it.x }
        var bottom = points.maxOf { it.y }
        val pad = max(right - left, bottom - top) * 0.04f + 1f
        left -= pad; top -= pad; right += pad; bottom += pad
        val w = right - left
        val h = bottom - top
        val normalized = strokes.filter { it.isNotEmpty() }
            .map { stroke -> stroke.map { PagePoint((it.x - left) / w, (it.y - top) / h) } }
        return Signature(id, normalized, w / h)
    }

    /** Drops points closer than [minDistance] to the previous kept one (keeps the last point). */
    fun simplify(points: List<PagePoint>, minDistance: Float): List<PagePoint> {
        if (points.size <= 2) return points
        val out = ArrayList<PagePoint>(points.size)
        out += points.first()
        for (i in 1 until points.size - 1) {
            if (distance(points[i], out.last()) >= minDistance) out += points[i]
        }
        out += points.last()
        return out
    }

    private fun distance(a: PagePoint, b: PagePoint) = hypot(a.x - b.x, a.y - b.y)

    private fun distanceToSegment(p: PagePoint, a: PagePoint, b: PagePoint): Float {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val lengthSq = dx * dx + dy * dy
        if (lengthSq == 0f) return distance(p, a)
        val t = min(1f, max(0f, ((p.x - a.x) * dx + (p.y - a.y) * dy) / lengthSq))
        return distance(p, PagePoint(a.x + t * dx, a.y + t * dy))
    }
}

/** Undo/redo over immutable snapshots of all marks in the document. */
data class MarkHistory(
    val marks: List<Mark> = emptyList(),
    private val undoStack: List<List<Mark>> = emptyList(),
    private val redoStack: List<List<Mark>> = emptyList(),
) {
    val canUndo get() = undoStack.isNotEmpty()
    val canRedo get() = redoStack.isNotEmpty()

    fun push(newMarks: List<Mark>): MarkHistory =
        if (newMarks == marks) this
        else MarkHistory(newMarks, (undoStack + listOf(marks)).takeLast(MAX_STEPS), emptyList())

    /** Replaces the current marks without a new undo step (continuing the same gesture). */
    fun amend(newMarks: List<Mark>): MarkHistory =
        if (!canUndo) push(newMarks) else copy(marks = newMarks, redoStack = emptyList())

    fun undo(): MarkHistory =
        if (!canUndo) this else MarkHistory(undoStack.last(), undoStack.dropLast(1), redoStack + listOf(marks))

    fun redo(): MarkHistory =
        if (!canRedo) this else MarkHistory(redoStack.last(), undoStack + listOf(marks), redoStack.dropLast(1))

    private companion object {
        const val MAX_STEPS = 100
    }
}
