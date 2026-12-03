package com.example.dokuflow.pdf

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import com.tom_roush.pdfbox.util.Matrix

/** One line of recognized text and its box in the pixels of the rendered page image. */
data class OcrLine(val text: String, val left: Float, val top: Float, val right: Float, val bottom: Float)

/** Where to put a line of invisible text so it covers the printed line in "display, y-up" points. */
data class OcrPlacement(val x: Float, val baseline: Float, val fontSize: Float, val horizontalScaling: Float)

object OcrLayout {

    /**
     * Places [line], found on an image of [imageWidth] x [imageHeight] pixels showing a page of
     * [pageWidth] x [pageHeight] points. [unitWidth] is the width of the line's text at font size 1.
     * Returns null for boxes too small to matter.
     */
    fun place(
        line: OcrLine,
        imageWidth: Int,
        imageHeight: Int,
        pageWidth: Float,
        pageHeight: Float,
        unitWidth: Float,
    ): OcrPlacement? {
        if (imageWidth <= 0 || imageHeight <= 0 || unitWidth <= 0f) return null
        val sx = pageWidth / imageWidth
        val sy = pageHeight / imageHeight
        val left = line.left.coerceIn(0f, imageWidth.toFloat()) * sx
        val right = line.right.coerceIn(0f, imageWidth.toFloat()) * sx
        val top = pageHeight - line.top.coerceIn(0f, imageHeight.toFloat()) * sy
        val bottom = pageHeight - line.bottom.coerceIn(0f, imageHeight.toFloat()) * sy
        val boxWidth = right - left
        val boxHeight = top - bottom
        if (boxWidth < MIN_SIDE || boxHeight < MIN_SIDE) return null
        // A line box spans ascenders to descenders, roughly 1.2 em; the baseline sits a little
        // above its bottom edge.
        val fontSize = boxHeight / 1.2f
        val scaling = (100f * boxWidth / (unitWidth * fontSize)).coerceIn(MIN_SCALING, MAX_SCALING)
        return OcrPlacement(left, bottom + boxHeight * 0.22f, fontSize, scaling)
    }

    private const val MIN_SIDE = 1f
    private const val MIN_SCALING = 5f
    private const val MAX_SCALING = 1000f
}

/**
 * Adds recognized text to pages as an invisible layer (PDF text render mode 3), the way scanners
 * make "searchable PDFs": the page looks the same but text can be searched, selected and copied.
 */
class OcrTextWriter(private val font: PDType0Font) {

    fun write(document: PDDocument, page: PDPage, lines: List<OcrLine>, imageWidth: Int, imageHeight: Int) {
        if (lines.isEmpty()) return
        onDisplay(document, page) { cs, width, height ->
            cs.beginText()
            cs.setRenderingMode(RenderingMode.NEITHER)
            for (line in lines) {
                val text = font.printable(line.text.trim())
                if (text.isBlank()) continue
                val unitWidth = font.getStringWidth(text) / 1000f
                val placement = OcrLayout.place(line, imageWidth, imageHeight, width, height, unitWidth) ?: continue
                cs.setFont(font, placement.fontSize)
                cs.setHorizontalScaling(placement.horizontalScaling)
                cs.setTextMatrix(Matrix.getTranslateInstance(placement.x, placement.baseline))
                cs.showText(text)
            }
            cs.endText()
        }
    }
}
