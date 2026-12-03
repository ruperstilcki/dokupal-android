package com.example.dokuflow.pdf

import com.example.dokuflow.pdf.annotate.PageGeometry
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.util.Matrix
import java.io.IOException
import java.io.InputStream
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min

enum class StampPosition(val top: Boolean, val column: Int) {
    TOP_LEFT(true, 0), TOP_CENTER(true, 1), TOP_RIGHT(true, 2),
    BOTTOM_LEFT(false, 0), BOTTOM_CENTER(false, 1), BOTTOM_RIGHT(false, 2),
}

data class PageNumberOptions(
    val position: StampPosition = StampPosition.BOTTOM_CENTER,
    val firstNumber: Int = 1,
    val skipFirstPage: Boolean = false,
    val fontSize: Float = 11f,
    /** Text for page [number] of [last] (the number the last page gets). */
    val label: (number: Int, last: Int) -> String = { number, _ -> number.toString() },
)

data class WatermarkOptions(
    val text: String,
    val diagonal: Boolean = true,
    /** Share of the page diagonal (or width, if not [diagonal]) the text spans. */
    val span: Float = 0.7f,
    val opacity: Float = 0.3f,
    /** 0xRRGGBB */
    val color: Int = 0x808080,
)

/** Where stamps go on a page as displayed (y up, origin bottom-left); free of PDF types for tests. */
object StampLayout {

    /** Distance from the page edges, smaller on tiny pages. */
    fun margin(width: Float, height: Float): Float = min(28f, min(width, height) * 0.06f)

    /** Baseline start of a line of [textWidth] in [fontSize] at [position]. */
    fun anchor(position: StampPosition, width: Float, height: Float, textWidth: Float, fontSize: Float): Pair<Float, Float> {
        val margin = margin(width, height)
        val x = when (position.column) {
            0 -> margin
            1 -> (width - textWidth) / 2
            else -> width - margin - textWidth
        }
        // Cap height is about 0.72 em for Noto Sans; keep the glyphs (not the baseline) at the margin.
        val y = if (position.top) height - margin - fontSize * 0.72f else margin
        return x to y
    }

    /** Font size that makes text of [unitWidth] (width at size 1) span the requested share of the page. */
    fun watermarkSize(options: WatermarkOptions, width: Float, height: Float, unitWidth: Float): Float {
        if (unitWidth <= 0f) return 0f
        val available = if (options.diagonal) hypot(width, height) else width
        return (available * options.span / unitWidth).coerceIn(6f, min(width, height) * 0.6f)
    }

    /** Rotation of the watermark in radians (bottom-left to top-right when diagonal). */
    fun watermarkAngle(options: WatermarkOptions, width: Float, height: Float): Float =
        if (options.diagonal) atan2(height, width) else 0f
}

/** Draws page numbers and watermarks on top of existing page content. */
class PdfStamper(private val openFont: () -> InputStream) {

    private var font: PDType0Font? = null

    private fun font(document: PDDocument): PDType0Font =
        font ?: openFont().use { PDType0Font.load(document, it, true) }.also { font = it }

    fun addPageNumbers(document: PDDocument, options: PageNumberOptions, checkCancelled: () -> Unit) {
        val font = font(document)
        val count = document.numberOfPages
        val last = options.firstNumber + count - 1
        for ((index, page) in document.pages.withIndex()) {
            checkCancelled()
            if (index == 0 && options.skipFirstPage) continue
            val text = font.printable(options.label(options.firstNumber + index, last))
            if (text.isBlank()) continue
            onDisplay(document, page) { cs, width, height ->
                val textWidth = font.getStringWidth(text) / 1000f * options.fontSize
                val (x, y) = StampLayout.anchor(options.position, width, height, textWidth, options.fontSize)
                cs.beginText()
                cs.setFont(font, options.fontSize)
                cs.setNonStrokingColor(0.15f, 0.15f, 0.15f)
                cs.setTextMatrix(Matrix.getTranslateInstance(x, y))
                cs.showText(text)
                cs.endText()
            }
        }
    }

    fun addWatermark(document: PDDocument, options: WatermarkOptions, checkCancelled: () -> Unit) {
        val font = font(document)
        val text = font.printable(options.text.trim().replace(Regex("\\s+"), " "))
        if (text.isBlank()) return
        val unitWidth = font.getStringWidth(text) / 1000f
        val state = PDExtendedGraphicsState().apply {
            nonStrokingAlphaConstant = options.opacity.coerceIn(0.05f, 1f)
        }
        for (page in document.pages) {
            checkCancelled()
            onDisplay(document, page) { cs, width, height ->
                val size = StampLayout.watermarkSize(options, width, height, unitWidth)
                cs.setGraphicsStateParameters(state)
                cs.setNonStrokingColor(red(options.color), green(options.color), blue(options.color))
                cs.transform(Matrix.getTranslateInstance(width / 2, height / 2))
                cs.transform(Matrix.getRotateInstance(StampLayout.watermarkAngle(options, width, height).toDouble(), 0f, 0f))
                cs.beginText()
                cs.setFont(font, size)
                cs.setTextMatrix(Matrix.getTranslateInstance(-unitWidth * size / 2, -size * 0.36f))
                cs.showText(text)
                cs.endText()
            }
        }
    }

    private fun red(c: Int) = (c shr 16 and 0xFF) / 255f
    private fun green(c: Int) = (c shr 8 and 0xFF) / 255f
    private fun blue(c: Int) = (c and 0xFF) / 255f
}

/**
 * Appends content to [page] in "display" coordinates: x from the left and y from the bottom of
 * the page as shown (crop box with /Rotate applied), so stamps come out upright. [draw] gets the
 * displayed width and height in points.
 */
internal fun onDisplay(document: PDDocument, page: PDPage, draw: (PDPageContentStream, Float, Float) -> Unit) {
    val crop = page.cropBox
    val rotation = PageGeometry.normalizeRotation(page.rotation)
    val (width, height) = PageGeometry.displaySize(rotation, crop.width, crop.height)
    val m = PageGeometry.displayToUser(rotation, crop.lowerLeftX, crop.lowerLeftY, crop.width, crop.height)
    PDPageContentStream(document, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
        cs.saveGraphicsState()
        cs.transform(Matrix(m[0], m[1], m[2], m[3], m[4], m[5]))
        draw(cs, width, height)
        cs.restoreGraphicsState()
    }
}

/** Replaces characters the font cannot show (e.g. emoji) so saving never fails on them. */
internal fun PDType0Font.printable(line: String): String = buildString {
    var i = 0
    while (i < line.length) {
        val cp = line.codePointAt(i)
        i += Character.charCount(cp)
        when {
            Character.isISOControl(cp) -> append(' ')
            hasGlyph(cp) -> appendCodePoint(cp)
            else -> append('?')
        }
    }
}

private fun PDType0Font.hasGlyph(codePoint: Int): Boolean = try {
    encode(String(Character.toChars(codePoint)))
    true
} catch (_: IllegalArgumentException) {
    false
} catch (_: IOException) {
    false
}
