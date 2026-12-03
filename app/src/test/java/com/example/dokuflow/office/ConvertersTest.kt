package com.example.dokuflow.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.xmlpull.v1.XmlPullParserException
import java.util.Locale

class ConvertersTest {

    private val labels = OfficeLabels()

    @Before
    fun setUp() = useJvmXmlParser()

    // region DOCX

    private val w = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private val r = OFFICE_DOC_REL

    private fun docx(body: String, extraRels: String = "", prolog: String = ""): ConvertedDocument {
        val file = zipOf(
            "_rels/.rels" to relationships(Triple("rId1", "officeDocument", "word/document.xml")),
            "word/_rels/document.xml.rels" to
                "<Relationships xmlns=\"$REL_NS\">" +
                "<Relationship Id=\"rStyles\" Type=\"$r/styles\" Target=\"styles.xml\"/>$extraRels</Relationships>",
            "word/styles.xml" to """
                <w:styles xmlns:w="$w">
                  <w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/></w:style>
                  <w:style w:type="paragraph" w:styleId="Heading1"><w:name w:val="heading 1"/><w:basedOn w:val="Normal"/>
                    <w:pPr><w:outlineLvl w:val="0"/></w:pPr><w:rPr><w:b/><w:sz w:val="32"/></w:rPr></w:style>
                </w:styles>
            """.trimIndent(),
            "word/document.xml" to "$prolog<w:document xmlns:w=\"$w\" xmlns:r=\"$r\"><w:body>$body</w:body></w:document>",
        )
        return OfficePackage(file).use { DocxConverter(it, labels).convert() }
    }

    @Test
    fun `docx paragraphs, headings, formatting and tables`() {
        val result = docx(
            """
            <w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>Annual report</w:t></w:r></w:p>
            <w:p><w:r><w:t xml:space="preserve">Plain and </w:t></w:r><w:r><w:rPr><w:b/><w:i/></w:rPr><w:t>bold italic</w:t></w:r></w:p>
            <w:tbl>
              <w:tr><w:tc><w:p><w:r><w:t>A1</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>B1</w:t></w:r></w:p></w:tc></w:tr>
              <w:tr><w:tc><w:tcPr><w:gridSpan w:val="2"/></w:tcPr><w:p><w:r><w:t>Wide</w:t></w:r></w:p></w:tc></w:tr>
            </w:tbl>
            <w:p><w:r><w:t>Šđčćž ünïcode</w:t></w:r></w:p>
            """.trimIndent(),
        )
        val html = result.body
        assertFalse(result.truncated)
        assertTrue(html, Regex("<h1[^>]*>.*Annual report.*</h1>", RegexOption.DOT_MATCHES_ALL).containsMatchIn(html))
        assertTrue(html, html.contains("font-weight:bold") || html.contains("<b>") || html.contains("<strong>"))
        assertTrue(html, html.contains("font-style:italic") || html.contains("<i>") || html.contains("<em>"))
        assertTrue(html, html.contains("<table"))
        assertTrue(html, html.contains("colspan=\"2\""))
        assertEquals("Annual report Plain and bold italic A1 B1 Wide Šđčćž ünïcode", html.visibleText())
    }

    @Test
    fun `docx lists are numbered`() {
        val file = zipOf(
            "_rels/.rels" to relationships(Triple("rId1", "officeDocument", "word/document.xml")),
            "word/_rels/document.xml.rels" to relationships(Triple("rNum", "numbering", "numbering.xml")),
            "word/numbering.xml" to """
                <w:numbering xmlns:w="$w">
                  <w:abstractNum w:abstractNumId="0"><w:lvl w:ilvl="0"><w:start w:val="1"/><w:numFmt w:val="decimal"/><w:lvlText w:val="%1."/></w:lvl></w:abstractNum>
                  <w:num w:numId="5"><w:abstractNumId w:val="0"/></w:num>
                </w:numbering>
            """.trimIndent(),
            "word/document.xml" to """
                <w:document xmlns:w="$w"><w:body>
                  <w:p><w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="5"/></w:numPr></w:pPr><w:r><w:t>First</w:t></w:r></w:p>
                  <w:p><w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="5"/></w:numPr></w:pPr><w:r><w:t>Second</w:t></w:r></w:p>
                </w:body></w:document>
            """.trimIndent(),
        )
        val html = OfficePackage(file).use { DocxConverter(it, labels).convert() }.body
        assertEquals("1. First 2. Second", html.visibleText())
    }

    @Test
    fun `docx content cannot inject markup or scripts`() {
        val html = docx(
            """
            <w:p><w:r><w:t>&lt;script&gt;alert(1)&lt;/script&gt; &lt;img src=x onerror=alert(1)&gt;</w:t></w:r></w:p>
            <w:p><w:hyperlink r:id="rBad"><w:r><w:t>bad link</w:t></w:r></w:hyperlink></w:p>
            <w:p><w:hyperlink r:id="rGood"><w:r><w:t>good link</w:t></w:r></w:hyperlink></w:p>
            """.trimIndent(),
            extraRels = "<Relationship Id=\"rBad\" Type=\"$r/hyperlink\" Target=\"javascript:alert(1)\" TargetMode=\"External\"/>" +
                "<Relationship Id=\"rGood\" Type=\"$r/hyperlink\" Target=\"https://example.com/?a=1&amp;b=&quot;2&quot;\" TargetMode=\"External\"/>",
        ).body
        assertFalse(html, html.contains("<script"))
        assertFalse(html, html.contains("<img src=x"))
        assertFalse(html, html.contains("javascript:"))
        assertTrue(html, html.contains("href=\"https://example.com/?a=1&amp;b=&quot;2&quot;\""))
        assertTrue(html.visibleText().contains("<script>alert(1)</script>"))
    }

    @Test
    fun `docx entity declarations are never expanded`() {
        val prolog = "<?xml version=\"1.0\"?><!DOCTYPE w:document [<!ENTITY secret SYSTEM \"file:///etc/hostname\"><!ENTITY big \"EXPANDED\">]>"
        try {
            val html = docx("<w:p><w:r><w:t>a&big;b&secret;c</w:t></w:r></w:p>", prolog = prolog).body
            assertFalse(html, html.contains("EXPANDED"))
        } catch (_: XmlPullParserException) {
            // Refusing the file is fine too.
        } catch (e: OfficeException) {
            assertEquals(OfficeException.Reason.DAMAGED, e.reason)
        }
    }

    @Test
    fun `empty docx says so`() {
        assertEquals(labels.emptyDocument, docx("").body.visibleText())
    }

    // endregion

    // region XLSX

    private val x = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"

    @Test
    fun `xlsx sheets, shared strings, number formats and merges`() {
        val file = zipOf(
            "_rels/.rels" to relationships(Triple("rId1", "officeDocument", "xl/workbook.xml")),
            "xl/_rels/workbook.xml.rels" to relationships(
                Triple("rS1", "worksheet", "worksheets/sheet1.xml"),
                Triple("rS2", "worksheet", "worksheets/sheet2.xml"),
                Triple("rS3", "worksheet", "worksheets/sheet3.xml"),
                Triple("rSS", "sharedStrings", "sharedStrings.xml"),
                Triple("rSt", "styles", "styles.xml"),
            ),
            "xl/workbook.xml" to """
                <workbook xmlns="$x" xmlns:r="$r"><sheets>
                  <sheet name="Budget" sheetId="1" r:id="rS1"/>
                  <sheet name="Secret" sheetId="2" state="hidden" r:id="rS2"/>
                  <sheet name="Empty" sheetId="3" r:id="rS3"/>
                </sheets></workbook>
            """.trimIndent(),
            "xl/sharedStrings.xml" to """
                <sst xmlns="$x"><si><t>Item</t></si><si><t>Price</t></si><si><r><t>Rich </t></r><r><rPr><b/></rPr><t>text</t></r></si></sst>
            """.trimIndent(),
            "xl/styles.xml" to """
                <styleSheet xmlns="$x">
                  <numFmts count="1"><numFmt numFmtId="164" formatCode="#,##0.00 &quot;RSD&quot;"/></numFmts>
                  <fonts><font/><font><b/></font></fonts>
                  <fills><fill/><fill/></fills>
                  <cellXfs>
                    <xf numFmtId="0" fontId="0"/>
                    <xf numFmtId="164" fontId="0" applyNumberFormat="1"/>
                    <xf numFmtId="14" fontId="1" applyFont="1"/>
                    <xf numFmtId="10" fontId="0"/>
                  </cellXfs>
                </styleSheet>
            """.trimIndent(),
            "xl/worksheets/sheet1.xml" to """
                <worksheet xmlns="$x"><sheetData>
                  <row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c></row>
                  <row r="2"><c r="A2" t="s"><v>2</v></c><c r="B2" s="1"><v>1234.5</v></c></row>
                  <row r="3"><c r="A3" t="inlineStr"><is><t>Inline</t></is></c><c r="B3" s="3"><v>0.256</v></c></row>
                  <row r="4"><c r="A4" t="b"><v>1</v></c><c r="B4" t="e"><v>#DIV/0!</v></c><c r="C4" t="str"><f>A1</f><v>Item</v></c></row>
                  <row r="6"><c r="A6"><v>1</v></c></row>
                </sheetData><mergeCells><mergeCell ref="A6:C6"/></mergeCells></worksheet>
            """.trimIndent(),
            "xl/worksheets/sheet2.xml" to "<worksheet xmlns=\"$x\"><sheetData/></worksheet>",
            "xl/worksheets/sheet3.xml" to "<worksheet xmlns=\"$x\"><sheetData/></worksheet>",
        )
        val sheets = OfficePackage(file).use { XlsxConverter(it, labels, Locale.US).convert() }
        assertEquals(listOf("Budget", "Empty"), sheets.map { it.name })
        val html = sheets[0].body
        val text = html.visibleText()
        for (expected in listOf("Item", "Price", "Rich text", "1,234.50 RSD", "Inline", "25.60%", "TRUE", "#DIV/0!")) {
            assertTrue("missing $expected in $text", text.contains(expected))
        }
        assertTrue(html, html.contains("colspan=\"3\""))
        assertTrue(sheets[1].body.visibleText().contains(labels.emptySheet))
    }

    // endregion

    // region OpenDocument

    private val odfNs = """xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
        xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0"
        xmlns:table="urn:oasis:names:tc:opendocument:xmlns:table:1.0"
        xmlns:style="urn:oasis:names:tc:opendocument:xmlns:style:1.0"
        xmlns:fo="urn:oasis:names:tc:opendocument:xmlns:xsl-fo-compatible:1.0"
        xmlns:xlink="http://www.w3.org/1999/xlink" office:version="1.3""""

    @Test
    fun `odt headings, styled spans, lists and links`() {
        val file = zipOf(
            "mimetype" to "application/vnd.oasis.opendocument.text",
            "content.xml" to """
                <office:document-content $odfNs>
                  <office:automatic-styles>
                    <style:style style:name="T1" style:family="text"><style:text-properties fo:font-weight="bold"/></style:style>
                  </office:automatic-styles>
                  <office:body><office:text>
                    <text:h text:outline-level="1">Title</text:h>
                    <text:p>Hello <text:span text:style-name="T1">world</text:span><text:s text:c="2"/>end</text:p>
                    <text:list><text:list-item><text:p>One</text:p></text:list-item><text:list-item><text:p>Two</text:p></text:list-item></text:list>
                    <text:p><text:a xlink:href="javascript:alert(1)">bad</text:a> <text:a xlink:href="https://example.org">good</text:a></text:p>
                  </office:text></office:body>
                </office:document-content>
            """.trimIndent(),
        )
        val html = OfficePackage(file).use { OdtConverter(it, labels).convert() }.body
        assertTrue(html, Regex("<h1[^>]*>Title</h1>").containsMatchIn(html))
        assertTrue(html, html.contains("font-weight:bold"))
        assertTrue(html, html.contains("href=\"https://example.org\""))
        assertFalse(html, html.contains("javascript:"))
        val text = html.visibleText()
        assertTrue(text, text.contains("Hello world"))
        assertTrue(text, text.contains("One") && text.contains("Two") && text.contains("bad") && text.contains("good"))
    }

    @Test
    fun `ods repeated cells and rows are expanded, trailing blanks dropped`() {
        val file = zipOf(
            "mimetype" to "application/vnd.oasis.opendocument.spreadsheet",
            "content.xml" to """
                <office:document-content $odfNs>
                  <office:body><office:spreadsheet>
                    <table:table table:name="Data">
                      <table:table-row>
                        <table:table-cell office:value-type="string"><text:p>x</text:p></table:table-cell>
                        <table:table-cell table:number-columns-repeated="2" office:value-type="float" office:value="7"><text:p>7</text:p></table:table-cell>
                        <table:table-cell table:number-columns-repeated="16380"/>
                      </table:table-row>
                      <table:table-row table:number-rows-repeated="1048575"><table:table-cell table:number-columns-repeated="16384"/></table:table-row>
                    </table:table>
                    <table:table table:name="Second"><table:table-row><table:table-cell office:value-type="string"><text:p>y</text:p></table:table-cell></table:table-row></table:table>
                  </office:spreadsheet></office:body>
                </office:document-content>
            """.trimIndent(),
        )
        val sheets = OfficePackage(file).use { OdsConverter(it, labels).convert() }
        assertEquals(listOf("Data", "Second"), sheets.map { it.name })
        assertFalse(sheets[0].truncated)
        assertTrue(sheets[0].body.visibleText().contains("x 7 7"))
        // Columns A-C only, not thousands of empty ones.
        assertFalse(sheets[0].body.contains(">D<"))
        assertTrue(sheets[1].body.visibleText().contains("y"))
    }

    // endregion

    // region Presentations

    private val a = "http://schemas.openxmlformats.org/drawingml/2006/main"
    private val p = "http://schemas.openxmlformats.org/presentationml/2006/main"

    @Test
    fun `pptx slides keep size, text and order without masters`() {
        fun slide(text: String) = """
            <p:sld xmlns:p="$p" xmlns:a="$a"><p:cSld><p:spTree>
              <p:sp><p:nvSpPr><p:cNvPr id="2" name="Box"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr>
                <p:spPr><a:xfrm><a:off x="914400" y="914400"/><a:ext cx="3657600" cy="914400"/></a:xfrm><a:prstGeom prst="rect"/>
                  <a:solidFill><a:srgbClr val="FFCC00"/></a:solidFill></p:spPr>
                <p:txBody><a:bodyPr/><a:p><a:r><a:rPr sz="2400" b="1"/><a:t>$text</a:t></a:r></a:p></p:txBody></p:sp>
            </p:spTree></p:cSld></p:sld>
        """.trimIndent()
        val file = zipOf(
            "_rels/.rels" to relationships(Triple("rId1", "officeDocument", "ppt/presentation.xml")),
            "ppt/_rels/presentation.xml.rels" to relationships(
                Triple("r2", "slide", "slides/slide2.xml"),
                Triple("r1", "slide", "slides/slide1.xml"),
            ),
            "ppt/presentation.xml" to """
                <p:presentation xmlns:p="$p" xmlns:r="$r">
                  <p:sldIdLst><p:sldId id="256" r:id="r1"/><p:sldId id="257" r:id="r2"/></p:sldIdLst>
                  <p:sldSz cx="12192000" cy="6858000"/>
                </p:presentation>
            """.trimIndent(),
            "ppt/slides/slide1.xml" to slide("First slide"),
            "ppt/slides/slide2.xml" to slide("Second &amp; last"),
        )
        val slides = OfficePackage(file).use { PptxConverter(it, labels).convert() }
        assertEquals(960f, slides.width, 0.01f)
        assertEquals(540f, slides.height, 0.01f)
        val text = slides.body.visibleText()
        assertTrue(text, text.indexOf("First slide") in 0 until text.indexOf("Second & last"))
        assertTrue(slides.body, slides.body.contains("#FFCC00", ignoreCase = true))
    }

    @Test
    fun `odp pages and text frames`() {
        val file = zipOf(
            "mimetype" to "application/vnd.oasis.opendocument.presentation",
            "content.xml" to """
                <office:document-content $odfNs
                    xmlns:draw="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0"
                    xmlns:svg="urn:oasis:names:tc:opendocument:xmlns:svg-compatible:1.0"
                    xmlns:presentation="urn:oasis:names:tc:opendocument:xmlns:presentation:1.0">
                  <office:body><office:presentation>
                    <draw:page draw:name="page1">
                      <draw:frame svg:x="2cm" svg:y="2cm" svg:width="20cm" svg:height="3cm" presentation:class="title">
                        <draw:text-box><text:p>Hello ODP</text:p></draw:text-box>
                      </draw:frame>
                    </draw:page>
                    <draw:page draw:name="page2"><draw:frame svg:x="1cm" svg:y="1cm" svg:width="5cm" svg:height="2cm"><draw:text-box><text:p>Page two</text:p></draw:text-box></draw:frame></draw:page>
                  </office:presentation></office:body>
                </office:document-content>
            """.trimIndent(),
        )
        val slides = OfficePackage(file).use { OdpConverter(it, labels).convert() }
        val text = slides.body.visibleText()
        assertTrue(text, text.contains("Hello ODP") && text.contains("Page two"))
        assertTrue(slides.width > 0 && slides.height > 0)
    }

    // endregion

    @Test
    fun `missing main part is reported as damaged`() {
        val file = zipOf("_rels/.rels" to relationships(Triple("rId1", "officeDocument", "word/document.xml")))
        try {
            OfficePackage(file).use { DocxConverter(it, labels).convert() }
            fail("expected an exception")
        } catch (e: OfficeException) {
            assertEquals(OfficeException.Reason.DAMAGED, e.reason)
        }
    }
}
