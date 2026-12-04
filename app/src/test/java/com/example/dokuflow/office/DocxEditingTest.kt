package com.example.dokuflow.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipFile

class DocxEditingTest {

    @Before
    fun setUp() = useJvmXmlParser()

    private val ns = "xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\" " +
        "xmlns:w14=\"http://schemas.microsoft.com/office/word/2010/wordml\""

    private fun document(body: String) = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n" +
        "<w:document $ns><w:body>$body<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/></w:sectPr></w:body></w:document>"

    private val styles = """<?xml version="1.0"?><w:styles $ns>
        <w:docDefaults><w:rPrDefault><w:rPr><w:sz w:val="22"/></w:rPr></w:rPrDefault></w:docDefaults>
        <w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/></w:style>
        <w:style w:type="paragraph" w:styleId="Heading1"><w:name w:val="heading 1"/><w:basedOn w:val="Normal"/><w:rPr><w:b/><w:sz w:val="32"/></w:rPr></w:style>
        <w:style w:type="character" w:styleId="Strong"><w:name w:val="Strong"/><w:rPr><w:b/></w:rPr></w:style>
    </w:styles>"""

    private fun flags(p: EditableParagraph, index: Int) = CharFormat.flags(p.styles[index])

    @Test
    fun `reads text, formatting and which paragraphs can be edited`() {
        val xml = document(
            "<w:p><w:pPr><w:pStyle w:val=\"Heading1\"/></w:pPr><w:r><w:t>Title</w:t></w:r></w:p>" +
                "<w:p><w:r><w:rPr><w:rFonts w:ascii=\"Arial\"/><w:b/></w:rPr><w:t xml:space=\"preserve\">Bold </w:t></w:r>" +
                "<w:proofErr w:type=\"spellStart\"/><w:r><w:rPr><w:i/></w:rPr><w:t>it&amp;al</w:t></w:r><w:r><w:tab/><w:t>x</w:t></w:r></w:p>" +
                "<w:tbl><w:tr><w:tc><w:p><w:r><w:t>Cell</w:t></w:r></w:p></w:tc></w:tr></w:tbl>" +
                "<w:p><w:hyperlink r:id=\"rId4\"><w:r><w:t>link</w:t></w:r></w:hyperlink></w:p>" +
                "<w:p><w:r><w:drawing><wp:inline><w:p><w:r><w:t>inside</w:t></w:r></w:p></wp:inline></w:drawing></w:r></w:p>" +
                "<w:p/>",
        )
        val doc = DocxText(xml, styles).read()
        val ps = doc.paragraphs
        // Text boxes inside a picture are shown with their paragraph, which stays read-only.
        assertEquals(listOf("Title", "Bold it&al\tx", "Cell", "link", "inside", ""), ps.map { it.text })
        assertEquals(listOf(true, true, true, false, false, true), ps.map { it.editable })
        assertEquals(1, ps[0].heading)
        // Bold comes from the heading style.
        assertEquals(CharFormat.BOLD, flags(ps[0], 0))
        assertEquals(CharFormat.BOLD, flags(ps[1], 0))
        assertEquals(CharFormat.ITALIC, flags(ps[1], 5))
        assertEquals(0, flags(ps[1], 10))
        assertTrue(ps[2].inTable)
    }

    @Test
    fun `only changed paragraphs are rewritten and the rest stays byte for byte`() {
        val first = "<w:p w14:paraId=\"1A2B\" w:rsidR=\"00AB\"><w:pPr><w:jc w:val=\"center\"/></w:pPr>" +
            "<w:bookmarkStart w:id=\"0\" w:name=\"intro\"/><w:r><w:rPr><w:color w:val=\"FF0000\"/><w:sz w:val=\"28\"/></w:rPr><w:t>Hello world</w:t></w:r><w:bookmarkEnd w:id=\"0\"/></w:p>"
        val second = "<w:p><w:r><w:t>Keep   me &lt;exactly&gt;</w:t></w:r></w:p>"
        val xml = document(first + second)
        val text = DocxText(xml, styles)
        val p = text.read().paragraphs[0]
        // Make "world" bold and add an exclamation mark that continues its formatting.
        val newText = "Hello world!"
        val styles = IntArray(newText.length) { i -> if (i >= 6) p.styles[0] or CharFormat.BOLD else p.styles[0] }
        val patched = text.patch(mapOf(0 to ParagraphEdit(newText, styles)))

        assertTrue(second in patched)
        assertTrue("<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/></w:sectPr>" in patched)
        assertTrue("w14:paraId=\"1A2B\"" in patched)
        assertTrue("<w:jc w:val=\"center\"/>" in patched)
        assertTrue("w:name=\"intro\"" in patched)
        assertTrue(
            patched,
            "<w:r><w:rPr><w:b/><w:color w:val=\"FF0000\"/><w:sz w:val=\"28\"/></w:rPr><w:t xml:space=\"preserve\">world!</w:t></w:r>" in patched,
        )
        val again = DocxText(patched, this.styles).read().paragraphs
        assertEquals("Hello world!", again[0].text)
        assertEquals(0, flags(again[0], 0))
        assertEquals(CharFormat.BOLD, flags(again[0], 6))
        assertEquals("Keep   me <exactly>", again[1].text)
    }

    @Test
    fun `turning off style formatting writes it explicitly`() {
        val xml = document("<w:p><w:pPr><w:pStyle w:val=\"Heading1\"/></w:pPr><w:r><w:t>Head</w:t></w:r></w:p>")
        val text = DocxText(xml, styles)
        val base = text.read().paragraphs[0].styles[0]
        val plain = base and CharFormat.FLAGS.inv()
        val patched = text.patch(mapOf(0 to ParagraphEdit("Head", intArrayOf(plain, plain, base or CharFormat.UNDERLINE, base))))
        assertTrue(patched, "<w:b w:val=\"0\"/>" in patched)
        assertTrue(patched, "<w:u w:val=\"single\"/>" in patched)
        val again = DocxText(patched, styles).read().paragraphs[0]
        assertEquals(listOf(0, 0, CharFormat.BOLD or CharFormat.UNDERLINE, CharFormat.BOLD), (0..3).map { flags(again, it) })
    }

    @Test
    fun `a new line splits the paragraph and keeps its settings`() {
        val xml = document(
            "<w:p w14:paraId=\"77\"><w:pPr><w:numPr><w:ilvl w:val=\"0\"/><w:numId w:val=\"3\"/></w:numPr>" +
                "<w:sectPr><w:type w:val=\"nextPage\"/></w:sectPr></w:pPr><w:r><w:t>One</w:t></w:r></w:p>",
        )
        val text = DocxText(xml, styles)
        val p = text.read().paragraphs[0]
        assertTrue(p.listItem)
        val typed = "One\nTwo & <three>"
        val patched = text.patch(mapOf(0 to ParagraphEdit(typed, IntArray(typed.length) { p.styles[0] })))
        val again = DocxText(patched, styles).read().paragraphs
        assertEquals(listOf("One", "Two & <three>"), again.map { it.text })
        assertTrue(again.all { it.listItem })
        // Section settings stay on the last paragraph, and paragraph ids are not duplicated.
        assertEquals(patched, 1, Regex("nextPage").findAll(patched).count())
        assertTrue(patched, patched.indexOf("nextPage") > patched.indexOf(">One<"))
        assertEquals(patched, 1, Regex("paraId").findAll(patched).count())
    }

    @Test
    fun `typing into an empty paragraph uses its mark formatting`() {
        val xml = document("<w:p><w:pPr><w:rPr><w:color w:val=\"00FF00\"/><w:ins w:id=\"1\" w:author=\"A\"/></w:rPr></w:pPr></w:p><w:p/>")
        val text = DocxText(xml, styles)
        val ps = text.read().paragraphs
        val patched = text.patch(
            mapOf(
                0 to ParagraphEdit("Hi", IntArray(2) { ps[0].typingStyle }),
                1 to ParagraphEdit("There", IntArray(5) { ps[1].typingStyle or CharFormat.ITALIC }),
            ),
        )
        assertTrue(patched, "<w:r><w:rPr><w:color w:val=\"00FF00\"/></w:rPr><w:t xml:space=\"preserve\">Hi</w:t></w:r>" in patched)
        assertTrue(patched, "<w:p><w:r><w:rPr><w:i/></w:rPr><w:t xml:space=\"preserve\">There</w:t></w:r></w:p>" in patched)
    }

    @Test
    fun `locked paragraphs are never rewritten`() {
        val xml = document("<w:p><w:r><w:fldChar w:fldCharType=\"begin\"/></w:r><w:r><w:instrText>PAGE</w:instrText></w:r><w:r><w:t>3</w:t></w:r></w:p>")
        val text = DocxText(xml, styles)
        val p = text.read().paragraphs.single()
        assertFalse(p.editable)
        assertEquals("3", p.text)
        assertEquals(xml, text.patch(mapOf(0 to ParagraphEdit("x", intArrayOf(0)))))
    }

    @Test
    fun `other prefixes and the default namespace work`() {
        val xml = "<document xmlns=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><body><p><r><t>Plain</t></r></p></body></document>"
        val text = DocxText(xml, null)
        assertEquals("Plain", text.read().paragraphs.single().text)
        val patched = text.patch(mapOf(0 to ParagraphEdit("Plain!", IntArray(6) { CharFormat.BOLD })))
        assertTrue(patched, "<p><r><rPr><b/></rPr><t xml:space=\"preserve\">Plain!</t></r></p>" in patched)
    }

    @Test
    fun `saving writes a copy with the changed document part`() {
        val source = zipOf(
            "[Content_Types].xml" to "<Types/>",
            "_rels/.rels" to relationships(Triple("rId1", "officeDocument", "word/document.xml")),
            "word/document.xml" to document("<w:p><w:r><w:t>Old text</w:t></w:r></w:p>"),
            "word/_rels/document.xml.rels" to relationships(Triple("rId1", "styles", "styles.xml")),
            "word/styles.xml" to styles,
            "word/media/x.bin" to "picture",
        )
        val doc = DocxEditor.read(source)
        val style = doc.paragraphs[0].styles[0]
        val out = ByteArrayOutputStream()
        DocxEditor.save(source, mapOf(0 to ParagraphEdit("New text", IntArray(8) { style })), out)
        val copy = File.createTempFile("docx-edit", ".docx").apply {
            deleteOnExit()
            writeBytes(out.toByteArray())
        }
        assertEquals("New text", DocxEditor.read(copy).paragraphs.single().text)
        ZipFile(copy).use { zip ->
            assertEquals("picture", zip.getInputStream(zip.getEntry("word/media/x.bin")).use { String(it.readBytes()) })
            assertEquals(6, zip.size())
        }
    }

    @Test
    fun `typed text takes the style around it and toggling works on a selection`() {
        val b = CharFormat.BOLD
        // "ab" -> "aXb": X continues the style of "a".
        assertEquals(listOf(b, b, 0), StyledText.afterChange("ab", intArrayOf(b, 0), "aXb", null, 0).toList())
        // Typing at the start takes the first character's style; a pending style wins.
        assertEquals(listOf(0, 0), StyledText.afterChange("a", intArrayOf(0), "Xa", null, b).toList())
        assertEquals(listOf(b, 0), StyledText.afterChange("a", intArrayOf(0), "Xa", b, 0).toList())
        // Empty paragraph uses the fallback; deletion keeps the rest.
        assertEquals(listOf(b), StyledText.afterChange("", intArrayOf(), "X", null, b).toList())
        assertEquals(listOf(0, b), StyledText.afterChange("abc", intArrayOf(0, b, b), "ac", null, 0).toList())
        // Replacing text (as a keyboard's autocorrect does) keeps the replaced text's style.
        assertEquals(listOf(0, b, b, 0), StyledText.afterChange("a b", intArrayOf(0, b, 0), "aXYb", null, 0).toList())
        val toggled = StyledText.toggle(intArrayOf(0, b, 0), 0, 2, b)
        assertEquals(listOf(b, b, 0), toggled.toList())
        assertEquals(listOf(0, 0, 0), StyledText.toggle(toggled, 0, 2, b).toList())
    }
}
