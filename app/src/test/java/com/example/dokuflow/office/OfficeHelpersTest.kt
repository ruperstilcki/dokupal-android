package com.example.dokuflow.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

class OfficeHelpersTest {

    // region Format detection

    @Test
    fun `extension decides the format`() {
        assertEquals(OfficeFormat.DOCX, OfficeFormat.detect("Report.DOCX", "application/octet-stream"))
        assertEquals(OfficeFormat.ODS, OfficeFormat.detect("budget.ods", null))
        assertEquals(OfficeFormat.CSV, OfficeFormat.detect("data.tsv", "text/plain"))
        assertEquals(OfficeFormat.PPTX, OfficeFormat.detect("deck.ppsx", null))
    }

    @Test
    fun `MIME type is used when the name has no known extension`() {
        assertEquals(
            OfficeFormat.XLSX,
            OfficeFormat.detect("attachment", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
        )
        assertEquals(OfficeFormat.TXT, OfficeFormat.detect("notes", "text/x-log; charset=utf-8"))
        assertEquals(OfficeFormat.CSV, OfficeFormat.detect(null, "TEXT/CSV"))
    }

    @Test
    fun `PDF and unknown files go to the PDF viewer`() {
        assertNull(OfficeFormat.detect("scan.pdf", "text/plain"))
        assertNull(OfficeFormat.detect("file", "application/pdf"))
        assertNull(OfficeFormat.detect("file.bin", "application/octet-stream"))
        assertNull(OfficeFormat.detect(null, null))
        assertEquals(DocumentFamily.PDF, OfficeFormat.familyOf("x.pdf", null))
        assertEquals(DocumentFamily.PRESENTATION, OfficeFormat.familyOf("x.odp", null))
    }

    @Test
    fun `picker offers PDF first and no duplicates`() {
        val types = OfficeFormat.PICKER_MIME_TYPES.toList()
        assertEquals(OfficeFormat.PDF_MIME, types.first())
        assertEquals(types.size, types.toSet().size)
    }

    // endregion

    // region Number formats

    private fun fmt(value: Double, id: Int, code: String? = null, date1904: Boolean = false) =
        NumberFormats.format(value, id, code, date1904, Locale.US)

    @Test
    fun `built-in number formats`() {
        assertEquals("1235", fmt(1234.5, 1))
        assertEquals("1,234.50", fmt(1234.5, 4))
        assertEquals("13%", fmt(0.125, 9))
        assertEquals("12.50%", fmt(0.125, 10))
        assertEquals("1.23E+04", fmt(12345.0, 11))
    }

    @Test
    fun `general format hides floating point noise`() {
        assertEquals("0.3", fmt(0.1 + 0.2, 0))
        assertEquals("42", fmt(42.0, 0))
        assertEquals("-7.25", fmt(-7.25, 0))
    }

    @Test
    fun `sections, literals and negative numbers`() {
        assertEquals("(1,234.50)", fmt(-1234.5, 0, "#,##0.00;(#,##0.00)"))
        assertEquals("$1,235", fmt(1234.5, 0, "\"$\"#,##0"))
        assertEquals("-5", fmt(-5.0, 0, "0"))
        assertEquals("1234.5 kg", fmt(1234.5, 0, "0.0\" kg\""))
    }

    @Test
    fun `dates use the 1900 and 1904 systems`() {
        assertEquals("2023-03-15", fmt(45000.0, 0, "yyyy-mm-dd"))
        assertEquals("2027-03-16", fmt(45000.0, 0, "yyyy-mm-dd", date1904 = true))
        assertEquals("15 Mar 2023", fmt(45000.0, 0, "d mmm yyyy"))
        assertEquals("12:00", fmt(45000.5, 0, "hh:mm"))
    }

    // endregion

    // region CSV and sheets

    private fun parse(text: String, delimiter: Char = ','): List<List<String>> {
        val rows = ArrayList<List<String>>()
        TextConverters.parseCsv(text, delimiter) { rows += it; true }
        return rows
    }

    @Test
    fun `CSV quoting follows RFC 4180`() {
        val rows = parse("name,note\r\n\"Smith, J\",\"said \"\"hi\"\"\nthen left\"\nlast,\n")
        assertEquals(listOf("name", "note"), rows[0])
        assertEquals(listOf("Smith, J", "said \"hi\"\nthen left"), rows[1])
        assertEquals(listOf("last", ""), rows[2])
        assertEquals(3, rows.size)
    }

    @Test
    fun `CSV without trailing newline keeps the last row`() {
        assertEquals(listOf(listOf("a", "b"), listOf("c", "d")), parse("a,b\nc,d"))
    }

    @Test
    fun `delimiter is detected from content`() {
        assertEquals(';', TextConverters.detectDelimiter("a;b;c\n1;2,5;3\n", "data.csv"))
        assertEquals(',', TextConverters.detectDelimiter("a,b,\"x;y;z\"\n1,2,3\n", "data.csv"))
        assertEquals('\t', TextConverters.detectDelimiter("a,b", "data.tsv"))
    }

    @Test
    fun `text decoding falls back to Windows-1252`() {
        assertEquals("Čačak", TextConverters.decode("Čačak".toByteArray(Charsets.UTF_8)))
        assertEquals("café", TextConverters.decode(byteArrayOf(0x63, 0x61, 0x66, 0xE9.toByte())))
        assertEquals("x", TextConverters.decode(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte(), 0x78)))
    }

    @Test
    fun `cell references`() {
        assertEquals(0 to 0, SheetGrid.parseReference("A1"))
        assertEquals(11 to 27, SheetGrid.parseReference("AB12"))
        assertEquals(2 to 2, SheetGrid.parseReference("\$C\$3"))
        assertNull(SheetGrid.parseReference("12"))
        assertNull(SheetGrid.parseReference("A0"))
        assertNull(SheetGrid.parseReference("AB"))
        assertEquals("A", SheetGrid.columnName(0))
        assertEquals("Z", SheetGrid.columnName(25))
        assertEquals("AB", SheetGrid.columnName(27))
    }

    @Test
    fun `HTML escaping and link filtering`() {
        assertEquals("&lt;b&gt; &amp; &quot;", escapeHtml("<b> & \""))
        assertEquals("https://example.com", safeLink(" https://example.com "))
        assertEquals("#top", safeLink("#top"))
        assertNull(safeLink("javascript:alert(1)"))
        assertNull(safeLink("file:///etc/passwd"))
        assertNull(safeLink("content://x/y"))
    }

    // endregion
}
