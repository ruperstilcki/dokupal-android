package com.example.dokuflow.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.util.Locale

/** Word, Excel and PowerPoint 97-2003 files saved by LibreOffice (test resources in legacy/). */
class LegacyFormatsTest {

    private fun resource(name: String): File {
        val copy = File.createTempFile("legacy", ".bin")
        copy.deleteOnExit()
        javaClass.classLoader!!.getResourceAsStream("legacy/$name")!!.use { input -> copy.outputStream().use { input.copyTo(it) } }
        return copy
    }

    private fun convert(name: String, hint: OfficeFormat = OfficeFormat.detect(name, null)!!): RenderedDocument =
        OfficeConversion.convert(resource(name), name, hint, OfficeLabels(), Locale.US)

    @Test
    fun `doc shows text, formatting, lists, tables, footnotes and pictures`() {
        convert("report.doc").use { doc ->
            assertEquals(OfficeFormat.DOC, doc.format)
            val html = doc.pages.single().html
            val text = html.visibleText()
            assertTrue(text, "Quarterly Report 2026" in text)
            assertTrue("<h1" in html)
            assertTrue("font-weight:bold" in html)
            assertTrue("background:#FFFF00" in html) // Highlight.
            assertTrue(text, "Serbian letters: čćđšž ČĆĐŠŽ, Ћирилица: Љубав" in text)
            assertTrue(text, "1. Hire two engineers" in text)
            assertTrue(text, "a) Backend" in text)
            assertTrue("<table" in html && "Merged total row: 4,416" in text)
            assertTrue("href=\"https://" in html)
            assertTrue(text, "The footnote explains the numbers." in text)
            assertTrue(text, "zebra" in text)
            val picture = Regex(Regex.escape(OfficeHtml.BASE_URL) + "([^\"]+)").find(html)!!.groupValues[1]
            assertTrue(doc.openResource(picture)!!.use { it.readBytes() }.size > 100)
            // Field codes (e.g. HYPERLINK "...") are not shown, only their results.
            assertTrue(text, "HYPERLINK" !in text)
        }
    }

    @Test
    fun `xls shows sheets with formatted values`() {
        convert("budget.xls").use { doc ->
            assertEquals(OfficeFormat.XLS, doc.format)
            assertEquals(listOf("Budget", "Notes"), doc.pages.map { it.title })
            val html = doc.pages[0].html
            val text = html.visibleText()
            assertTrue(text, "Regional budget (EUR)" in text)
            assertTrue(text, "1,200.50 €" in text)
            assertTrue(text, "12.0%" in text)
            assertTrue(text, "15.01.2026." in text)
            assertTrue(text, "4,427.65 €" in text) // A formula's saved result.
            assertTrue("colspan=\"5\"" in html)
            assertTrue("font-weight:bold" in html)
        }
    }

    @Test
    fun `ppt shows slides with text, shapes and pictures`() {
        convert("deck.ppt").use { doc ->
            assertEquals(OfficeFormat.PPT, doc.format)
            val html = doc.pages.single().html
            val text = html.visibleText()
            assertEquals(3, Regex("class=\"slide\"").findAll(html).count())
            for (expected in listOf("DokuFlow Preview", "Agenda", "What customers asked for", "Office files: čćđšž", "Rectangle", "Ellipse", "zebra")) {
                assertTrue("$expected in $text", expected in text)
            }
            assertTrue("border-radius:50%" in html)
            assertTrue("<line" in html)
            val picture = Regex(Regex.escape(OfficeHtml.BASE_URL) + "([^\"]+)").find(html)!!.groupValues[1]
            assertTrue(doc.openResource(picture)!!.use { it.readBytes() }.size > 100)
        }
    }

    @Test
    fun `content decides the format, not the extension`() {
        // A Word 97 file named .docx, and an Excel file named .doc.
        convert("report.doc", OfficeFormat.DOCX).use { assertEquals(OfficeFormat.DOC, it.format) }
        convert("budget.xls", OfficeFormat.DOC).use { assertEquals(OfficeFormat.XLS, it.format) }
    }

    @Test
    fun `broken legacy files are reported as damaged`() {
        val bytes = javaClass.classLoader!!.getResourceAsStream("legacy/report.doc")!!.use { it.readBytes() }
        val truncated = File.createTempFile("legacy", ".doc").apply {
            deleteOnExit()
            writeBytes(bytes.copyOf(600))
        }
        try {
            OfficeConversion.convert(truncated, "x.doc", OfficeFormat.DOC, OfficeLabels(), Locale.US).close()
            fail("expected an error")
        } catch (e: OfficeException) {
            assertEquals(OfficeException.Reason.DAMAGED, e.reason)
        }
    }

    @Test
    fun `detects legacy formats by extension and type`() {
        assertEquals(OfficeFormat.DOC, OfficeFormat.detect("a.DOC", null))
        assertEquals(OfficeFormat.XLS, OfficeFormat.detect(null, "application/vnd.ms-excel"))
        assertEquals(OfficeFormat.PPT, OfficeFormat.detect("slides.pps", null))
        assertEquals(DocumentFamily.PRESENTATION, OfficeFormat.familyOf("old.ppt", null))
    }
}
