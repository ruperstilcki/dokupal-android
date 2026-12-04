package com.example.dokuflow.pdf.annotate

import com.example.dokuflow.pdf.printable
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.graphics.blend.BlendMode
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.util.Matrix
import java.io.InputStream

/**
 * Draws marks into page content ("flattened"), so they look the same in every PDF reader.
 * The original page content is left untouched; marks are appended on top of it.
 */
class MarkWriter(
    private val openFont: () -> InputStream,
    private val loadImage: (PDDocument, String) -> PDImageXObject = { _, _ -> error("No image loader") },
) {

    private var font: PDType0Font? = null

    /** A picture placed several times is stored in the file once. */
    private val images = HashMap<String, PDImageXObject>()

    fun draw(document: PDDocument, marks: List<Mark>) {
        for ((pageIndex, pageMarks) in marks.groupBy { it.page }.toSortedMap()) {
            val page = document.getPage(pageIndex)
            val crop = page.cropBox
            val rotation = PageGeometry.normalizeRotation(page.rotation)
            val (_, displayHeight) = PageGeometry.displaySize(rotation, crop.width, crop.height)
            val m = PageGeometry.displayToUser(rotation, crop.lowerLeftX, crop.lowerLeftY, crop.width, crop.height)

            PDPageContentStream(document, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                cs.saveGraphicsState()
                cs.transform(Matrix(m[0], m[1], m[2], m[3], m[4], m[5]))
                for (mark in pageMarks) {
                    when (mark) {
                        is InkMark -> drawInk(cs, mark, displayHeight)
                        is TextMark -> drawText(document, cs, mark, displayHeight)
                        is SignatureMark -> drawSignature(cs, mark, displayHeight)
                        is ImageMark -> {
                            val image = images.getOrPut(mark.path) { loadImage(document, mark.path) }
                            cs.drawImage(image, mark.x, displayHeight - mark.y - mark.height, mark.width, mark.height)
                        }
                    }
                }
                cs.restoreGraphicsState()
            }
        }
    }

    private fun drawInk(cs: PDPageContentStream, mark: InkMark, pageHeight: Float) {
        cs.saveGraphicsState()
        if (mark.highlighter) {
            cs.setGraphicsStateParameters(
                PDExtendedGraphicsState().apply {
                    strokingAlphaConstant = HIGHLIGHTER_ALPHA
                    blendMode = BlendMode.MULTIPLY
                },
            )
        }
        cs.setStrokingColor(red(mark.color), green(mark.color), blue(mark.color))
        cs.setLineWidth(mark.width)
        strokePath(cs, mark.points.map { PagePoint(it.x, pageHeight - it.y) })
        cs.restoreGraphicsState()
    }

    private fun drawSignature(cs: PDPageContentStream, mark: SignatureMark, pageHeight: Float) {
        cs.saveGraphicsState()
        cs.setStrokingColor(red(mark.color), green(mark.color), blue(mark.color))
        cs.setLineWidth(mark.width * Marks.SIGNATURE_STROKE)
        for (stroke in mark.strokes) {
            strokePath(cs, stroke.map { PagePoint(mark.x + it.x * mark.width, pageHeight - (mark.y + it.y * mark.height)) })
        }
        cs.restoreGraphicsState()
    }

    private fun strokePath(cs: PDPageContentStream, points: List<PagePoint>) {
        if (points.isEmpty()) return
        cs.setLineCapStyle(ROUND)
        cs.setLineJoinStyle(ROUND)
        cs.moveTo(points[0].x, points[0].y)
        if (points.size == 1) {
            // A tap: a zero-length segment with round caps renders as a dot.
            cs.lineTo(points[0].x, points[0].y)
        } else {
            for (i in 1 until points.size) cs.lineTo(points[i].x, points[i].y)
        }
        cs.stroke()
    }

    private fun drawText(document: PDDocument, cs: PDPageContentStream, mark: TextMark, pageHeight: Float) {
        val font = font ?: openFont().use { PDType0Font.load(document, it, true) }.also { font = it }
        if (mark.note) {
            val b = Marks.bounds(mark)
            cs.saveGraphicsState()
            cs.setNonStrokingColor(red(TextLayout.NOTE_COLOR), green(TextLayout.NOTE_COLOR), blue(TextLayout.NOTE_COLOR))
            cs.setStrokingColor(red(TextLayout.NOTE_BORDER), green(TextLayout.NOTE_BORDER), blue(TextLayout.NOTE_BORDER))
            cs.setLineWidth(NOTE_BORDER_WIDTH)
            cs.addRect(b.left, pageHeight - b.bottom, b.width, b.height)
            cs.fillAndStroke()
            cs.restoreGraphicsState()
        }
        cs.beginText()
        cs.setFont(font, mark.size)
        cs.setNonStrokingColor(red(mark.color), green(mark.color), blue(mark.color))
        mark.lines.forEachIndexed { index, line ->
            val text = font.printable(line)
            if (text.isNotEmpty()) {
                cs.setTextMatrix(Matrix.getTranslateInstance(mark.x, pageHeight - TextLayout.baseline(mark, index)))
                cs.showText(text)
            }
        }
        cs.endText()
    }

    private fun red(c: Int) = (c shr 16 and 0xFF) / 255f
    private fun green(c: Int) = (c shr 8 and 0xFF) / 255f
    private fun blue(c: Int) = (c and 0xFF) / 255f

    companion object {
        const val HIGHLIGHTER_ALPHA = 0.4f
        const val NOTE_BORDER_WIDTH = 0.75f
        private const val ROUND = 1
    }
}
