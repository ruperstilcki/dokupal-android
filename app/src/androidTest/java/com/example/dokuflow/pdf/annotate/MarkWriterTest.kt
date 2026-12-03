package com.example.dokuflow.pdf.annotate

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.dokuflow.R
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

/** Writes marks with the real bundled font on a device and reads the result back. */
@RunWith(AndroidJUnit4::class)
class MarkWriterTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val writer get() = MarkWriter { context.resources.openRawResource(R.font.noto_sans_regular) }

    @Before
    fun setUp() {
        PDFBoxResourceLoader.init(context)
    }

    private fun text(value: String, x: Float = 50f, y: Float = 60f) =
        TextMark(1, page = 0, x = x, y = y, text = value, size = 14f, color = 0xFF000000.toInt(), width = 300f, height = 20f)

    private fun roundTrip(page: PDPage, marks: List<Mark>): ByteArray {
        val out = ByteArrayOutputStream()
        PDDocument().use { doc ->
            doc.addPage(page)
            writer.draw(doc, marks)
            doc.save(out)
        }
        return out.toByteArray()
    }

    @Test
    fun serbianLatinAndCyrillicTextIsEmbeddedAndSearchable() {
        val value = "Čačak, Ćuprija, Đurđevak, Šabac, Žabalj\nЂурђевдан у Нишу"
        val bytes = roundTrip(PDPage(PDRectangle.A4), listOf(text(value)))
        PDDocument.load(bytes).use { doc ->
            val extracted = PDFTextStripper().getText(doc)
            assertTrue(extracted, extracted.contains("Čačak, Ćuprija, Đurđevak, Šabac, Žabalj"))
            assertTrue(extracted, extracted.contains("Ђурђевдан у Нишу"))
        }
    }

    @Test
    fun charactersMissingFromTheFontDoNotBreakSaving() {
        val bytes = roundTrip(PDPage(PDRectangle.A4), listOf(text("OK 👍 done")))
        PDDocument.load(bytes).use { doc ->
            assertTrue(PDFTextStripper().getText(doc).contains("OK ? done"))
        }
    }

    @Test
    fun textLandsWhereItWasPlacedOnARotatedCroppedPage() {
        // A4 media box with a crop box offset by (20, 30), shown rotated 90° clockwise.
        val page = PDPage(PDRectangle.A4).apply {
            cropBox = PDRectangle(20f, 30f, 500f, 700f)
            rotation = 90
        }
        // Display size is 700 x 500; put the text 100 pt from the displayed left, 40 pt from the top.
        val bytes = roundTrip(page, listOf(text("Marker", x = 100f, y = 40f)))
        PDDocument.load(bytes).use { doc ->
            val positions = mutableListOf<TextPosition>()
            val stripper = object : PDFTextStripper() {
                override fun writeString(text: String, textPositions: MutableList<TextPosition>) {
                    positions += textPositions
                }
            }
            stripper.getText(doc)
            val first = positions.first { it.unicode == "M" }
            // TextPosition reports coordinates in the displayed (rotated) page, origin top-left.
            assertEquals(100f, first.xDirAdj, 1.5f)
            val baseline = TextLayout.baseline(text("Marker", x = 100f, y = 40f), 0)
            assertEquals(baseline, first.yDirAdj, 1.5f)
        }
    }

    @Test
    fun inkAndSignatureMarksProduceAValidDocument() {
        val marks = listOf(
            InkMark(1, 0, listOf(PagePoint(10f, 10f), PagePoint(100f, 100f)), 0xFFD93025.toInt(), 2f, highlighter = false),
            InkMark(2, 0, listOf(PagePoint(10f, 200f), PagePoint(300f, 200f)), 0xFFFFE135.toInt(), 14f, highlighter = true),
            InkMark(3, 0, listOf(PagePoint(50f, 50f)), 0xFF000000.toInt(), 3f, highlighter = false),
            SignatureMark(4, 0, 100f, 400f, 200f, 60f, listOf(listOf(PagePoint(0f, 0.5f), PagePoint(1f, 0.5f))), 0xFF1A56DB.toInt()),
        )
        val bytes = roundTrip(PDPage(PDRectangle.A4), marks)
        PDDocument.load(bytes).use { doc -> assertEquals(1, doc.numberOfPages) }
    }
}
